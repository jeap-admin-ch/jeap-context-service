package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.ingest.ChunkingStrategies;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;
import ch.admin.bit.jeap.context.domain.ingest.IdentifierTerms;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtraction;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtractor;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.RepositorySnapshots;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;
import ch.admin.bit.jeap.context.domain.port.StoredChunk;
import ch.admin.bit.jeap.context.domain.port.StoredFile;
import ch.admin.bit.jeap.context.domain.port.StoredFileContent;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The indexing run against in-memory ports: the limits of a repository, what is published and what is measured.
 */
class IndexingServiceTest {

    private final FakeIndex index = new FakeIndex();
    private final RecordingMetrics metrics = new RecordingMetrics();

    @Test
    void aPublishedRevision_hasTheTermFrequenciesCounted_inTheBackground() throws InterruptedException {
        IndexingService service = service(Map.of(), snapshot(1000, files(1, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(index.termFrequenciesRefreshed.await(10, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void withinTheLimits_publishesAndMeasures() {
        IndexingService service = service(Map.of(), snapshot(1000, files(3, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(index.published).isTrue();
        assertThat(index.files).hasSize(3);
        assertThat(metrics.outcomes).containsExactly("INDEXED");
        assertThat(metrics.filesIndexed).isEqualTo(3);
        assertThat(metrics.chunksEmbedded).isEqualTo(3);
        assertThat(index.leaseHeld).isFalse();
    }

    @Test
    void anEmptyRepository_endsWithNothingToIndex_withoutFailure_andReleasesTheLease() {
        Map<String, String> all = new HashMap<>();
        all.put("jeap.context.repositories[0].id", "repo");
        all.put("jeap.context.repositories[0].uri", "https://example.org/repo.git");
        IndexingProperties properties = new Binder(new MapConfigurationPropertySource(all))
                .bindOrCreate("jeap.context", IndexingProperties.class);
        IndexingService service = new IndexingService(properties, repository -> {
            throw new RepositorySnapshots.EmptyRepositoryException("The repository 'repo' has no commit");
        }, index, new ConstantEmbeddingModel(), metrics,
                new ChunkingStrategies(List.of(), properties.indexing().chunkSize()), new SymbolExtraction(List.of()),
                null, new TermStatistics(index, Duration.ZERO));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.EMPTY);

        assertThat(index.revisionCreated).isFalse();
        assertThat(index.published).isFalse();
        assertThat(index.failedWith).isNull();
        assertThat(index.lastOutcome).isEqualTo("EMPTY");
        assertThat(index.lastError).isNull();
        assertThat(index.leaseHeld).isFalse();
        assertThat(metrics.outcomes).containsExactly("EMPTY");
    }

    @Test
    void aRun_measuresItsPhases_nonNegative_andTogetherAtMostTheRun() {
        index.activeBlobs = Map.of("src/File0.java", "blob0");
        index.active = new IndexRepository.ActiveRevision("other", selectionOf(Map.of()),
                IdentifierTerms.VERSION - 1);
        IndexingService service = service(Map.of(), snapshot(1000, files(3, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(metrics.phases).containsOnlyKeys("clone", "read", "embed", "write", "copy", "terms", "publish");
        assertThat(metrics.phases.values()).allSatisfy(duration -> assertThat(duration.isNegative()).isFalse());
        assertThat(metrics.phases.values().stream().reduce(Duration.ZERO, Duration::plus))
                .isLessThanOrEqualTo(metrics.runDuration);
    }

    @Test
    void anUpToDateRun_reachesOnlyTheClone() {
        index.active = new IndexRepository.ActiveRevision("c0ffee", selectionOf(Map.of()), IdentifierTerms.VERSION);
        IndexingService service = service(Map.of(), snapshot(1000, files(2, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.UP_TO_DATE);
        assertThat(metrics.phases).containsOnlyKeys("clone");
    }

    @Test
    void aFailedRun_reportsThePhasesItReached() {
        List<RepositorySnapshots.Entry> entries = new ArrayList<>(files(1, 100));
        entries.add(new RepositorySnapshots.Entry("src/Broken.java", "broken", true, 100, () -> {
            throw new IllegalStateException("the object database is gone");
        }));
        IndexingService service = service(Map.of(), snapshot(1000, entries));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.FAILED);
        // the failing load counts as read; nothing was published
        assertThat(metrics.phases).containsKeys("clone", "read").doesNotContainKey("publish");
    }

    @Test
    void tooManyFiles_stopsWithoutPublishing() {
        IndexingService service = service(Map.of("jeap.context.indexing.limits.max-files", "2"),
                snapshot(1000, files(3, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.LIMIT_EXCEEDED);

        assertThat(index.published).isFalse();
        assertThat(index.failedWith).contains("max-files (2)");
        assertThat(index.lastOutcome).isEqualTo("LIMIT_EXCEEDED");
        assertThat(metrics.outcomes).containsExactly("LIMIT_EXCEEDED");
        assertThat(index.leaseHeld).isFalse();
    }

    @Test
    void tooMuchText_stopsWithoutPublishing() {
        IndexingService service = service(Map.of("jeap.context.indexing.limits.max-indexed-size", "250B"),
                snapshot(1000, files(3, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.LIMIT_EXCEEDED);
        assertThat(index.failedWith).contains("max-indexed-size");
        assertThat(index.published).isFalse();
    }

    @Test
    void tooManyChunks_stopsWithoutPublishing() {
        IndexingService service = service(Map.of(
                        "jeap.context.indexing.limits.max-chunks", "4",
                        "jeap.context.indexing.chunk-size", "200"),
                snapshot(1000, files(3, 500)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.LIMIT_EXCEEDED);
        assertThat(index.failedWith).contains("max-chunks (4)");
        assertThat(index.published).isFalse();
    }

    @Test
    void cloneTooLarge_stopsBeforeAnythingIsWritten() {
        IndexingService service = service(Map.of("jeap.context.indexing.limits.max-clone-size", "1KB"),
                snapshot(2048, files(3, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.LIMIT_EXCEEDED);
        assertThat(index.revisionCreated).isFalse();
        assertThat(index.lastError).contains("max-clone-size");
    }

    @Test
    void fileLargerThanMaxFileSize_isSkippedAsOversize_andNotLoaded() {
        List<RepositorySnapshots.Entry> entries = new ArrayList<>(files(1, 100));
        entries.add(new RepositorySnapshots.Entry("big.md", "b", true, 2_000_000, () -> {
            throw new AssertionError("an oversize file must not be loaded");
        }));
        IndexingService service = service(Map.of(), snapshot(1000, entries));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);
        assertThat(index.skipped).containsEntry("oversize", 1);
        assertThat(metrics.skipped).containsEntry("oversize", 1);
    }

    @Test
    void unchangedFile_isCopied_notLoaded() {
        index.activeBlobs = Map.of("src/File0.java", "blob0");
        List<RepositorySnapshots.Entry> entries = new ArrayList<>(files(2, 100));
        entries.set(0, new RepositorySnapshots.Entry("src/File0.java", "blob0", true, 100, () -> {
            throw new AssertionError("an unchanged file must not be loaded");
        }));
        IndexingService service = service(Map.of(), snapshot(1000, entries));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(index.copied).containsExactly("src/File0.java");
        assertThat(index.files).extracting(StoredFile::path).containsExactly("src/File1.java");
        assertThat(metrics.reused).isEqualTo(1);
        assertThat(metrics.filesIndexed).isEqualTo(2);
    }

    @Test
    void forcedRun_reusesNothing() {
        index.activeBlobs = Map.of("src/File0.java", "blob0");
        IndexingService service = service(Map.of(), snapshot(1000, files(2, 100)));

        assertThat(service.index(repository(), true)).isEqualTo(IndexingService.Outcome.INDEXED);
        assertThat(index.copied).isEmpty();
    }

    @Test
    void filesMatchingNoIncludePattern_areCountedAsNotIncluded_andNotLoaded() {
        List<RepositorySnapshots.Entry> entries = new ArrayList<>(files(1, 100));
        entries.add(new RepositorySnapshots.Entry("web/site.css", "c", true, 100, () -> {
            throw new AssertionError("a file not included must not be loaded");
        }));
        entries.add(new RepositorySnapshots.Entry("LICENSE", "l", true, 100, () -> {
            throw new AssertionError("an excluded file must not be loaded");
        }));
        IndexingService service = service(Map.of(), snapshot(1000, entries));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);
        assertThat(index.skipped).containsEntry("not_included", 1).containsEntry("excluded", 1);
        assertThat(metrics.skipped).containsEntry("not_included", 1);
        assertThat(index.createdTermVersion).isEqualTo(IdentifierTerms.VERSION);
    }

    @Test
    void sameCommit_withTheSameSelectionAndTerms_isUpToDate() {
        String selection = selectionOf(Map.of());
        index.active = new IndexRepository.ActiveRevision("c0ffee", selection, IdentifierTerms.VERSION);
        IndexingService service = service(Map.of(), snapshot(1000, files(2, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.UP_TO_DATE);
        assertThat(index.revisionCreated).isFalse();
    }

    @Test
    void sameCommit_withAnotherSelection_isIndexedAgain_reusingUnchangedFiles() {
        String selection = selectionOf(Map.of());
        index.active = new IndexRepository.ActiveRevision("c0ffee", selection, IdentifierTerms.VERSION);
        index.activeBlobs = Map.of("src/File0.java", "blob0", "src/File1.java", "blob1");
        Map<String, String> settings = Map.of("jeap.context.indexing.exclude-patterns[0]", "src/File1.java");
        IndexingService service = service(settings, snapshot(1000, files(2, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(index.createdSelection).isNotEqualTo(selection);
        assertThat(index.copied).containsExactly("src/File0.java");
        assertThat(index.skipped).containsEntry("excluded", 1);
        assertThat(metrics.chunksEmbedded).isZero();
        assertThat(index.termsRecomputed).isEmpty();
    }

    @Test
    void selection_dependsOnTheEffectivePatterns_notOnTheirOrder() {
        assertThat(selectionOf(Map.of("jeap.context.indexing.include-patterns[0]", "**/*.java",
                "jeap.context.indexing.include-patterns[1]", "**/*.md")))
                .isEqualTo(selectionOf(Map.of("jeap.context.indexing.include-patterns[0]", "**/*.md",
                        "jeap.context.indexing.include-patterns[1]", "**/*.java")))
                .isNotEqualTo(selectionOf(Map.of("jeap.context.indexing.include-patterns[0]", "**/*.md")))
                .isNotEqualTo(selectionOf(Map.of("jeap.context.indexing.include-patterns[0]", "**/*.md",
                        "jeap.context.indexing.include-patterns[1]", "**/*.java",
                        "jeap.context.indexing.max-file-size", "2MB")));
    }

    @Test
    void sameCommit_withAnOlderTermVersion_recomputesTheTermsOfReusedChunks_withoutEmbeddingThem() {
        index.active = new IndexRepository.ActiveRevision("c0ffee", selectionOf(Map.of()),
                IdentifierTerms.VERSION - 1);
        index.activeBlobs = Map.of("src/File0.java", "blob0", "src/File1.java", "blob1");
        IndexingService service = service(Map.of(), snapshot(1000, files(2, 100)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(index.copied).containsExactlyInAnyOrder("src/File0.java", "src/File1.java");
        assertThat(index.termsRecomputed).containsExactlyInAnyOrder("src/File0.java", "src/File1.java");
        assertThat(index.recomputedTerms).isEqualTo(IdentifierTerms.forIndex("ENV JAVA_TOOL_OPTIONS=-Xmx1g"));
        assertThat(metrics.chunksEmbedded).isZero();
        assertThat(index.createdTermVersion).isEqualTo(IdentifierTerms.VERSION);
    }

    @Test
    void reusedFiles_areCopiedWithTheContentKindOfTheCurrentClassification_withoutEmbeddingThem() {
        // as if the active revision had been indexed before test code was a content kind of its own
        index.active = new IndexRepository.ActiveRevision("c0ffee", "selection-of-an-earlier-classification",
                IdentifierTerms.VERSION);
        index.activeBlobs = Map.of("src/main/java/Order.java", "blob0", "src/test/java/OrderTest.java", "blob1",
                "ui/src/order.spec.ts", "blob2");
        byte[] content = "line\n".getBytes(StandardCharsets.UTF_8);
        List<RepositorySnapshots.Entry> entries = index.activeBlobs.entrySet().stream()
                .map(file -> new RepositorySnapshots.Entry(file.getKey(), file.getValue(), true, content.length,
                        () -> content))
                .toList();
        IndexingService service = service(Map.of(), snapshot(1000, entries));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(index.copiedKinds).containsOnly(Map.entry("src/main/java/Order.java", "source"),
                Map.entry("src/test/java/OrderTest.java", "test"), Map.entry("ui/src/order.spec.ts", "test"));
        // navigation covers main code only: the symbols of the test files are not copied
        assertThat(index.copiedWithSymbols).containsExactly("src/main/java/Order.java");
        assertThat(metrics.chunksEmbedded).isZero();
        assertThat(index.termsRecomputed).isEmpty();
        // the classification is part of the fingerprint: the next run with it is up to date
        assertThat(index.createdSelection).isEqualTo(selectionOf(Map.of()));
    }

    @Test
    void newTestFiles_areIndexedAndEmbedded_withoutExtractingTheirSymbols() {
        List<String> extracted = new ArrayList<>();
        SymbolExtractor recording = new SymbolExtractor() {
            @Override
            public String strategy() {
                return "recording";
            }

            @Override
            public int version() {
                return 1;
            }

            @Override
            public boolean supports(FileClassifier.FileClass fileClass) {
                return true;
            }

            @Override
            public Extraction extract(String path, String text) {
                extracted.add(path);
                return Extraction.NONE;
            }
        };
        byte[] content = "line\n".getBytes(StandardCharsets.UTF_8);
        List<RepositorySnapshots.Entry> entries = List.of("src/main/java/Order.java", "src/test/java/OrderTest.java",
                        "ui/src/order.spec.ts").stream()
                .map(path -> new RepositorySnapshots.Entry(path, "blob-" + path, true, content.length, () -> content))
                .toList();
        IndexingService service = service(Map.of(), snapshot(1000, entries), new SymbolExtraction(List.of(recording)));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(extracted).containsExactly("src/main/java/Order.java");
        assertThat(index.files).extracting(StoredFile::path).containsExactlyInAnyOrder("src/main/java/Order.java",
                "src/test/java/OrderTest.java", "ui/src/order.spec.ts");
        assertThat(metrics.chunksEmbedded).isEqualTo(3);
    }

    /** The selection fingerprint a run with these settings records. */
    private String selectionOf(Map<String, String> settings) {
        FakeIndex probe = new FakeIndex();
        Map<String, String> all = new HashMap<>(settings);
        all.put("jeap.context.repositories[0].id", "repo");
        all.put("jeap.context.repositories[0].uri", "https://example.org/repo.git");
        IndexingProperties properties = new Binder(new MapConfigurationPropertySource(all))
                .bindOrCreate("jeap.context", IndexingProperties.class);
        new IndexingService(properties, repository -> snapshot(1000, List.of()), probe, new ConstantEmbeddingModel(),
                new RecordingMetrics(), new ChunkingStrategies(List.of(), properties.indexing().chunkSize()),
                new SymbolExtraction(List.of()), null, new TermStatistics(probe, Duration.ZERO))
                .index(repository(), false);
        return probe.createdSelection;
    }

    @Test
    void stoppedDuringARun_endsAsFailed_withoutPublishing_andReleasesTheLease() {
        AtomicReference<IndexingService> service = new AtomicReference<>();
        List<RepositorySnapshots.Entry> entries = new ArrayList<>(files(3, 100));
        byte[] content = "line\n".getBytes(StandardCharsets.UTF_8);
        // the service is shut down while the first file is read
        entries.set(0, new RepositorySnapshots.Entry("src/File0.java", "blob0", true, content.length, () -> {
            service.get().stop();
            return content;
        }));
        service.set(service(Map.of(), snapshot(1000, entries)));

        assertThat(service.get().index(repository(), false)).isEqualTo(IndexingService.Outcome.FAILED);

        assertThat(index.published).isFalse();
        assertThat(index.failedWith).contains("shut down");
        assertThat(index.lastOutcome).isEqualTo("FAILED");
        assertThat(index.leaseHeld).isFalse();
    }

    @Test
    void releaseLeases_abandonsTheRunsOfThisInstanceOnly() {
        IndexingService service = service(Map.of(), snapshot(1000, files(1, 100)));

        service.releaseLeases();

        assertThat(index.abandonedOwnerPrefix).endsWith("/").hasSizeGreaterThan(30);
        assertThat(index.abandonedWith).contains("shut down");
    }

    @Test
    void passages_areEmbeddedInTheFormTheModelExpects_withTheModelsFingerprint() {
        PassageModel model = new PassageModel();
        Map<String, String> all = new HashMap<>();
        all.put("jeap.context.repositories[0].id", "repo");
        all.put("jeap.context.repositories[0].uri", "https://example.org/repo.git");
        IndexingProperties properties = new Binder(new MapConfigurationPropertySource(all))
                .bindOrCreate("jeap.context", IndexingProperties.class);
        IndexingService service = new IndexingService(properties, repository -> snapshot(1000, files(2, 100)), index,
                model, metrics, new ChunkingStrategies(List.of(), properties.indexing().chunkSize()),
                new SymbolExtraction(List.of()), null, new TermStatistics(index, Duration.ZERO));

        assertThat(service.index(repository(), false)).isEqualTo(IndexingService.Outcome.INDEXED);

        assertThat(model.embedded).hasSize(2).allSatisfy(text -> assertThat(text).startsWith("passage: src/File"));
        assertThat(index.activeBlobsChunking).endsWith(";passage-model");
    }

    /** Embeds passages behind a marker, as multilingual-e5 expects them, and records what it embedded. */
    private static final class PassageModel implements EmbeddingModel, EmbeddingIdentity {

        private final List<String> embedded = new ArrayList<>();

        @Override
        public String fingerprint() {
            return "passage-model";
        }

        @Override
        public String passage(String text) {
            return "passage: " + text;
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            embedded.addAll(request.getInstructions());
            List<Embedding> embeddings = new ArrayList<>();
            for (int i = 0; i < request.getInstructions().size(); i++) {
                embeddings.add(new Embedding(new float[]{1, 0}, i));
            }
            return new EmbeddingResponse(embeddings);
        }

        @Override
        public float[] embed(Document document) {
            return new float[]{1, 0};
        }
    }

    private IndexingService service(Map<String, String> settings, RepositorySnapshots.Snapshot snapshot) {
        return service(settings, snapshot, new SymbolExtraction(List.of()));
    }

    private IndexingService service(Map<String, String> settings, RepositorySnapshots.Snapshot snapshot,
                                    SymbolExtraction symbolExtraction) {
        Map<String, String> all = new HashMap<>(settings);
        all.put("jeap.context.repositories[0].id", "repo");
        all.put("jeap.context.repositories[0].uri", "https://example.org/repo.git");
        IndexingProperties properties = new Binder(new MapConfigurationPropertySource(all))
                .bindOrCreate("jeap.context", IndexingProperties.class);
        return new IndexingService(properties, repository -> snapshot, index, new ConstantEmbeddingModel(), metrics,
                new ChunkingStrategies(List.of(), properties.indexing().chunkSize()), symbolExtraction,
                null, new TermStatistics(index, Duration.ZERO));
    }

    private static IndexingProperties.Repository repository() {
        return new IndexingProperties.Repository("repo", "https://example.org/repo.git", null, null, null, null, "default");
    }

    private static List<RepositorySnapshots.Entry> files(int count, int size) {
        return IntStream.range(0, count).mapToObj(i -> {
            byte[] content = ("line\n".repeat(size / 5)).getBytes(StandardCharsets.UTF_8);
            return new RepositorySnapshots.Entry("src/File" + i + ".java", "blob" + i, true, content.length,
                    () -> content);
        }).toList();
    }

    private static RepositorySnapshots.Snapshot snapshot(long sizeOnDisk, List<RepositorySnapshots.Entry> entries) {
        return new RepositorySnapshots.Snapshot() {
            @Override
            public String commitSha() {
                return "c0ffee";
            }

            @Override
            public String branch() {
                return "main";
            }

            @Override
            public long sizeOnDisk() {
                return sizeOnDisk;
            }

            @Override
            public void forEachEntry(RepositorySnapshots.EntryVisitor visitor) {
                entries.forEach(visitor::visit);
            }

            @Override
            public void close() {
                // nothing to release
            }
        };
    }

    private static final class ConstantEmbeddingModel implements EmbeddingModel {
        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> embeddings = new ArrayList<>();
            for (int i = 0; i < request.getInstructions().size(); i++) {
                embeddings.add(new Embedding(new float[]{1, 0}, i));
            }
            return new EmbeddingResponse(embeddings);
        }

        @Override
        public float[] embed(Document document) {
            return new float[]{1, 0};
        }
    }

    private static final class RecordingMetrics implements IndexingMetrics {
        private final List<String> outcomes = new ArrayList<>();
        private Duration runDuration;
        private Map<String, Duration> phases;
        private int filesIndexed;
        private int reused;
        private Map<String, Integer> skipped = Map.of();
        private int chunksEmbedded;

        @Override
        public void runCompleted(String repositoryId, String corpus, String outcome, Duration duration) {
            outcomes.add(outcome);
            runDuration = duration;
        }

        @Override
        public void runPhases(String repositoryId, String corpus, Map<String, Duration> phases) {
            this.phases = phases;
        }

        @Override
        public void allRunsCompleted(String trigger, Duration duration) {
            // not part of a single run
        }

        @Override
        public void filesIndexed(String repositoryId, String corpus, int indexed, int reused, int parserFallbacks,
                                 Map<String, Integer> skipped) {
            this.filesIndexed = indexed;
            this.reused = reused;
            this.skipped = skipped;
        }

        @Override
        public void chunksEmbedded(String repositoryId, String corpus, int chunks, Duration duration) {
            chunksEmbedded += chunks;
        }

        @Override
        public void searchCompleted(Duration embedding, Duration semantic, Duration lexical, Duration testsHint,
                                    int results) {
            // not part of indexing
        }

        @Override
        public void discoveryCompleted(String source, String outcome, Duration duration) {
            // not part of indexing
        }

        @Override
        public void discoveredRepositories(String source, int repositories) {
            // not part of indexing
        }

        @Override
        public void repositoryRemoved() {
            // not part of indexing
        }
    }

    private static final class FakeIndex implements IndexRepository {
        private final List<StoredFile> files = new ArrayList<>();
        private final List<String> copied = new ArrayList<>();
        private final Map<String, String> copiedKinds = new LinkedHashMap<>();
        private final List<String> copiedWithSymbols = new ArrayList<>();
        private Map<String, String> activeBlobs = Map.of();
        private String activeBlobsChunking;
        private ActiveRevision active;
        private String createdSelection;
        private int createdTermVersion;
        private final List<String> termsRecomputed = new ArrayList<>();
        private String recomputedTerms;
        private boolean leaseHeld;
        private boolean revisionCreated;
        private boolean published;
        private Map<String, Integer> skipped = Map.of();
        private String failedWith;
        private String lastOutcome;
        private String lastError;
        private String abandonedOwnerPrefix;
        private String abandonedWith;
        private final CountDownLatch termFrequenciesRefreshed = new CountDownLatch(1);

        @Override
        public boolean tryAcquire(String repositoryId, String owner, Duration leaseTimeout) {
            leaseHeld = true;
            return true;
        }

        @Override
        public void whileOwned(String repositoryId, String owner, Runnable action) {
            action.run();
        }

        @Override
        public void release(String repositoryId, String owner) {
            leaseHeld = false;
        }

        @Override
        public int abandonRuns(String ownerPrefix, String error) {
            abandonedOwnerPrefix = ownerPrefix;
            abandonedWith = error;
            return 0;
        }

        @Override
        public boolean isRunning(String repositoryId, Duration leaseTimeout) {
            return leaseHeld;
        }

        @Override
        public void recordRun(String repositoryId, String outcome, String error) {
            lastOutcome = outcome;
            lastError = error;
        }

        @Override
        public Optional<String> activeCommitSha(String repositoryId) {
            return Optional.empty();
        }

        @Override
        public Optional<ActiveRevision> activeRevision(String repositoryId) {
            return Optional.ofNullable(active);
        }

        @Override
        public UUID createRevision(String repositoryId, String branch, String commitSha, String chunking,
                                   String selection, int termVersion) {
            revisionCreated = true;
            createdSelection = selection;
            createdTermVersion = termVersion;
            return UUID.randomUUID();
        }

        @Override
        public int recomputeIdentifierTerms(UUID revisionId, Collection<String> paths,
                                            UnaryOperator<String> termsOfContent) {
            termsRecomputed.addAll(paths);
            recomputedTerms = termsOfContent.apply("ENV JAVA_TOOL_OPTIONS=-Xmx1g");
            return paths.size();
        }

        @Override
        public Map<String, String> activeBlobs(String repositoryId, String chunking) {
            activeBlobsChunking = chunking;
            return activeBlobs;
        }

        @Override
        public int copyFromActive(String repositoryId, UUID revisionId, Map<String, String> contentKinds,
                                  Collection<String> withSymbols) {
            copied.addAll(contentKinds.keySet());
            copiedKinds.putAll(contentKinds);
            copiedWithSymbols.addAll(withSymbols);
            return contentKinds.size();
        }

        @Override
        public void insertFile(UUID revisionId, StoredFile file) {
            files.add(file);
        }

        @Override
        public void insertChunks(UUID revisionId, String repositoryId, List<StoredChunk> chunks) {
            // counted by the run
        }

        @Override
        public void publish(String repositoryId, UUID revisionId, int fileCount, int chunkCount, int reusedFiles,
                            Map<String, Integer> skipped) {
            published = true;
            this.skipped = new LinkedHashMap<>(skipped);
        }

        @Override
        public void fail(String repositoryId, UUID revisionId, String error, int fileCount, int chunkCount,
                         Map<String, Integer> skipped) {
            failedWith = error;
        }

        @Override
        public void refreshTermFrequencies() {
            termFrequenciesRefreshed.countDown();
        }

        @Override
        public boolean hasTermFrequencies() {
            return true;
        }

        @Override
        public OptionalInt embeddingDimensions() {
            return OptionalInt.of(384);
        }

        @Override
        public boolean indexTermsForSimilarity() {
            return false;
        }

        @Override
        public java.util.Set<String> indexedRepositoryIds() {
            return java.util.Set.of();
        }

        @Override
        public Removal remove(String repositoryId, java.time.Instant missingSince, Duration leaseTimeout) {
            throw new UnsupportedOperationException("not part of indexing");
        }

        @Override
        public Map<String, RepositoryStatus> status(Collection<String> repositoryIds) {
            return Map.of();
        }

        @Override
        public Map<String, Integer> languages(UUID revisionId) {
            return Map.of();
        }

        @Override
        public Optional<StoredFileContent> activeFile(String repositoryId, String path) {
            return Optional.empty();
        }
    }
}
