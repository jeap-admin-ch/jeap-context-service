package ch.admin.bit.jeap.context.evaluation;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import ch.admin.bit.jeap.context.embedding.OnnxEmbeddingModel;
import ch.admin.bit.jeap.context.web.ContextServiceApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Compares embedding models on the bilingual evaluation set ({@link EvaluationSet}): every candidate
 * ({@link CandidateModel}) indexes the same repositories in the same context and database, and answers the same
 * questions in English and in German - through the service's hybrid search, as the tools use it, and through the
 * semantic search alone, which is where the model makes the difference. The report goes to
 * {@code target/embedding-evaluation/}: hit rates and mean reciprocal rank per direction (question language to
 * content language), the rank of every question, the throughput of indexing and the size of each model.
 * <p>
 * Opt-in, as it downloads models of several hundred megabytes on its first run and takes minutes: run it with
 * <pre>./mvnw verify -pl jeap-context-web -Dit.test=EmbeddingEvaluationIT -Dembedding.evaluation=true</pre>
 * {@code -Dembedding.evaluation.models=all-minilm-l6-v2,multilingual-e5-small} selects candidates,
 * {@code -Dembedding.evaluation.corpora} the corpora ({@link EvaluationSet}), {@code -Dembedding.evaluation.threads}
 * the threads of ONNX Runtime (all processors by default).
 */
