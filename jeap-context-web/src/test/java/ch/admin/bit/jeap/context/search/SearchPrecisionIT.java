package ch.admin.bit.jeap.context.search;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.NamedFiles;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.domain.search.LexicalTerms;
import ch.admin.bit.jeap.context.domain.search.SearchQuery;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Set;

import static ch.admin.bit.jeap.context.testsupport.Fixtures.PARCELS_MODULE;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The precision of search: what made it answer with the wrong files on real jEAP repositories - the name of a
 * repository in a question, a segment of a configuration key that starts the names of a whole package, a word in
 * nearly every chunk, one file matching many times, the same content in two repositories, a placeholder value, an
 * identifier in very many chunks - and what is no longer indexed.
 */
class SearchPrecisionIT extends IndexingIntegrationTestBase {

    private static final String PRINTER = PARCELS_MODULE + "src/main/java/ch/acme/shipping/print/";
    private static final String LABEL_ARCHIVE = PARCELS_MODULE
            + "src/main/java/ch/acme/shipping/labelarchive/LabelArchive.java";

    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexingProperties properties;
    @Autowired
    private HybridSearchService searchService;
    @Autowired
    private ChunkRetrieval retrieval;
    @Autowired
    private IndexRepository store;
    @Autowired
    private TermStatistics termStatistics;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void indexFixtures() {
        indexingService.index(properties.repository(Fixtures.PARCELS).orElseThrow(), false);
        indexingService.index(properties.repository(Fixtures.CATALOG).orElseThrow(), false);
        // counted after a publish in the background; counted now, so that every test sees the same counts
        termStatistics.refresh();
    }

    @Test
    void aQuestionNamingARepository_searchesThatRepository_insteadOfTheFilesListingItsName() {
        String question = "how does fixture-parcels compress the labels it archives";

        List<SearchHit> hits = searchService.search(question, both(), 5);

        assertThat(hits.getFirst().repositoryId()).isEqualTo(Fixtures.PARCELS);
        assertThat(hits.subList(0, 3)).extracting(SearchHit::path).contains(LABEL_ARCHIVE);
        assertThat(hits.subList(0, 2)).extracting(SearchHit::path).doesNotContain("README.md");
        // the name is no identifier: nothing is listed for mentioning it
        assertThat(SearchQuery.parse(question, properties.repositoryIds()).named().isEmpty()).isTrue();
        // other repositories are not filtered out
        assertThat(hits).extracting(SearchHit::repositoryId).contains(Fixtures.CATALOG);
    }

    @Test
    void aConfigurationKey_findsTheDocumentationMentioningIt_notEveryClassItsSegmentStarts() {
        String key = "parcels.label-archive.retention-days";

        List<SearchHit> exact = retrieval.exactIdentifiers(SearchQuery.parse(key, properties.repositoryIds()).named(),
                parcels(), 50).all();

        // the segment label-archive names LabelArchive.java exactly; LabelArchiveCleanup and its siblings only start
        // with it and do not contain the key
        assertThat(exact).extracting(SearchHit::path).contains(LABEL_ARCHIVE, PARCELS_MODULE + "docs/retention.md")
                .noneMatch(path -> path.matches(".*/LabelArchive[A-Z]\\w+\\.java"));
        assertThat(paths(key, 2)).contains(PARCELS_MODULE + "docs/retention.md");
    }

    @Test
    void aWordInNearlyEveryChunk_isLeftOutOfTheKeywordSearch() {
        String query = "acme thermal printer";
        SearchQuery parsed = SearchQuery.parse(query, properties.repositoryIds());
        ChunkRetrieval.TermFrequencies frequencies = retrieval.termFrequencies(parsed.lexicalTerms());

        assertThat(frequencies.of("acme") * 100 / frequencies.chunks())
                .as("acme in %d of %d chunks", frequencies.of("acme"), frequencies.chunks())
                .isGreaterThan(properties.search().commonTermPercent());
        Set<String> terms = LexicalTerms.select(parsed.lexicalTerms(), frequencies,
                properties.search().commonTermPercent(), properties.search().maxLexicalTerms());
        assertThat(terms).containsExactlyInAnyOrder("thermal", "printer");
        // the page repeating the word no longer matches at all; the page about the rare words comes first
        assertThat(retrieval.lexical(terms, parcels(), 50)).extracting(SearchHit::path)
                .doesNotContain(PARCELS_MODULE + "docs/brand.md");
        List<String> paths = paths(query, 3);
        assertThat(paths.getFirst()).isEqualTo(PARCELS_MODULE + "docs/printing.md");
        assertThat(paths).doesNotContain(PARCELS_MODULE + "docs/brand.md");
    }

