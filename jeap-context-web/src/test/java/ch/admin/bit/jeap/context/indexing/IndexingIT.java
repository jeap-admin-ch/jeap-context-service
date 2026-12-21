package ch.admin.bit.jeap.context.indexing;

import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class IndexingIT extends IndexingIntegrationTestBase {

    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexingProperties properties;
    @Autowired
    private HybridSearchService searchService;
    @Autowired
    private IndexRepository store;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MeterRegistry meterRegistry;

    @BeforeEach
    void indexFixtures() {
        indexingService.index(properties.repository(Fixtures.APP).orElseThrow(), false);
        indexingService.index(properties.repository(Fixtures.DOCS).orElseThrow(), false);
    }

    @Test
    void indexesEveryTextFile_andCountsEverySkippedOneByReason() {
        RepositoryStatus.ActiveRevision active = active(Fixtures.APP);

        List<String> paths = jdbc.queryForList(
                "SELECT path FROM indexed_file WHERE revision_id = ?", String.class, active.id());
        assertThat(paths).containsExactlyInAnyOrder(
                "Dockerfile",
                "docs/deployment.md",
                "frontend/package.json",
                "frontend/src/OrderList.tsx",
                "frontend/src/index.html",
                "frontend/src/order-list.css",
                "infra/main.tf",
                "notes.unknownext",
                "pom.xml",
                "src/main/java/ch/example/orders/Broken.java",
                "src/main/java/ch/example/orders/OrderController.java",
                "src/main/resources/application.yml",
                "src/main/resources/long-lines.txt");
        assertThat(active.skipped()).isEqualTo(Map.of(
                "excluded", 2,      // package-lock.json by default, generated/** by the repository's pattern
                "not_included", 1,  // logo.png: no include pattern
                "binary", 1,        // blob.dat by content
                "not_utf8", 1,      // latin1.txt
                "oversize", 1));    // huge.txt
        assertThat(active.fileCount()).isEqualTo(13);
        assertThat(active.chunkCount()).isGreaterThanOrEqualTo(13);
        assertThat(store.languages(active.id())).containsEntry("java", 2).containsEntry("tsx", 1)
                .containsEntry("css", 1).containsEntry("dockerfile", 1).containsEntry("hcl", 1)
                .containsEntry("markdown", 1).containsEntry("yaml", 1).containsEntry("text", 2);
    }

    @Test
    void everyFileType_isChunkedByItsStrategy_andAFailedParserFallsBackToGeneric() {
        RepositoryStatus.ActiveRevision active = active(Fixtures.APP);

        assertThat(active.strategies()).isEqualTo(Map.of(
                "treesitter-java", 1, "treesitter-tsx", 1, "css", 1, "dockerfile", 1, "hcl", 1, "markdown", 1,
                "yaml", 1, "xml", 1, "json", 1,
                "generic", 4));     // Broken.java (fallback), index.html, notes.unknownext, long-lines.txt
        assertThat(active.parserFallbacks()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT parser_strategy FROM indexed_file WHERE revision_id = ? AND path = ?",
                String.class, active.id(), "src/main/java/ch/example/orders/Broken.java")).isEqualTo("generic");
        // the broken file is still searchable
        assertThat(searchService.search("unfinished", all(), 3)).extracting(SearchHit::path)
                .contains("src/main/java/ch/example/orders/Broken.java");
    }

    @Test
    void structuredResults_carryTheirPathInTheFile() {
        assertThat(searchService.search("ng build configuration production", filters(Fixtures.APP, null, null, null), 3)
                .getFirst()).satisfies(hit -> {
            assertThat(hit.path()).isEqualTo("frontend/package.json");
            assertThat(hit.parserStrategy()).isEqualTo("json");
        });
        assertThat(searchService.search("aws_ecs_service orders desired_count", all(), 3).getFirst())
                .satisfies(hit -> {
                    assertThat(hit.path()).isEqualTo("infra/main.tf");
                    assertThat(hit.headingPath()).isEqualTo("resource aws_ecs_service.orders");
                    assertThat(hit.symbolName()).isEqualTo("aws_ecs_service.orders");
                });
    }

    @Test
    void sameCommit_isNotIndexedAgain_unlessForced() {
        IndexingProperties.Repository docs = properties.repository(Fixtures.DOCS).orElseThrow();
        String before = active(Fixtures.DOCS).id().toString();

        assertThat(indexingService.index(docs, false)).isEqualTo(IndexingService.Outcome.UP_TO_DATE);
        assertThat(active(Fixtures.DOCS).id().toString()).isEqualTo(before);

        assertThat(indexingService.index(docs, true)).isEqualTo(IndexingService.Outcome.INDEXED);
        assertThat(active(Fixtures.DOCS).id().toString()).isNotEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM index_revision WHERE repository_id = ?",
                Integer.class, Fixtures.DOCS)).isEqualTo(1);
    }

    @Test
    void identifierQuery_findsTheMethod_withItsLines() {
        SearchHit hit = searchService.search("findOrderById", all(), 5).getFirst();

        assertThat(hit.path()).isEqualTo("src/main/java/ch/example/orders/OrderController.java");
        assertThat(hit.content()).contains("OrderDto findOrderById(");
        assertThat(hit.parserStrategy()).isEqualTo("treesitter-java");
        assertThat(hit.headingPath()).startsWith("OrderController");
        assertThat(hit.startLine()).isLessThanOrEqualTo(20);
        assertThat(hit.endLine()).isGreaterThanOrEqualTo(20);
        assertThat(hit.keywordScore()).isNotNull();
        assertThat(hit.vectorScore()).isNotNull();
        assertThat(hit.commitSha()).hasSize(40);
    }

    @Test
    void partOfACamelCaseIdentifier_findsIt() {
        assertThat(searchService.search("order repository", all(), 3))
                .extracting(SearchHit::path)
                .contains("src/main/java/ch/example/orders/OrderController.java");
    }

    @Test
    void configurationKey_findsTheConfiguration() {
        assertThat(searchService.search("spring.datasource.url", all(), 3).getFirst().path())
                .isEqualTo("src/main/resources/application.yml");
    }

    @Test
    void documentationHeading_findsTheDocument() {
        SearchHit hit = searchService.search("Rolling out to ECS", all(), 3).getFirst();
        assertThat(hit.path()).isEqualTo("docs/deployment.md");
        assertThat(hit.contentKind()).isEqualTo("documentation");
        assertThat(hit.parserStrategy()).isEqualTo("markdown");
        assertThat(hit.headingPath()).startsWith("Deployment");
    }

    @Test
    void unknownFileType_isSearchableAsText() {
        assertThat(searchService.search("quarterly reconciliation", filters(Fixtures.APP, null, null, null), 3))
                .extracting(SearchHit::path).first().isEqualTo("notes.unknownext");
    }

    @Test
    void repositoryFilter_neverReturnsAnotherRepository() {
        assertThat(searchService.search("orders reconciliation quarter", filters(Fixtures.DOCS, null, null, null), 20))
                .isNotEmpty()
                .allSatisfy(hit -> assertThat(hit.repositoryId()).isEqualTo(Fixtures.DOCS));
        assertThat(searchService.search("orders reconciliation quarter", filters(Fixtures.APP, null, null, null), 20))
                .isNotEmpty()
                .allSatisfy(hit -> assertThat(hit.repositoryId()).isEqualTo(Fixtures.APP));
    }

    @Test
    void pathLanguageAndKindFilters_applyToBothRetrievalPaths() {
        assertThat(searchService.search("orders", filters(null, "frontend/", null, null), 20))
                .isNotEmpty().allSatisfy(hit -> assertThat(hit.path()).startsWith("frontend/"));
        assertThat(searchService.search("orders service", filters(null, null, "hcl", null), 20))
                .isNotEmpty().allSatisfy(hit -> assertThat(hit.path()).isEqualTo("infra/main.tf"));
        assertThat(searchService.search("orders", filters(null, null, null, "documentation"), 20))
                .isNotEmpty().allSatisfy(hit -> assertThat(hit.contentKind()).isEqualTo("documentation"));
    }

    @Test
    void pathPrefix_isNotAPattern() {
        assertThat(searchService.search("orders", filters(null, "%", null, null), 20)).isEmpty();
    }

    @Test
    void hybridResults_areDeduplicatedAndDeterministic() {
        List<SearchHit> first = searchService.search("orders service ECS", all(), 20);
        List<SearchHit> second = searchService.search("orders service ECS", all(), 20);

        assertThat(first).extracting(SearchHit::chunkId).doesNotHaveDuplicates();
        assertThat(first).extracting(SearchHit::chunkId).containsExactlyElementsOf(
                second.stream().map(SearchHit::chunkId).toList());
    }

    @Test
    void indexingAndSearch_areMeasured() {
        searchService.search("findOrderById", all(), 5);

        assertThat(meterRegistry.find("jeap.context.runs").tag("repository", Fixtures.APP).timers()).isNotEmpty();
        assertThat(meterRegistry.find("jeap.context.search").tag("phase", "semantic").timer())
                .isNotNull().satisfies(timer -> assertThat(timer.count()).isPositive());
        assertThat(meterRegistry.find("jeap.context.search.results").summary()).isNotNull();
    }

    @Test
    void embeddingDimensions_areReadFromTheSchema() {
        // the startup check against the model passes silently when the schema fixes no dimensions
        assertThat(store.embeddingDimensions()).hasValue(384);
    }

    private RepositoryStatus.ActiveRevision active(String repositoryId) {
        return store.status(List.of(repositoryId)).get(repositoryId).activeRevision();
    }

    private SearchFilters all() {
        return filters(null, null, null, null);
    }

    private SearchFilters filters(String repository, String pathPrefix, String language, String contentKind) {
        List<String> repositories = repository == null ? List.of(Fixtures.APP, Fixtures.DOCS) : List.of(repository);
        return new SearchFilters(repositories, pathPrefix, language, null, contentKind);
    }
}
