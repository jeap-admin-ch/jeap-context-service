package ch.admin.bit.jeap.context.search;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.SimilarTerms;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.TermFrequencies;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import ch.admin.bit.jeap.context.domain.search.TypoCorrection;
import ch.admin.bit.jeap.context.persistence.JdbcIndexRepository;
import ch.admin.bit.jeap.context.persistence.PgvectorChunkRetrieval;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Typo tolerance: a query word no chunk contains is replaced with the indexed term it was meant to be, a word a few
 * chunks contain is searched together with a much more common one - also while the terms are counted again - and the
 * service still works, without typo tolerance, where the database has no {@code pg_trgm}.
 */
class TypoToleranceIT extends IndexingIntegrationTestBase {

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
    @Autowired
    private DataSource dataSource;

    @BeforeEach
    void indexFixtures() {
        indexingService.index(properties.repository(Fixtures.PARCELS).orElseThrow(), false);
        // counted after a publish in the background; counted now, which also creates the trigram index
        termStatistics.refresh();
    }

    @Test
    void theTestDatabase_hasPgTrgm_andTheStoredTermsAreIndexedByTrigrams() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_extension WHERE extname = 'pg_trgm'", Integer.class))
                .isOne();
        assertThat(jdbc.queryForObject("SELECT to_regclass('term_frequency_trigram_idx') IS NOT NULL", Boolean.class))
                .isTrue();
        assertThat(store.indexTermsForSimilarity()).isTrue();
    }

    @Test
    void aMisspelledWord_findsTheChunksOfTheWordItWasMeantToBe_throughTheKeywordSearch() {
        // the misspelled word alone matches nothing
        assertThat(retrieval.lexical(Set.of("barcdoe"), parcels(), 10)).isEmpty();
        assertThat(retrieval.termFrequencies(Set.of("barcode")).of("barcode")).isGreaterThanOrEqualTo(5);

        List<SearchHit> hits = searchService.search("barcdoe", parcels(), 5);

        assertThat(hits).isNotEmpty();
        // found by the keyword search, which the deterministic test embedding cannot replace for a misspelled word
        assertThat(hits.getFirst().keywordScore()).isNotNull();
        assertThat(hits.getFirst().content()).containsIgnoringCase("barcode");
    }

    @Test
    void aRareWord_isKept_whenItsNeighbourIsNotMuchMoreCommon() {
        // barcodes is in one chunk only - too rare to be stored, but there; barcode is in only six: no sign of a typo
        assertThat(retrieval.lexical(Set.of("barcodes"), parcels(), 10)).isNotEmpty();
        TermFrequencies frequencies = retrieval.termFrequencies(terms("barcdoe", "barcodes"));
        assertThat(frequencies.of("barcodes")).isZero();
        SimilarTerms similar = retrieval.similarTerms(terms("barcodes"), 3, 10);
        assertThat(similar.of("barcodes")).extracting(ChunkRetrieval.SimilarTerm::term).contains("barcode");
        assertThat(similar.chunksOf("barcodes")).isOne();
        // a word in more chunks than asked for gets no candidates
        assertThat(retrieval.similarTerms(terms("barcodes"), 0, 10).candidates()).isEmpty();

        TypoCorrection.Corrections corrections = typoCorrection().correct(terms("barcdoe", "barcodes"), frequencies);

        assertThat(corrections.terms(terms("barcdoe", "barcodes"))).containsExactly("barcode", "barcodes");
    }

    @Test
    void aWordMisspelledInOneFile_findsThatFile_andTheFilesWithTheWordItWasMeantToBe() {
        indexingService.index(properties.repository(Fixtures.TYPOS).orElseThrow(), false);
        termStatistics.refresh();
        SearchFilters typos = new SearchFilters(List.of(Fixtures.TYPOS), null, null, null, null);
        // the typo is indexed: one chunk contains it, and on its own the keyword search finds that one only
        assertThat(retrieval.lexical(Set.of("sequentail"), typos, 50)).extracting(SearchHit::path)
                .containsExactly(Fixtures.TYPO_FILE);
        assertThat(retrieval.termFrequencies(Set.of("sequential")).of("sequential"))
                .isGreaterThanOrEqualTo(Fixtures.SEQUENTIAL_FILES);

        List<SearchHit> keywordHits = searchService.search("sequentail", typos, 50).stream()
                .filter(hit -> hit.keywordScore() != null)
                .toList();

        assertThat(keywordHits).extracting(SearchHit::path).contains(Fixtures.TYPO_FILE, "docs/streams/stream-00.md");
        assertThat(keywordHits).hasSizeGreaterThan(Fixtures.SEQUENTIAL_FILES);
    }

    /**
     * A search while the terms are counted again sees the previous vocabulary and still corrects: the count is held
     * open, after it rewrote the stored terms and before it commits, by a lock on the row it writes last.
     */
    @Test
    void aSearch_whileTheTermsAreCounted_isCorrected_withoutWaiting() throws Exception {
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (Statement statement = blocker.createStatement()) {
                statement.execute("SELECT * FROM term_frequency_basis FOR UPDATE");
            }
            CompletableFuture<Void> refresh = CompletableFuture.runAsync(store::refreshTermFrequencies);
            try {
                awaitRefreshBlocked();

                CompletableFuture<List<SearchHit>> search = CompletableFuture.supplyAsync(
                        () -> searchService.search("barcdoe", parcels(), 5));
                List<SearchHit> hits = search.get(10, TimeUnit.SECONDS);

                assertThat(hits).isNotEmpty();
                assertThat(hits.getFirst().keywordScore()).isNotNull();
                assertThat(hits.getFirst().content()).containsIgnoringCase("barcode");
                assertThat(refresh).isNotDone();
            } finally {
                blocker.rollback();
            }
            refresh.get(10, TimeUnit.SECONDS);
        }
        assertThat(retrieval.similarTerms(terms("barcdoe"), 3, 10).of("barcdoe"))
                .extracting(ChunkRetrieval.SimilarTerm::term).contains("barcode");
    }

    private void awaitRefreshBlocked() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE wait_event_type = 'Lock' AND query LIKE 'INSERT INTO term_frequency_basis%'
                    """, Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("The count of the terms did not reach the row it writes last");
    }

    private TypoCorrection typoCorrection() {
        return new TypoCorrection(retrieval, properties.search().typoMaxWordChunks(),
                properties.search().typoMinFrequencyRatio());
    }

    @Test
    void withoutPgTrgm_theMigrationSucceeds_andTheAdaptersReportNoTypoTolerance() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String database = "no_trgm_" + suffix;
        String user = "no_trgm_" + suffix;
        // as on a platform that creates the extensions: vector is there, the service's user may not create others
        jdbc.execute("CREATE ROLE " + user + " LOGIN PASSWORD 'secret'");
        jdbc.execute("CREATE DATABASE " + database);
        try {
            JdbcTemplate admin = new JdbcTemplate(otherDatabaseAsSuperuser(database));
            admin.execute("CREATE EXTENSION vector");
            admin.execute("GRANT USAGE, CREATE ON SCHEMA public TO " + user);
            DataSource service = otherDatabase(database, user, "secret");

            Flyway.configure().dataSource(service).locations("classpath:db/migration").load().migrate();

            JdbcTemplate serviceJdbc = new JdbcTemplate(service);
            assertThat(serviceJdbc.queryForObject("SELECT count(*) FROM pg_extension WHERE extname = 'pg_trgm'",
                    Integer.class)).isZero();
            JdbcIndexRepository repository = new JdbcIndexRepository(serviceJdbc,
                    new TransactionTemplate(new DataSourceTransactionManager(service)), Duration.ofSeconds(1));
            repository.refreshTermFrequencies();
            assertThat(repository.indexTermsForSimilarity()).isFalse();
            PgvectorChunkRetrieval chunks = new PgvectorChunkRetrieval(serviceJdbc);
            assertThat(chunks.similarTerms(terms("barcdoe"), 3, 10)).isEqualTo(SimilarTerms.UNAVAILABLE);
            assertThat(new TypoCorrection(chunks, 3, 20).correct(terms("barcdoe"), new TermFrequencies(10, Map.of()))
                    .isEmpty()).isTrue();
            // the keyword search itself works
            assertThat(chunks.lexical(terms("barcode"), new SearchFilters(List.of("any"), null, null, null, null), 5))
                    .isEmpty();
        } finally {
            jdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
            jdbc.execute("DROP ROLE IF EXISTS " + user);
        }
    }

    private static SearchFilters parcels() {
        return new SearchFilters(List.of(Fixtures.PARCELS), null, null, null, null);
    }

    private static Set<String> terms(String... terms) {
        return new LinkedHashSet<>(List.of(terms));
    }
}
