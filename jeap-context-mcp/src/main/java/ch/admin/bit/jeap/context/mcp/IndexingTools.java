package ch.admin.bit.jeap.context.mcp;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.indexing.RepositoryOverview;
import ch.admin.bit.jeap.context.domain.ingest.ContentKind;
import ch.admin.bit.jeap.context.domain.ingest.GenericTextChunker;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;
import ch.admin.bit.jeap.context.domain.port.StoredFileContent;
import ch.admin.bit.jeap.mcp.McpToolException;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The MCP tools of the indexing service: search the indexed repositories, read an indexed file, and see what is
 * indexed. Retrieval only - indexing is started through the admin API, never by an agent.
 */
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
@PreAuthorize("@contextAnonymousAccess or hasRole('contextindex', 'read')")
public class IndexingTools {

    /** Kept well below the starter's default result limit of 1 MB, JSON escaping included. */
    private static final int MAX_READ_CHARS = 300_000;

    private final IndexingProperties properties;
    private final RepositoryCatalog catalog;
    private final HybridSearchService searchService;
    private final IndexRepository store;
    private final RepositoryOverview overview;

    public IndexingTools(IndexingProperties properties, RepositoryCatalog catalog, HybridSearchService searchService,
                         IndexRepository store, RepositoryOverview overview) {
        this.properties = properties;
        this.catalog = catalog;
        this.searchService = searchService;
        this.store = store;
        this.overview = overview;
    }