@EnabledIfSystemProperty(named = "embedding.evaluation", matches = "true")
@SpringBootTest(classes = ContextServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(EmbeddingEvaluationIT.Candidates.class)
class EmbeddingEvaluationIT {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingEvaluationIT.class);

    /** The documents a ranking looks at: a rank beyond it counts as not found. */
    static final int DEPTH = 10;
    private static final Path REPORT = Path.of("target", "embedding-evaluation");

    @Autowired
    private SwitchableEmbeddingModel embedding;
    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexingProperties properties;
    @Autowired
    private HybridSearchService searchService;
    @Autowired
    private ChunkRetrieval retrieval;
    @Autowired
    private TermStatistics termStatistics;
    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgreSQLContainer postgres = Environment.POSTGRES;
        // exact nearest neighbours: the HNSW index is approximate and built with random levels, so its rankings
        // vary a little from one run to the next - the evaluation compares the models, not the index
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl() + "&options=-c%20enable_indexscan%3Doff");
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        // no token is validated: the evaluation calls the services, not the endpoints
        registry.add("jeap.security.oauth2.resourceserver.authorization-server.jwk-set-uri",
                () -> "http://localhost:1/jwks.json");
        // the production defaults, not the small chunks of the other integration tests
        registry.add("jeap.context.indexing.chunk-size", () -> "700");
        registry.add("jeap.context.indexing.max-file-size", () -> "1MB");
        List<EvaluationSet.Corpus> corpora = Environment.SET.corpora();
        for (int i = 0; i < corpora.size(); i++) {
            EvaluationSet.Corpus corpus = corpora.get(i);
            registry.add("jeap.context.repositories[%d].id".formatted(i), corpus::repository);
            registry.add("jeap.context.repositories[%d].uri".formatted(i), corpus::uri);
            registry.add("jeap.context.repositories[%d].branch".formatted(i), () -> "main");
        }
    }

    @Test
    void candidateModels_onTheBilingualSet() {
        int threads = Integer.getInteger("embedding.evaluation.threads", Runtime.getRuntime().availableProcessors());
        List<EvaluationReport.ModelResult> results = new ArrayList<>();
        for (CandidateModel candidate : CandidateModel.selected()) {
            results.add(evaluate(candidate, threads));
        }

        EvaluationReport report = new EvaluationReport(Environment.SET, results, threads);
        String markdown = report.write(REPORT);
        log.info("Embedding evaluation, written to {}:\n{}", REPORT.toAbsolutePath(), markdown);

        assertThat(results).allSatisfy(result -> assertThat(result.rankings()).isNotEmpty());
    }

    private EvaluationReport.ModelResult evaluate(CandidateModel candidate, int threads) {
        log.info("Evaluating {}", candidate.description());
        long size = candidate.model().size();
        long loading = System.nanoTime();
        try (OnnxEmbeddingModel model = candidate.load(threads)) {
            Duration loaded = Duration.ofNanos(System.nanoTime() - loading);
            embedding.use(model);
            for (EvaluationSet.Corpus corpus : Environment.SET.corpora()) {
                assertThat(indexingService.index(properties.repository(corpus.repository()).orElseThrow(), true))
                        .isEqualTo(IndexingService.Outcome.INDEXED);
            }
            SwitchableEmbeddingModel.Throughput throughput = embedding.throughput();
            termStatistics.refresh();

            SearchFilters filters = new SearchFilters(Environment.SET.repositoryIds(), null, null, null, null);
            List<EvaluationReport.Ranking> rankings = new ArrayList<>();
            for (EvaluationSet.Corpus corpus : Environment.SET.corpora()) {
                for (EvaluationSet.Question question : corpus.questions()) {
                    Set<String> expected = question.expected().stream()
                            .map(path -> corpus.repository() + ":" + path)
                            .collect(Collectors.toSet());
                    for (String language : EvaluationSet.LANGUAGES) {
                        String text = question.in(language);
                        List<String> hybrid = documents(searchService.search(text, filters, false, 2 * DEPTH).hits());
                        // the question as written: what the service embeds for a model of several languages; for
                        // a model of one language it embeds the question with its typos corrected
                        List<String> semantic = documents(retrieval.semantic(model.embed(model.query(text)),
                                filters.excludingTests(), 50));
                        rankings.add(new EvaluationReport.Ranking(question.id(), language, corpus.language(),
                                rank(hybrid, expected), rank(semantic, expected), first(hybrid), first(semantic)));
                    }
                }
            }
            return new EvaluationReport.ModelResult(candidate, size, loaded, throughput, chunks(), rankings);
        } catch (Exception e) {
            throw new IllegalStateException("Evaluating " + candidate.id() + " failed: " + e.getMessage(), e);
        }
    }

    /** The documents of the hits, in the order of their best hit, at most {@link #DEPTH}. */
    private static List<String> documents(List<SearchHit> hits) {
        return hits.stream().map(hit -> hit.repositoryId() + ":" + hit.path()).distinct().limit(DEPTH).toList();
    }

    private static String first(List<String> documents) {
        return documents.isEmpty() ? null : documents.getFirst();
    }

    /** The 1-based rank of the first expected document, 0 if it is not among the documents. */
    private static int rank(List<String> documents, Set<String> expected) {
        for (int i = 0; i < documents.size(); i++) {
            if (expected.contains(documents.get(i))) {
                return i + 1;
            }
        }
        return 0;
    }

    /** The active chunks per repository. */
    private Map<String, Integer> chunks() {
        Map<String, Integer> chunks = new LinkedHashMap<>();
        jdbc.query("""
                SELECT s.repository_id, count(*) FROM chunk c JOIN repository_state s
                  ON s.active_revision_id = c.revision_id GROUP BY s.repository_id ORDER BY s.repository_id
                """, row -> {
            chunks.put(row.getString(1), row.getInt(2));
        });
        return chunks;
    }

    /**
     * The database and the repositories, created only when the evaluation runs - not when the class is merely
     * loaded by a build that leaves it out.
     */
    private static final class Environment {

        private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
                DockerImageName.parse(System.getProperty("pgvector.image", "pgvector/pgvector:pg17"))
                        .asCompatibleSubstituteFor("postgres"));
        private static final EvaluationSet SET = EvaluationSet.load();

        static {
            POSTGRES.start();
        }
    }

    @TestConfiguration
    static class Candidates {
        @Bean
        SwitchableEmbeddingModel switchableEmbeddingModel() {
            return new SwitchableEmbeddingModel();
        }
    }
}