    @Test
    void oneFileMatchingManyTimes_takesAtMostTwoOfTheFirstPlaces() {
        List<SearchHit> hits = searchService.search("barcode", parcels(), 5);

        assertThat(hits).filteredOn(hit -> hit.path().endsWith("LabelPrinter.java")).hasSize(2);
        assertThat(hits.subList(0, 3)).extracting(SearchHit::path).contains(PARCELS_MODULE + "docs/barcodes.md");
        // the other chunks of the file are moved down, behind the other files, not dropped
        List<SearchHit> printing = searchService.search("barcode",
                new SearchFilters(List.of(Fixtures.PARCELS), PRINTER, null, null, null), 10);
        assertThat(printing).filteredOn(hit -> hit.path().endsWith("LabelPrinter.java")).hasSizeGreaterThan(2);
        assertThat(printing.subList(0, 4)).extracting(SearchHit::path).contains(PRINTER + "PrinterRegistry.java",
                PRINTER + "ZebraPrinter.java");
    }

    @Test
    void theSameContentInTwoRepositories_isListedOnce() {
        String query = "who answers outside office hours: the pager rotation";

        List<SearchHit> hits = searchService.search(query, both(), 3);

        assertThat(hits).filteredOn(hit -> hit.path().endsWith("docs/support.md")).hasSize(1);
        // the copy is moved down, behind everything else
        List<SearchHit> all = searchService.search(query, new SearchFilters(List.of(Fixtures.PARCELS,
                Fixtures.CATALOG), null, null, null, "documentation"), 50);
        assertThat(all).filteredOn(hit -> hit.path().endsWith("docs/support.md"))
                .extracting(SearchHit::repositoryId).containsExactlyInAnyOrder(Fixtures.PARCELS, Fixtures.CATALOG);
        assertThat(all.getLast().path()).endsWith("docs/support.md");
    }

    @Test
    void aPlaceholderValueInAnErrorMessage_findsTheCodeThrowingIt_notTheClassNamedLikeTheValue() {
        String message = "There is no label printer with id 'zebra-printer' configured.";

        assertThat(SearchQuery.parse(message, properties.repositoryIds()).named().isEmpty()).isTrue();
        List<String> paths = paths(message, 3);
        assertThat(paths.getFirst()).isEqualTo(PRINTER + "PrinterRegistry.java");
    }

    @Test
    void anIdentifierInMoreThanAHundredChunks_isNoMention_unlessTheFiltersLeaveFewer() {
        NamedFiles exception = new NamedFiles(Set.of("illegalstateexception"), Set.of(), Set.of(), Set.of());

        assertThat(retrieval.exactIdentifiers(exception, parcels(), 200).mentioning()).isEmpty();
        // counted within the filters: ten handlers are few enough
        SearchFilters tenHandlers = new SearchFilters(List.of(Fixtures.PARCELS),
                PARCELS_MODULE + "src/main/java/ch/acme/shipping/handlers/Handler00", null, null, null);
        assertThat(retrieval.exactIdentifiers(exception, tenHandlers, 200).mentioning()).hasSize(10);
        assertThat(Fixtures.HANDLERS).isGreaterThan(ChunkRetrieval.MAX_MENTION_CHUNKS);
    }

    @Test
    void changeLogsAndPubliccodeYml_areNotIndexed_processTemplatesAre() {
        assertThat(store.activeFile(Fixtures.CATALOG, "CHANGELOG.md")).isEmpty();
        assertThat(store.activeFile(Fixtures.CATALOG, "publiccode.yml")).isEmpty();
        assertThat(store.status(List.of(Fixtures.CATALOG)).get(Fixtures.CATALOG).activeRevision().skipped())
                .containsEntry("excluded", 2);
        assertThat(store.activeFile(Fixtures.PARCELS,
                PARCELS_MODULE + "src/main/resources/process/templates/labelProcess.json")).isPresent();
    }

    @Test
    void termFrequencies_countTheChunksOfTheActiveRevisions() {
        ChunkRetrieval.TermFrequencies frequencies = retrieval.termFrequencies(Set.of("illegalstateexception",
                "notaterminanychunk"));

        assertThat(frequencies.chunks()).isEqualTo(jdbc.queryForObject("""
                SELECT count(*) FROM chunk c JOIN repository_state s ON s.active_revision_id = c.revision_id
                """, Integer.class));
        assertThat(frequencies.of("illegalstateexception")).isEqualTo(Fixtures.HANDLERS);
        assertThat(frequencies.frequencies()).doesNotContainKey("notaterminanychunk");
        assertThat(store.hasTermFrequencies()).isTrue();
    }

    private List<String> paths(String query, int limit) {
        return searchService.search(query, parcels(), limit).stream().map(SearchHit::path).toList();
    }

    private static SearchFilters parcels() {
        return new SearchFilters(List.of(Fixtures.PARCELS), null, null, null, null);
    }

    private static SearchFilters both() {
        return new SearchFilters(List.of(Fixtures.PARCELS, Fixtures.CATALOG), null, null, null, null);
    }
}
