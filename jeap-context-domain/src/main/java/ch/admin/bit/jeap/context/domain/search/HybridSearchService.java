package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.indexing.EmbeddingIdentity;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.TermFrequencies;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import org.springframework.ai.embedding.EmbeddingModel;

import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * Searches the indexed chunks semantically and lexically, looks up the files the query names - by identifier, file
 * name or path - and the chunks mentioning its identifiers, searches the repositories it names once more, and fuses the
 * result lists ({@link ReciprocalRankFusion}). The keyword search leaves out the terms nearly every chunk contains
 * ({@link LexicalTerms}).
 * <p>
 * A word of the query that no chunk contains is first replaced with the indexed term it was most likely meant to be
 * ({@link TypoCorrection}), for the keyword search and - with a model of one language - in the text the semantic search
 * embeds; a model of several languages embeds the query as written. A word that only a few chunks contain is searched
 * for together with a much more common term it was probably meant to be, by the keyword search only. The files the
 * query names are looked up as it was written: that list counts twice in the fusion, and a guess must not decide it.
 * <p>
 * <b>Test code</b> is left out of every result list unless the query is about testing
 * ({@link SearchQuery#aboutTesting()}), the caller asks for it, or the filters ask for a content kind. Then the results
 * say what was left out ({@link TestsLeftOut}): how many test chunks match the query by its terms and names, and in
 * which files - so that an agent looking for a usage example knows to ask again with test code.
 */
public class HybridSearchService {

    /** The test chunks a hint about left-out test code counts at most. */
    public static final int MAX_TEST_CHUNKS = 20;
    /** The test files a hint about left-out test code names at most. */
    public static final int MAX_TEST_FILES = 3;

    private final ChunkRetrieval retrieval;
    private final EmbeddingModel embeddingModel;
    private final EmbeddingIdentity embeddingIdentity;
    private final IndexingMetrics metrics;
    private final RepositoryCatalog catalog;
    private final IndexingProperties.Search limits;
    private final TypoCorrection typoCorrection;

    public HybridSearchService(ChunkRetrieval retrieval, EmbeddingModel embeddingModel, IndexingMetrics metrics,
                               IndexingProperties properties, RepositoryCatalog catalog) {
        this.retrieval = retrieval;
        this.embeddingModel = embeddingModel;
        this.embeddingIdentity = EmbeddingIdentity.of(embeddingModel);
        this.metrics = metrics;
        this.catalog = catalog;
        this.limits = properties.search();
        this.typoCorrection = new TypoCorrection(retrieval, limits.typoMaxWordChunks(),
                limits.typoMinFrequencyRatio());
    }

    /**
     * Searches with the default for test code: left out, unless the query is about testing. For callers that need no
     * hint about what was left out.
     */
    public List<SearchHit> search(String query, SearchFilters filters, int limit) {
        return search(query, filters, false, limit).hits();
    }

    /**
     * @param includeTests search test code, too, even if the query is not about testing
     */
    public Results search(String query, SearchFilters filters, boolean includeTests, int limit) {
        int candidates = Math.max(limits.candidates(), limit);
        SearchQuery parsed = SearchQuery.parse(query, catalog.repositoryIds());
        // a content kind asked for decides alone: documentation has no test code, and contentKind=test only test code
        boolean leaveOutTests = !includeTests && !parsed.aboutTesting() && isBlank(filters.contentKind());
        SearchFilters searched = leaveOutTests ? filters.excludingTests() : filters;
        SearchFilters repositoryFilters = namedRepositories(parsed, searched);
        long started = System.nanoTime();
        Set<String> queryTerms = parsed.lexicalTerms();
        TermFrequencies frequencies = queryTerms.isEmpty() ? TermFrequencies.UNKNOWN
                : retrieval.termFrequencies(queryTerms);
        TypoCorrection.Corrections corrections = limits.typoTolerance()
                ? typoCorrection.correct(queryTerms, frequencies) : TypoCorrection.Corrections.NONE;
        Set<String> terms = queryTerms.isEmpty() ? Set.of()
                : LexicalTerms.select(corrections.terms(queryTerms), corrections.frequencies(frequencies),
                limits.commonTermPercent(), limits.maxLexicalTerms());
        long termsChosen = System.nanoTime();
        float[] vector = embeddingModel.embed(embeddingIdentity.query(embeddedText(query, corrections)));
        long embedded = System.nanoTime();
        List<SearchHit> semantic = retrieval.semantic(vector, searched, candidates);
        List<SearchHit> repositorySemantic = repositoryFilters == null ? List.of()
                : retrieval.semantic(vector, repositoryFilters, candidates);
        long semanticDone = System.nanoTime();
        List<SearchHit> lexical = terms.isEmpty() ? List.of() : retrieval.lexical(terms, searched, candidates);
        List<SearchHit> repositoryLexical = repositoryFilters == null || terms.isEmpty() ? List.of()
                : retrieval.lexical(terms, repositoryFilters, candidates);
        ChunkRetrieval.ExactMatches exact = parsed.named().isEmpty() ? ChunkRetrieval.ExactMatches.NONE
                : retrieval.exactIdentifiers(parsed.named(), searched, candidates);
        long lexicalDone = System.nanoTime();
        List<SearchHit> results = ReciprocalRankFusion.fuse(new ReciprocalRankFusion.Lists(semantic, lexical,
                exact.named(), exact.mentioning(),
                ReciprocalRankFusion.mentionWeight(!exact.named().isEmpty(), parsed.sentence()),
                repositorySemantic, repositoryLexical), limit);
        TestsLeftOut testsLeftOut = leaveOutTests ? testsLeftOut(parsed, terms, filters) : null;
        long hintDone = System.nanoTime();
        // choosing the terms (frequencies, typo correction) belongs to the keyword search
        metrics.searchCompleted(Duration.ofNanos(embedded - termsChosen), Duration.ofNanos(semanticDone - embedded),
                Duration.ofNanos(lexicalDone - semanticDone + termsChosen - started),
                leaveOutTests ? Duration.ofNanos(hintDone - lexicalDone) : null, results.size());
        return new Results(results, testsLeftOut);
    }

    /**
     * What the test code left out of a search would have offered: the test chunks the keyword search and the exact
     * match find for the query within the same filters, at most {@value #MAX_TEST_CHUNKS} - two queries on the
     * indexed terms and file names, no vector search and no embedding.
     */
    private TestsLeftOut testsLeftOut(SearchQuery parsed, Set<String> terms, SearchFilters filters) {
        SearchFilters tests = filters.onlyTests();
        List<SearchHit> lexical = terms.isEmpty() ? List.of() : retrieval.lexical(terms, tests, MAX_TEST_CHUNKS);
        ChunkRetrieval.ExactMatches exact = parsed.named().isEmpty() ? ChunkRetrieval.ExactMatches.NONE
                : retrieval.exactIdentifiers(parsed.named(), tests, MAX_TEST_CHUNKS);
        List<SearchHit> found = ReciprocalRankFusion.fuse(new ReciprocalRankFusion.Lists(List.of(), lexical,
                exact.named(), exact.mentioning(),
                ReciprocalRankFusion.mentionWeight(!exact.named().isEmpty(), parsed.sentence()),
                List.of(), List.of()), MAX_TEST_CHUNKS);
        List<TestFile> files = found.stream()
                .map(hit -> new TestFile(hit.repositoryId(), hit.path()))
                .distinct()
                .limit(MAX_TEST_FILES)
                .toList();
        return new TestsLeftOut(found.size(), files);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * The text the semantic search embeds. A word no chunk contains is replaced with the indexed term it was most
     * likely meant to be - unless the model understands several languages: then such a word is more likely one of
     * another language than the content's, which the model understands as written, while the closest indexed term
     * only looks like it (a German {@code Frist}, a deadline, is not an English {@code first}). The keyword search gets
     * the correction either way.
     */
    private String embeddedText(String query, TypoCorrection.Corrections corrections) {
        return embeddingIdentity.languages().size() > 1 ? query : corrections.text(query);
    }

    /**
     * @param hits         the results, best first
     * @param testsLeftOut what the test code left out would have offered; {@code null} if test code was searched -
     *                     the query is about testing, it was asked for, or a content kind was
     */
    public record Results(List<SearchHit> hits, TestsLeftOut testsLeftOut) {

        public Results {
            hits = List.copyOf(hits);
        }
    }

    /**
     * @param chunks the test chunks matching the query by its terms or the names in it, up to {@value #MAX_TEST_CHUNKS}
     * @param files  the files of the best of them, at most {@value #MAX_TEST_FILES}
     */
    public record TestsLeftOut(int chunks, List<TestFile> files) {

        public TestsLeftOut {
            files = List.copyOf(files);
        }
    }

    public record TestFile(String repositoryId, String path) {
    }

    /**
     * The filters restricted to the repositories the query names, or none if it names none within the filters - or
     * only those the filters already restrict it to, which would search the same chunks twice.
     */
    private static SearchFilters namedRepositories(SearchQuery query, SearchFilters filters) {
        List<String> repositories = filters.repositoryIds().stream().filter(query.repositories()::contains).toList();
        if (repositories.isEmpty() || repositories.size() == filters.repositoryIds().size()) {
            return null;
        }
        return filters.withRepositories(repositories);
    }
}