    @McpTool(name = "query_codebase", description = """
            Searches the source code, documentation and configuration of the indexed Git repositories with a \
            natural-language question or with exact identifiers (any spelling), configuration keys, headings, file \
            names or paths. Combines semantic and keyword search. The indexed content is in English: ask in English \
            for the best results. Returns matching excerpts with repository, commit, file path and line range; read \
            more of a file with read_file. Test code is left out unless the question is about testing (it contains \
            a word like test, testing, JUnit, Mockito, mock, assert, fixture or IT, or a test class name such as \
            OrderServiceTest). Set includeTests=true when you need usage examples of a class or API, or when writing \
            or fixing tests; contentKind=test searches only tests. When test code was left out, testsExcluded counts \
            the test excerpts that match the query by its words or names (up to 20) and topTestFiles names the best \
            of their files.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, openWorldHint = false))
    public QueryResult queryCodebase(
            @McpToolParam(description = "What to look for: a question, identifiers, keys, file names, paths or words",
                    required = true)
            String query,
            @McpToolParam(description = "Only this repository (id as listed by get_statistics)", required = false)
            String repository,
            @McpToolParam(description = "Only files whose path starts with this, e.g. 'src/main/java/'", required = false)
            String pathPrefix,
            @McpToolParam(description = "Only this language, e.g. java, typescript, markdown, yaml, hcl", required = false)
            String language,
            @McpToolParam(description = "Only this file type (extension), e.g. java, md, yml", required = false)
            String fileType,
            @McpToolParam(description = "Only 'source', 'documentation', 'config' or 'test'", required = false)
            String contentKind,
            @McpToolParam(description = "Maximum number of results (default 10, at most 50)", required = false)
            Integer limit,
            @McpToolParam(description = """
                    Include test code although the question is not about testing (default false): for usage \
                    examples of a class or API, or when writing or fixing tests""", required = false)
            Boolean includeTests,
            @McpToolParam(description = "Limit the results to this corpus (see get_statistics)", required = false) String corpus) {
        if (query == null || query.isBlank()) {
            throw new McpToolException("INVALID_QUERY", "The query must not be empty.");
        }
        SearchFilters filters = new SearchFilters(repositories(repository, corpus), pathPrefix, lowerCase(language),
                lowerCase(fileType), contentKind(contentKind));
        int effectiveLimit = limit == null || limit < 1
                ? properties.search().defaultLimit()
                : Math.min(limit, properties.search().maxLimit());
        HybridSearchService.Results found = searchService.search(query, filters, Boolean.TRUE.equals(includeTests),
                effectiveLimit);
        List<QueryResult.Result> results = found.hits().stream()
                .map(this::result)
                .toList();
        HybridSearchService.TestsLeftOut tests = found.testsLeftOut();
        return new QueryResult(query, results, tests == null ? null : tests.chunks(), tests == null ? null
                : tests.files().stream().map(file -> new QueryResult.TestFile(file.repositoryId(), file.path()))
                .toList());
    }

    @McpTool(name = "search_documentation", description = """
            Searches the documentation of the indexed repositories - Markdown, AsciiDoc, text and files below docs/ \
            - and returns the best matching documents, each once, with the section that matched best. Files below \
            test directories are test code, not documentation. The documentation is in English: ask in English for \
            the best results. Read a whole document with read_file.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, openWorldHint = false))
    public DocumentationResult searchDocumentation(
            @McpToolParam(description = "What to look for", required = true) String query,
            @McpToolParam(description = "Only this repository", required = false) String repository,
            @McpToolParam(description = "Maximum number of documents (default 5, at most 20)", required = false)
            Integer limit,
            @McpToolParam(description = "Limit the results to this corpus (see get_statistics)", required = false) String corpus) {
        if (query == null || query.isBlank()) {
            throw new McpToolException("INVALID_QUERY", "The query must not be empty.");
        }
        int documents = limit == null || limit < 1 ? 5 : Math.min(limit, 20);
        SearchFilters filters = new SearchFilters(repositories(repository, corpus), null, null, null,
                ContentKind.DOCUMENTATION.id());
        // over-fetch: several chunks of one document compete for the same place
        List<SearchHit> hits = searchService.search(query, filters, Math.min(documents * 5,
                properties.search().maxLimit()));
        java.util.LinkedHashMap<String, SearchHit> best = new java.util.LinkedHashMap<>();
        for (SearchHit hit : hits) {
            best.putIfAbsent(hit.repositoryId() + "\n" + hit.path(), hit);
        }
        int max = properties.search().maxSnippetChars();
        List<DocumentationResult.Document> results = best.values().stream()
                .limit(documents)
                .map(hit -> new DocumentationResult.Document(hit.repositoryId(), hit.commitSha(), hit.path(),
                        title(hit), hit.headingPath(), hit.startLine(), hit.endLine(), hit.score(),
                        hit.content().length() > max ? hit.content().substring(0, max) : hit.content()))
                .toList();
        return new DocumentationResult(query, results);
    }

    /** The first heading of the matched section's path, or the file name. */
    private static String title(SearchHit hit) {
        if (hit.headingPath() != null) {
            return hit.headingPath().split(" > ")[0];
        }
        return hit.path().substring(hit.path().lastIndexOf('/') + 1);
    }

    @McpTool(name = "read_file", description = """
            Reads a file of an indexed repository, as indexed, or a range of its lines. Use the repository and file \
            path of a query_codebase result. Long files are returned in parts: see totalLines and truncated.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, openWorldHint = false))
    public FileContent readFile(
            @McpToolParam(description = "Repository id", required = true) String repository,
            @McpToolParam(description = "Path of the file within the repository", required = true) String filePath,
            @McpToolParam(description = "First line to return, 1-based (default 1)", required = false) Integer startLine,
            @McpToolParam(description = "Last line to return, inclusive (default: end of file)", required = false)
            Integer endLine) {
        requireKnown(repository);
        StoredFileContent file = store.activeFile(repository, filePath)
                .orElseThrow(() -> new McpToolException("FILE_NOT_FOUND",
                        "The file '%s' is not indexed in repository '%s'.".formatted(filePath, repository)));
        List<String> lines = GenericTextChunker.lines(file.content());
        int from = startLine == null || startLine < 1 ? 1 : startLine;
        int to = endLine == null || endLine > lines.size() ? lines.size() : Math.max(endLine, from - 1);
        to = Math.min(to, from - 1 + properties.search().maxReadLines());
        StringBuilder content = new StringBuilder();
        int last = from - 1;
        for (int line = from; line <= to; line++) {
            String text = lines.get(line - 1);
            if (content.length() + text.length() + 1 > MAX_READ_CHARS && line > from) {
                break;
            }
            content.append(text).append('\n');
            last = line;
        }
        boolean truncated = last < (endLine == null ? lines.size() : Math.min(endLine, lines.size()));
        return new FileContent(repository, file.commitSha(), file.path(), file.language(), file.contentKind(),
                from, last, lines.size(), truncated, content.toString());
    }

    @McpTool(name = "get_statistics", description = """
            Lists the indexed repositories with their corpus and source (configured, or the GitHub organisation or Bitbucket \
            project they were discovered in), indexed commit, when they were indexed, file and chunk counts, files \
            per language and skipped files per reason.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, openWorldHint = false))
    public Statistics getStatistics(
            @McpToolParam(description = "Only this repository", required = false) String repository,
            @McpToolParam(description = "Limit the results to this corpus (see get_statistics)", required = false) String corpus) {
        String wanted = blankToNull(corpus);
        requireKnownCorpus(wanted);
        List<RepositoryOverview.Entry> entries = repository == null || repository.isBlank()
                ? overview.all(true, wanted)
                : List.of(overview.one(requireKnown(repository), true).orElseThrow());
        return new Statistics(entries.stream()
                .filter(entry -> wanted == null || entry.repository().corpus().equals(wanted))
                .map(IndexingTools::statistics).toList());
    }

    private List<String> repositories(String repository, String corpus) {
        if (repository != null && !repository.isBlank()) {
            requireKnown(repository);
        }
        String wanted = blankToNull(corpus);
        requireKnownCorpus(wanted);
        return catalog.repositories().stream()
                .filter(entry -> wanted == null || entry.repository().corpus().equals(wanted))
                .filter(entry -> repository == null || repository.isBlank() || entry.id().equals(repository))
                .map(entry -> entry.id()).toList();
    }

    private void requireKnownCorpus(String corpus) {
        if (corpus == null) {
            return;
        }
        var corpora = new java.util.TreeSet<String>();
        catalog.repositories().forEach(entry -> corpora.add(entry.repository().corpus()));
        if (!corpora.contains(corpus)) {
            throw new McpToolException("CORPUS_NOT_FOUND",
                    "Unknown corpus '%s'. Known corpora: %s.".formatted(corpus, String.join(", ", corpora)));
        }
    }

    private String requireKnown(String repository) {
        if (!catalog.isKnown(repository)) {
            throw new McpToolException("REPOSITORY_NOT_FOUND",
                    "Unknown repository '%s'. get_statistics lists the repositories.".formatted(repository));
        }
        return repository;
    }

    private static String contentKind(String contentKind) {
        if (contentKind == null || contentKind.isBlank()) {
            return null;
        }
        try {
            return ContentKind.fromId(contentKind).id();
        } catch (IllegalArgumentException e) {
            throw new McpToolException("INVALID_CONTENT_KIND",
                    "contentKind must be one of 'source', 'documentation', 'config' or 'test'.");
        }
    }

    /** Agents often send an empty string for a parameter they leave out. */
    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String lowerCase(String value) {
        return value == null || value.isBlank() ? null : value.toLowerCase(Locale.ROOT);
    }

    private QueryResult.Result result(SearchHit hit) {
        String content = hit.content();
        int max = properties.search().maxSnippetChars();
        return new QueryResult.Result(hit.repositoryId(), hit.commitSha(), hit.path(), hit.startLine(), hit.endLine(),
                hit.language(), hit.fileType(), hit.contentKind(), hit.parserStrategy(), hit.headingPath(),
                hit.symbolName(), hit.score(), hit.vectorScore(), hit.keywordScore(),
                content.length() > max ? content.substring(0, max) : content);
    }

    private static Statistics.Repository statistics(RepositoryOverview.Entry entry) {
        RepositoryStatus status = entry.status();
        RepositoryStatus.ActiveRevision active = status == null ? null : status.activeRevision();
        return new Statistics.Repository(entry.repository().id(), entry.repository().corpus(), entry.source(), active != null,
                active == null ? null : active.branch(), active == null ? null : active.commitSha(),
                active == null ? null : active.indexedAt(), active == null ? 0 : active.fileCount(),
                active == null ? 0 : active.chunkCount(), entry.languages(),
                active == null ? Map.of() : active.strategies(), active == null ? 0 : active.parserFallbacks(),
                active == null ? Map.of() : active.skipped(),
                status == null ? null : status.lastRunOutcome(), status == null ? null : status.lastRunAt());
    }

    /**
     * @param query         the query as asked
     * @param results       the best matches first
     * @param testsExcluded when test code was left out: the test excerpts matching the query by its words or names,
     *                      up to {@value HybridSearchService#MAX_TEST_CHUNKS}; absent when test code was searched
     * @param topTestFiles  when test code was left out: the files of the best of them, at most
     *                      {@value HybridSearchService#MAX_TEST_FILES}
     */
    public record QueryResult(String query, List<Result> results, Integer testsExcluded,
                              List<TestFile> topTestFiles) {

        public record TestFile(String repository, String filePath) {
        }

        /**
         * @param headingPath  where the excerpt is in its file: type and member, headings, keys
         * @param symbolName   the declaration, heading, key or block the excerpt is, if any
         * @param score        reciprocal-rank-fusion score of the retrieval paths
         * @param vectorScore  cosine similarity, if semantic search found the excerpt
         * @param keywordScore text rank, if keyword search found the excerpt
         */
        public record Result(String repository, String commitSha, String filePath, int startLine, int endLine,
                             String language, String fileType, String contentKind, String parserStrategy,
                             String headingPath, String symbolName, double score, Double vectorScore,
                             Double keywordScore, String content) {
        }
    }

    /**
     * @param startLine  first line returned, 1-based
     * @param endLine    last line returned, inclusive
     * @param totalLines lines of the whole file
     * @param truncated  whether lines of the requested range are missing because of the size limit
     */
    public record FileContent(String repository, String commitSha, String filePath, String language,
                              String contentKind, int startLine, int endLine, int totalLines, boolean truncated,
                              String content) {
    }

    /**
     * @param documents the best matching documents first, each once
     */
    public record DocumentationResult(String query, List<Document> documents) {

        /**
         * @param title       the document's first heading, or its file name
         * @param headingPath the section that matched best
         * @param startLine   first line of that section's excerpt
         * @param excerpt     the excerpt
         */
        public record Document(String repository, String commitSha, String filePath, String title,
                               String headingPath, int startLine, int endLine, double score, String excerpt) {
        }
    }

    public record Statistics(List<Repository> repositories) {

        /**
         * @param source          {@code configured}, or the source the repository was discovered from
         *                        ({@code github:<organisation>}, {@code bitbucket:<project key>})
         * @param strategies      files per chunking strategy
         * @param parserFallbacks files a structure-aware strategy failed on, chunked generically
         */
        public record Repository(String repository, String corpus, String source, boolean indexed, String branch, String commitSha,
                                 Instant indexedAt, int files, int chunks, Map<String, Integer> languages,
                                 Map<String, Integer> strategies, int parserFallbacks, Map<String, Integer> skipped,
                                 String lastRunOutcome, Instant lastRunAt) {
        }
    }
}
