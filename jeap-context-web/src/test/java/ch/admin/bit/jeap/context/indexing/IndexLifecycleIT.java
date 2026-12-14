package ch.admin.bit.jeap.context.indexing;

import ch.admin.bit.jeap.context.domain.ingest.ChunkingStrategies;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;
import ch.admin.bit.jeap.context.domain.ingest.IdentifierTerms;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtraction;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtractor;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.RepositorySnapshots;
import ch.admin.bit.jeap.context.domain.port.SymbolRepository;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.indexing.EmbeddingIdentity;
import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.navigation.CodeNavigation;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.HashingEmbeddingModel;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static ch.admin.bit.jeap.context.testsupport.Fixtures.LIFECYCLE_REPOSITORY;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Changes the lifecycle fixture repository step by step and checks what the index answers after each reindex. The
 * steps build on each other, hence the order.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class IndexLifecycleIT extends IndexingIntegrationTestBase {

    private static String firstCommit;
    private static String secondCommit;

    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexingProperties properties;
    @Autowired
    private ChunkRetrieval chunkSearch;
    @Autowired
    private IndexRepository store;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CodeNavigation navigation;
    @Autowired
    private RepositorySnapshots snapshots;
    @Autowired
    private IndexingMetrics metrics;
    @Autowired
    private ChunkingStrategies chunking;
    @Autowired
    private SymbolExtraction symbolExtraction;
    @Autowired
    private SymbolRepository symbols;
    @Autowired
    private TermStatistics termStatistics;

    @Test
    @Order(1)
    void initialIndex() {
        // forced: indexing all repositories over the API may have indexed this commit already
        assertThat(indexingService.index(properties.repository(Fixtures.LIFECYCLE).orElseThrow(), true))
                .isEqualTo(IndexingService.Outcome.INDEXED);
        firstCommit = active().commitSha();

        assertThat(paths("deletedMarker")).containsExactly("src/Deleted.java");
        assertThat(paths("originalMarker")).containsExactly("src/Modified.java");
    }

    @Test
    @Order(2)
    void addedModifiedRenamedAndDeletedFiles_areReflectedAfterReindexing() {
        LIFECYCLE_REPOSITORY
                .write("src/Modified.java", "class Modified { String marker = \"changedMarker\"; }\n")
                .move("src/Renamed.java", "moved/Renamed.java")
                .delete("src/Deleted.java")
                .write("src/Added.java", "class Added { String marker = \"addedMarker\"; }\n");
        secondCommit = LIFECYCLE_REPOSITORY.commit("change everything");

        assertThat(index()).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(active().commitSha()).isEqualTo(secondCommit).isNotEqualTo(firstCommit);
        assertThat(paths("deletedMarker")).isEmpty();
        assertThat(paths("originalMarker")).isEmpty();
        assertThat(paths("changedMarker")).containsExactly("src/Modified.java");
        assertThat(paths("renamedMarker")).containsExactly("moved/Renamed.java");
        assertThat(paths("addedMarker")).containsExactly("src/Added.java");
        assertThat(paths("keptMarker")).containsExactly("src/Kept.java");
        assertThat(store.activeFile(Fixtures.LIFECYCLE, "src/Deleted.java")).isEmpty();
        assertThat(store.activeFile(Fixtures.LIFECYCLE, "src/Renamed.java")).isEmpty();
        assertThat(semanticPaths("deletedMarker")).doesNotContain("src/Deleted.java");
        // the unchanged file was taken over with its embedding, not parsed and embedded again
        RepositoryStatus.ActiveRevision revision = active();
        assertThat(revision.reusedFiles()).isEqualTo(1);
        assertThat(semanticPaths("keptMarker")).contains("src/Kept.java");
        // ... and with its definitions; the deleted file's are gone
        assertThat(navigation.definitionsNamed(Fixtures.LIFECYCLE, "Kept").definitions()).hasSize(1);
        assertThat(navigation.definitionsNamed(Fixtures.LIFECYCLE, "Deleted").definitions()).isEmpty();
    }

    @Test
    @Order(3)
    void failedRun_leavesThePreviousRevisionActive() {
        LIFECYCLE_REPOSITORY.write("src/Broken.java",
                "class Broken { String marker = \"" + HashingEmbeddingModel.FAIL_MARKER + "\"; }\n");
        LIFECYCLE_REPOSITORY.commit("a file the embedding fails on");

        assertThat(index()).isEqualTo(IndexingService.Outcome.FAILED);

        RepositoryStatus status = store.status(List.of(Fixtures.LIFECYCLE)).get(Fixtures.LIFECYCLE);
        assertThat(status.activeRevision().commitSha()).isEqualTo(secondCommit);
        assertThat(status.lastRunOutcome()).isEqualTo("FAILED");
        assertThat(status.lastError()).contains("embedding failed");
        assertThat(status.runState()).isEqualTo("IDLE");
        assertThat(paths("changedMarker")).containsExactly("src/Modified.java");
        // what the failed run wrote is gone; its revision row remains, to report the failure
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM chunk c JOIN index_revision r ON r.id = c.revision_id
                WHERE r.repository_id = ? AND r.state = 'FAILED'
                """, Integer.class, Fixtures.LIFECYCLE)).isZero();
    }

    @Test
    @Order(4)
    void retryAfterTheCause_isFixed_publishesWithoutDuplicates() {
        LIFECYCLE_REPOSITORY.delete("src/Broken.java");
        LIFECYCLE_REPOSITORY.commit("remove the broken file");

        assertThat(index()).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM index_revision WHERE repository_id = ?",
                Integer.class, Fixtures.LIFECYCLE)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) - count(DISTINCT (path, chunk_index)) FROM chunk WHERE repository_id = ?
                """, Integer.class, Fixtures.LIFECYCLE)).isZero();
        assertThat(paths("changedMarker")).containsExactly("src/Modified.java");
        assertThat(store.status(List.of(Fixtures.LIFECYCLE)).get(Fixtures.LIFECYCLE).lastError()).isNull();
    }

    @Test
    @Order(5)
    void runningRun_blocksAnother_untilTheLeaseExpires() {
        assertThat(store.tryAcquire(Fixtures.LIFECYCLE, "someone-else", properties.indexing().leaseTimeout()))
                .isTrue();
        try {
            assertThat(index()).isEqualTo(IndexingService.Outcome.ALREADY_RUNNING);
            // a lease older than the timeout is taken to be from a dead instance
            assertThat(store.tryAcquire(Fixtures.LIFECYCLE, "next", java.time.Duration.ZERO)).isTrue();
        } finally {
            store.release(Fixtures.LIFECYCLE, "next");
        }

        java.time.Duration shortLease = java.time.Duration.ofMillis(500);
        assertThat(store.tryAcquire(Fixtures.LIFECYCLE, "short-lease", shortLease)).isTrue();
        try {
            assertThat(store.tryAcquire(Fixtures.LIFECYCLE, "too-early", shortLease)).isFalse();
            jdbc.update("""
                    UPDATE repository_state
                    SET run_started_at = now() - interval '501 milliseconds'
                    WHERE repository_id = ? AND run_owner = ?
                    """, Fixtures.LIFECYCLE, "short-lease");
            assertThat(store.tryAcquire(Fixtures.LIFECYCLE, "after-expiry", shortLease)).isTrue();
        } finally {
            store.release(Fixtures.LIFECYCLE, "after-expiry");
            store.release(Fixtures.LIFECYCLE, "short-lease");
        }
    }

    @Test
    @Order(6)
    void changedSelection_onAnUnchangedCommit_indexesAgain_embeddingOnlyNewFiles_andDroppingExcludedOnes() {
        LIFECYCLE_REPOSITORY.write("notes/plan.txt", "The plan: plannedMarker\n");
        String commit = LIFECYCLE_REPOSITORY.commit("notes in a file type not indexed by default");
        assertThat(index()).isEqualTo(IndexingService.Outcome.INDEXED);
        assertThat(paths("plannedMarker")).isEmpty();
        assertThat(active().skipped()).containsEntry("not_included", 1);

        // the same commit, with text files included and one Java file excluded for this repository
        CountingEmbeddingModel embedding = new CountingEmbeddingModel();
        IndexingService changed = changedService(embedding);
        assertThat(changed.index(changedLifecycle(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        RepositoryStatus.ActiveRevision revision = active();
        assertThat(revision.commitSha()).isEqualTo(commit);
        assertThat(paths("plannedMarker")).containsExactly("notes/plan.txt");
        assertThat(paths("keptMarker")).isEmpty();
        assertThat(revision.skipped()).containsEntry("excluded", 1).doesNotContainKey("not_included");
        // only the new file was embedded; Modified, Renamed and Added were copied with their embeddings
        assertThat(embedding.texts).hasSize(1).allSatisfy(text -> assertThat(text).startsWith("notes/plan.txt"));
        assertThat(revision.reusedFiles()).isEqualTo(3);

        assertThat(changed.index(changedLifecycle(), false)).isEqualTo(IndexingService.Outcome.UP_TO_DATE);
    }

    @Test
    @Order(7)
    void changedTermExtraction_recomputesTheTermsOfEveryChunk_withoutEmbeddingAnything() {
        UUID before = active().id();
        // as if the active revision had been indexed by an earlier version of the term extraction
        jdbc.update("UPDATE index_revision SET term_version = ? WHERE id = ?", IdentifierTerms.VERSION - 1, before);
        jdbc.update("UPDATE chunk SET identifier_terms = '' WHERE revision_id = ?", before);
        // and written before the file name columns existed
        jdbc.update("UPDATE chunk SET file_name = NULL, file_stem = NULL WHERE revision_id = ?", before);
        // a part of a camelCase name is a term only through the identifier terms
        assertThat(pathsWithTerm("planned")).isEmpty();

        CountingEmbeddingModel embedding = new CountingEmbeddingModel();
        IndexingService changed = changedService(embedding);
        assertThat(changed.index(changedLifecycle(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        RepositoryStatus.ActiveRevision revision = active();
        assertThat(revision.id()).isNotEqualTo(before);
        assertThat(revision.reusedFiles()).isEqualTo(revision.fileCount()).isEqualTo(4);
        assertThat(embedding.texts).isEmpty();
        assertThat(jdbc.queryForObject("SELECT term_version FROM index_revision WHERE id = ?", Integer.class,
                revision.id())).isEqualTo(IdentifierTerms.VERSION);
        List<String> stale = jdbc.query("SELECT path, content, identifier_terms FROM chunk WHERE revision_id = ?",
                (rs, row) -> IdentifierTerms.forIndex(rs.getString(2)).equals(rs.getString(3)) ? null : rs.getString(1),
                revision.id()).stream().filter(Objects::nonNull).toList();
        assertThat(stale).isEmpty();
        // reused chunks get their file name and stem when they are copied
        List<String> unnamed = jdbc.query("SELECT path, file_name, file_stem FROM chunk WHERE revision_id = ?",
                (rs, row) -> {
                    String path = rs.getString(1);
                    String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                    return name.equals(rs.getString(2)) && IdentifierTerms.fileStem(path).equals(rs.getString(3))
                            ? null : path;
                }, revision.id()).stream().filter(Objects::nonNull).toList();
        assertThat(unnamed).isEmpty();
        // the search vector follows the recomputed terms
        assertThat(pathsWithTerm("planned")).containsExactly("notes/plan.txt");

        assertThat(changed.index(changedLifecycle(), false)).isEqualTo(IndexingService.Outcome.UP_TO_DATE);
    }

    @Test
    @Order(8)
    void changedClassification_givesReusedChunksTheirNewContentKind_withoutEmbeddingAnything() {
        LIFECYCLE_REPOSITORY.write("src/test/ModifiedTest.java",
                "class ModifiedTest { String marker = \"testedMarker\"; }\n");
        LIFECYCLE_REPOSITORY.commit("a test");
        IndexingService changed = changedService(new CountingEmbeddingModel());
        assertThat(changed.index(changedLifecycle(), false)).isEqualTo(IndexingService.Outcome.INDEXED);
        UUID before = active().id();
        // as if the active revision had been indexed before test code was a content kind of its own: its test file
        // was source, and the fingerprint of the run was another
        jdbc.update("UPDATE indexed_file SET content_kind = 'source' WHERE revision_id = ? AND content_kind = 'test'",
                before);
        jdbc.update("UPDATE chunk SET content_kind = 'source' WHERE revision_id = ? AND content_kind = 'test'", before);
        jdbc.update("UPDATE index_revision SET selection = 'selection of an earlier classification' WHERE id = ?",
                before);
        assertThat(contentKinds("src/test/ModifiedTest.java")).containsExactly("source");

        CountingEmbeddingModel embedding = new CountingEmbeddingModel();
        changed = changedService(embedding);
        assertThat(changed.index(changedLifecycle(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        RepositoryStatus.ActiveRevision revision = active();
        assertThat(revision.id()).isNotEqualTo(before);
        assertThat(revision.reusedFiles()).isEqualTo(revision.fileCount());
        assertThat(embedding.texts).isEmpty();
        assertThat(contentKinds("src/test/ModifiedTest.java")).containsExactly("test");
        assertThat(jdbc.queryForObject("SELECT content_kind FROM indexed_file WHERE revision_id = ? AND path = ?",
                String.class, revision.id(), "src/test/ModifiedTest.java")).isEqualTo("test");
        assertThat(contentKinds("src/Modified.java")).containsExactly("source");
        // the reused test chunk is left out of a search and found with tests
        assertThat(chunkSearch.lexical(Set.of("testedmarker"), filters().excludingTests(), 5)).isEmpty();
        assertThat(chunkSearch.lexical(Set.of("testedmarker"), filters(), 5)).extracting(SearchHit::path)
                .containsExactly("src/test/ModifiedTest.java");

        assertThat(changed.index(changedLifecycle(), false)).isEqualTo(IndexingService.Outcome.UP_TO_DATE);
    }

    @Test
    @Order(9)
    void testCodeWithSymbols_losesThem_onTheNextRun_withoutEmbeddingAnything() {
        String testFile = "src/test/ModifiedTest.java";
        UUID before = active().id();
        // as if the active revision had been indexed while code navigation still covered test code
        SymbolExtractor.Extraction extraction = symbolExtraction.extract(FileClassifier.classify(testFile), testFile,
                "class ModifiedTest { void uses() { new Modified().toString(); } }\n");
        assertThat(extraction.symbols()).isNotEmpty();
        assertThat(extraction.references()).isNotEmpty();
        symbols.insert(before, Fixtures.LIFECYCLE, extraction.symbols(), extraction.references());
        jdbc.update("UPDATE index_revision SET selection = 'selection of an earlier navigation scope' WHERE id = ?",
                before);
        assertThat(symbolRows("symbol", testFile)).isPositive();
        assertThat(symbolRows("symbol_reference", testFile)).isPositive();
        int mainSymbols = symbolRows("symbol", "src/Modified.java");
        assertThat(mainSymbols).isPositive();

        CountingEmbeddingModel embedding = new CountingEmbeddingModel();
        IndexingService changed = changedService(embedding);
        assertThat(changed.index(changedLifecycle(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        RepositoryStatus.ActiveRevision revision = active();
        assertThat(revision.id()).isNotEqualTo(before);
        assertThat(revision.reusedFiles()).isEqualTo(revision.fileCount());
        assertThat(embedding.texts).isEmpty();
        assertThat(symbolRows("symbol", testFile)).isZero();
        assertThat(symbolRows("symbol_reference", testFile)).isZero();
        assertThat(navigation.definitionsNamed(Fixtures.LIFECYCLE, "ModifiedTest").definitions()).isEmpty();
        // the main code keeps its symbols, and the revision counts what it has
        assertThat(symbolRows("symbol", "src/Modified.java")).isEqualTo(mainSymbols);
        assertThat(revision.symbolCount()).isEqualTo(jdbc.queryForObject(
                "SELECT count(*) FROM symbol WHERE revision_id = ?", Integer.class, revision.id()));
        assertThat(revision.referenceCount()).isEqualTo(jdbc.queryForObject(
                "SELECT count(*) FROM symbol_reference WHERE revision_id = ?", Integer.class, revision.id()));
        // the test file is still searchable
        assertThat(chunkSearch.lexical(Set.of("testedmarker"), filters(), 5)).extracting(SearchHit::path)
                .containsExactly(testFile);
        // publishing deleted the previous revision with its rows
        assertThat(jdbc.queryForObject("SELECT count(*) FROM symbol_reference WHERE revision_id = ?", Integer.class,
                before)).isZero();

        assertThat(changed.index(changedLifecycle(), false)).isEqualTo(IndexingService.Outcome.UP_TO_DATE);
    }

    /** The rows of a table of code navigation for a file in the active revision. */
    private int symbolRows(String table, String path) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM %s t
                  JOIN repository_state s ON s.active_revision_id = t.revision_id
                WHERE s.repository_id = ? AND t.path = ?
                """.formatted(table), Integer.class, Fixtures.LIFECYCLE, path);
    }

    /** The content kinds of the chunks of a file in the active revision. */
    private List<String> contentKinds(String path) {
        return jdbc.queryForList("""
                SELECT DISTINCT c.content_kind FROM chunk c
                  JOIN repository_state s ON s.active_revision_id = c.revision_id
                WHERE s.repository_id = ? AND c.path = ?
                """, String.class, Fixtures.LIFECYCLE, path);
    }

    /** An indexing service as with {@link #changedLifecycle()}, with an embedding model that counts what it embeds. */
    private IndexingService changedService(EmbeddingModel embedding) {
        IndexingProperties changedProperties = new IndexingProperties(List.of(changedLifecycle()),
                List.of(), properties.indexing(), properties.search());
        return new IndexingService(changedProperties, snapshots, store, embedding, metrics, chunking,
                symbolExtraction, symbols, termStatistics);
    }

    /** The lifecycle repository configured to index text files as well, and not {@code src/Kept.java}. */
    private IndexingProperties.Repository changedLifecycle() {
        IndexingProperties.Repository repository = properties.repository(Fixtures.LIFECYCLE).orElseThrow();
        return new IndexingProperties.Repository(repository.id(), repository.uri(), repository.branch(),
                List.of("src/Kept.java"), repository.credentials(), List.of("**/*.txt"), repository.corpus());
    }

    /** Embeds like the shared test model and keeps every text it was asked to embed. */
    private static final class CountingEmbeddingModel implements EmbeddingModel, EmbeddingIdentity {
        @Override
        public String fingerprint() {
            return HashingEmbeddingModel.class.getName();
        }

        private final List<String> texts = new CopyOnWriteArrayList<>();
        private final HashingEmbeddingModel delegate = new HashingEmbeddingModel();

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            texts.addAll(request.getInstructions());
            return delegate.call(request);
        }

        @Override
        public float[] embed(Document document) {
            texts.add(document.getText());
            return delegate.embed(document);
        }

        @Override
        public int dimensions() {
            return HashingEmbeddingModel.DIMENSIONS;
        }
    }

    private IndexingService.Outcome index() {
        return indexingService.index(properties.repository(Fixtures.LIFECYCLE).orElseThrow(), false);
    }

    private RepositoryStatus.ActiveRevision active() {
        return store.status(List.of(Fixtures.LIFECYCLE)).get(Fixtures.LIFECYCLE).activeRevision();
    }

    /** The files whose indexed content contains the term - every fixture file has a variable called marker. */
    private List<String> paths(String term) {
        return chunkSearch.lexical(IdentifierTerms.forQuery(term), filters(), 20).stream()
                .filter(hit -> hit.content().contains(term))
                .map(SearchHit::path).distinct().toList();
    }

    private List<String> pathsWithTerm(String term) {
        return chunkSearch.lexical(Set.of(term), filters(), 20).stream().map(SearchHit::path).distinct().toList();
    }

    private List<String> semanticPaths(String term) {
        return chunkSearch.semantic(HashingEmbeddingModel.vector(term), filters(), 50).stream()
                .filter(hit -> hit.content().contains(term))
                .map(SearchHit::path).distinct().toList();
    }

    private static SearchFilters filters() {
        return new SearchFilters(List.of(Fixtures.LIFECYCLE), null, null, null, null);
    }
}
