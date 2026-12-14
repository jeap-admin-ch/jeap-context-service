package ch.admin.bit.jeap.context;

import ch.admin.bit.jeap.context.web.ContextServiceApplication;
import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.navigation.CodeNavigation;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;
import ch.admin.bit.jeap.context.testsupport.EnvironmentProxy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Indexes a real public GitHub repository with the real embedding model, end to end: HTTPS clone, all-MiniLM-L6-v2
 * (from the classpath), pgvector. It needs internet access to github.com; behind a proxy, the proxy of the environment
 * ({@code https_proxy}, {@code no_proxy}) is passed on to the JVM ({@link EnvironmentProxy}).
 */
@SpringBootTest(classes = ContextServiceApplication.class, properties = {
        "jeap.context.repositories[0].id=jeap-crypto",
        "jeap.context.repositories[0].uri=https://github.com/jeap-admin-ch/jeap-crypto.git",
        "jeap.context.indexing.max-file-size=1MB",
        // the default of IndexingProperties, not the small chunks of the test application.yml
        "jeap.context.indexing.chunk-size=700"})
class RealRepositorySmokeIT {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(System.getProperty("pgvector.image", "pgvector/pgvector:pg17")).asCompatibleSubstituteFor("postgres"));

    static {
        EnvironmentProxy.apply();
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexingProperties properties;
    @Autowired
    private HybridSearchService searchService;
    @Autowired
    private IndexRepository store;
    @Autowired
    private CodeNavigation navigation;

    @Test
    void indexesARealRepository_andAnswersQuestions() {
        long started = System.nanoTime();
        assertThat(indexingService.index(properties.repository("jeap-crypto").orElseThrow(), true))
                .isEqualTo(IndexingService.Outcome.INDEXED);
        long indexingMillis = (System.nanoTime() - started) / 1_000_000;

        RepositoryStatus.ActiveRevision active = store.status(List.of("jeap-crypto")).get("jeap-crypto").activeRevision();
        SearchFilters all = new SearchFilters(List.of("jeap-crypto"), null, null, null, null);
        long queryStarted = System.nanoTime();
        List<SearchHit> hits = searchService.search("How are data keys encrypted with a key management service?",
                all, 5);
        long queryMillis = (System.nanoTime() - queryStarted) / 1_000_000;

        System.out.printf("jeap-crypto %s: %d files, %d chunks, skipped %s, indexed in %d ms (%.0f chunks/s), "
                        + "query in %d ms%n", active.commitSha(), active.fileCount(), active.chunkCount(),
                active.skipped(), indexingMillis, active.chunkCount() * 1000.0 / indexingMillis, queryMillis);
        System.out.printf("  strategies %s, parser fallbacks %d%n", active.strategies(), active.parserFallbacks());
        hits.forEach(hit -> System.out.printf("  %.4f v=%s k=%s %s:%d-%d%n", hit.score(), hit.vectorScore(),
                hit.keywordScore(), hit.path(), hit.startLine(), hit.endLine()));
        searchService.search("KeyReferenceCryptoService", all, 3).forEach(hit -> System.out.printf(
                "  identifier: %s:%d-%d [%s] %s%n", hit.path(), hit.startLine(), hit.endLine(), hit.parserStrategy(),
                hit.headingPath()));

        System.out.printf("  symbols %d, references %d%n", active.symbolCount(), active.referenceCount());
        CodeNavigation.Definitions definitions = navigation.definitionsNamed("jeap-crypto", "KeyReferenceCryptoService");
        definitions.definitions().forEach(definition -> System.out.printf("  definition: %s %s:%d %s%n",
                definition.kind(), definition.path(), definition.nameLine(), definition.signature()));
        CodeNavigation.References references = navigation.references("jeap-crypto", "KeyReferenceCryptoService", 5);
        System.out.printf("  references: %d, e.g. %s%n", references.totalCount(), references.references().stream()
                .map(hit -> hit.reference().kind() + " " + hit.reference().path() + ":" + hit.reference().line())
                .toList());
        navigation.rootNamed("jeap-crypto", "encrypt").ifPresent(root -> {
            CodeNavigation.CallGraph graph = navigation.callGraph("jeap-crypto", root, 2, true, true);
            System.out.printf("  call graph of %s (%s): %d callers, %d callees%n", root.qualifiedName(), root.path(),
                    graph.callers().size(), graph.callees().size());
        });

        assertThat(active.fileCount()).isGreaterThan(50);
        assertThat(definitions.definitions()).extracting(definition -> definition.kind()).contains("interface");
        assertThat(references.totalCount()).isPositive();
        assertThat(hits).hasSize(5);
        assertThat(searchService.search("KeyReferenceCryptoService", all, 3))
                .extracting(SearchHit::path).anyMatch(path -> path.contains("KeyReferenceCryptoService"));
    }
}
