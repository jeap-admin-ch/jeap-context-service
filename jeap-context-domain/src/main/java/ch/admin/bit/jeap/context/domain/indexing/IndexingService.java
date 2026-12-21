package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.ingest.ChunkingStrategies;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;
import ch.admin.bit.jeap.context.domain.ingest.FilePolicy;
import ch.admin.bit.jeap.context.domain.ingest.GenericTextChunker;
import ch.admin.bit.jeap.context.domain.ingest.IdentifierTerms;
import ch.admin.bit.jeap.context.domain.ingest.SkipReason;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtraction;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtractor;
import ch.admin.bit.jeap.context.domain.indexing.RunPhases.Phase;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.RepositorySnapshots;
import ch.admin.bit.jeap.context.domain.port.StoredChunk;
import ch.admin.bit.jeap.context.domain.port.StoredFile;
import ch.admin.bit.jeap.context.domain.port.SymbolRepository;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Indexes the head commit of a repository's configured branch.
 * <p>
 * A run writes a new revision next to the active one and publishes it only when every file has been written, so
 * queries never see a half-indexed repository, and a failed run leaves the previous revision as it was and can simply
 * be repeated. A commit that is already the active one is not indexed again - as long as the active revision was
 * indexed with the same file selection, limits, chunking, classification, navigation scope and term extraction; when
 * one of them changed, the commit is indexed again on the next run. A file whose Git blob is unchanged is copied from
 * the active revision with its chunks and embeddings instead of being parsed and embedded again - embedding is the
 * expensive part -, with the content kind of the current classification ({@link FileClassifier#VERSION}) and with its
 * symbols only if code navigation covers it ({@link SymbolExtraction#covers}: not test code), and when only the term
 * extraction changed, the copied chunks get their terms recomputed. A run that exceeds a limit of the repository
 * ({@link IndexingProperties.Limits}) stops and publishes nothing.
 * <p>
 * Every run measures its phases ({@link RunPhases}): the log line of the run lists them, and they are reported as
 * metrics, so a slow run shows whether the clone, the embedding model or the database took the time.
 */
public class IndexingService {

    private static final Logger log = LoggerFactory.getLogger(IndexingService.class);

    /**
     * How a run ended. {@code EMPTY}: the repository has no commit yet - nothing to index, and no failure; its index,
     * if it has one, stays as it is.
     */
    public enum Outcome { INDEXED, UP_TO_DATE, EMPTY, FAILED, LIMIT_EXCEEDED, ALREADY_RUNNING }

    private final IndexingProperties properties;
    private final RepositorySnapshots snapshots;
    private final IndexRepository index;
    private final EmbeddingModel embeddingModel;
    private final EmbeddingIdentity embeddingIdentity;
    private final String embeddingFingerprint;
    private final IndexingMetrics metrics;
    private final ChunkingStrategies chunking;
    private final SymbolExtraction symbolExtraction;
    private final SymbolRepository symbols;
    private final TermStatistics termStatistics;
    private final String instanceId = UUID.randomUUID().toString();
    private volatile boolean stopping;

    private static final int REUSE_BATCH = 500;

    public IndexingService(IndexingProperties properties, RepositorySnapshots snapshots, IndexRepository index,
                           EmbeddingModel embeddingModel, IndexingMetrics metrics, ChunkingStrategies chunking,
                           SymbolExtraction symbolExtraction, SymbolRepository symbols,
                           TermStatistics termStatistics) {
        this.properties = properties;
        this.snapshots = snapshots;
        this.index = index;
        this.embeddingModel = embeddingModel;
        this.embeddingIdentity = EmbeddingIdentity.of(embeddingModel);
        this.embeddingFingerprint = embeddingIdentity.fingerprint();
        this.metrics = metrics;
        this.chunking = chunking;
        this.symbolExtraction = symbolExtraction;
        this.symbols = symbols;
        this.termStatistics = termStatistics;
    }

    public Outcome index(IndexingProperties.Repository repository, boolean force) {
        String owner = newRunOwner();
        if (!index.tryAcquire(repository.id(), owner, properties.indexing().leaseTimeout())) {
            log.info("Repository {} is being indexed by another run", repository.id());
            return Outcome.ALREADY_RUNNING;
        }
        try {
            return indexClaimed(repository, force, owner, true);
        } finally {
            index.release(repository.id(), owner);
        }
    }

    /** A new lease owner of this instance: {@link #releaseLeases()} releases the leases held under it. */
    public String newRunOwner() {
        return instanceId + "/" + UUID.randomUUID();
    }

    Outcome indexClaimed(IndexingProperties.Repository repository, boolean force, String owner, boolean refreshTerms) {
        long started = System.nanoTime();
        Run run = new Run(repository, owner, refreshTerms);
        Outcome outcome = run.execute(force);
        metrics.runCompleted(repository.id(), repository.corpus(), outcome.name(), Duration.ofNanos(System.nanoTime() - started));
        metrics.runPhases(repository.id(), repository.corpus(), run.phases.reached());
        return outcome;
    }

    /**
     * Asks the runs of this instance to end: each one stops at its next file or embedding batch and ends as failed -
     * its revision is removed, the previous one stays active - and releases its lease. For the shutdown of the
     * instance; there is no way back.
     */
    public void stop() {
        stopping = true;
    }

    /**
     * Releases the leases this instance still holds - of runs that did not end after {@link #stop()}, e.g. one
     * waiting for a clone - so that the repositories are not locked until the lease timeout.
     */
    public void releaseLeases() {
        int released = index.abandonRuns(instanceId + "/", STOPPED);
        if (released > 0) {
            log.warn("Released the leases of {} repositories whose runs did not end before the shutdown", released);
        }
    }

    private static final String STOPPED = "the service shut down during the run";

    /** Ends a run when the service shuts down; the run then ends as failed, through the usual path. */
    private static final class StoppedException extends RuntimeException {
        private StoppedException() {
            super(STOPPED);
        }
    }

    /** The state of one run: the policy, the counters and the chunks waiting for their embeddings. */
    private final class Run {

        private final IndexingProperties.Repository repository;
        private final IndexingProperties.Limits limits;
        private final FilePolicy policy;
        private final String selection;
        private final Map<SkipReason, Integer> skipped = new EnumMap<>(SkipReason.class);
        private final List<PendingChunk> pending = new ArrayList<>();
        /** The files to copy from the active revision, with their content kinds under the current classification. */
        private final Map<String, String> pendingReuse = new LinkedHashMap<>();
        /** Those of {@link #pendingReuse} whose symbols and references are copied too: the ones navigation covers. */
        private final Set<String> pendingReuseSymbols = new HashSet<>();
        private final RunPhases phases = new RunPhases(System::nanoTime);
        private Map<String, String> activeBlobs = Map.of();
        private UUID revisionId;
        private int files;
        private int chunks;
        private int reused;
        private int termsRecomputed;
        private boolean recomputeTerms;
        private int parserFallbacks;
        private long indexedBytes;

        private final String owner;
        private final boolean refreshTerms;

        private Run(IndexingProperties.Repository repository, String owner, boolean refreshTerms) {
            this.owner = owner;
            this.refreshTerms = refreshTerms;
            this.repository = repository;
            this.limits = properties.indexing().limits();
            List<String> includes = Stream.concat(properties.indexing().includePatterns().stream(),
                    repository.includePatterns().stream()).toList();
            List<String> excludes = Stream.concat(properties.indexing().excludePatterns().stream(),
                    repository.excludePatterns().stream()).toList();
            this.policy = new FilePolicy(properties.indexing().maxFileSize().toBytes(), includes, excludes);
            this.selection = selection(includes, excludes);
        }

        /**
         * The fingerprint of everything that decides which files a commit is indexed with, how they are chunked,
         * how they are classified and which of them have symbols: a commit indexed under another fingerprint is
         * indexed again, even if it did not change. The order of the patterns does not matter.
         */
        private String selection(List<String> includes, List<String> excludes) {
            return sha256(String.join("\n",
                    "include=" + new TreeSet<>(includes),
                    "exclude=" + new TreeSet<>(excludes),
                    "max-file-size=" + properties.indexing().maxFileSize().toBytes(),
                    "limits=" + limits,
                    "chunking=" + chunkingFingerprint(),
                    "classification=" + FileClassifier.VERSION,
                    "navigation=" + SymbolExtraction.SCOPE_VERSION));
        }

        /** How files are chunked and their symbols extracted: files are reused only under the same fingerprint. */
        private String chunkingFingerprint() {
            return chunking.fingerprint() + ";" + symbolExtraction.fingerprint() + ";" + embeddingFingerprint;
        }

        private Outcome execute(boolean force) {
            try (RepositorySnapshots.Snapshot snapshot = phases.time(Phase.CLONE, () -> snapshots.open(repository))) {
                checkLimit(snapshot.sizeOnDisk() > limits.maxCloneSize().toBytes(),
                        "the clone is %d bytes, more than max-clone-size (%s)",
                        snapshot.sizeOnDisk(), limits.maxCloneSize());
                Optional<IndexRepository.ActiveRevision> active = index.activeRevision(repository.id());
                if (!force && active.isPresent() && active.get().commitSha().equals(snapshot.commitSha())) {
                    if (selection.equals(active.get().selection())
                            && active.get().termVersion() == IdentifierTerms.VERSION) {
                        recordOutcome(Outcome.UP_TO_DATE, null);
                        log.info("Repository {} is up to date at {} ({})", repository.id(), snapshot.commitSha(),
                                phases.ofReached());
                        return Outcome.UP_TO_DATE;
                    }
                    log.info("Repository {} is indexed at {} with other settings or terms: indexing it again",
                            repository.id(), snapshot.commitSha());
                }
                String fingerprint = chunkingFingerprint();
                activeBlobs = force ? Map.of() : index.activeBlobs(repository.id(), fingerprint);
                // reused chunks keep their embeddings; only their terms are recomputed if they were extracted otherwise
                recomputeTerms = !activeBlobs.isEmpty()
                        && active.map(revision -> revision.termVersion() != IdentifierTerms.VERSION).orElse(false);
                revisionId = index.createRevision(repository.id(), snapshot.branch(), snapshot.commitSha(), fingerprint,
                        selection, IdentifierTerms.VERSION);
                long started = System.nanoTime();
                snapshot.forEachEntry(this::visit);
                flush();
                flushReuse();
                phases.run(Phase.PUBLISH, () -> index.whileOwned(repository.id(), owner, () -> {
                    index.publish(repository.id(), revisionId, files, chunks, reused, skippedById());
                    index.recordRun(repository.id(), Outcome.INDEXED.name(), null);
                }));
                if (refreshTerms) {
                    termStatistics.refreshSoon();
                }
                metrics.filesIndexed(repository.id(), repository.corpus(), files, reused, parserFallbacks, skippedById());
                log.info("Indexed repository {} at {}: {} files ({} reused, {} parser fallbacks), {} chunks ({} with "
                                + "recomputed terms), skipped {} in {} ms ({})", repository.id(), snapshot.commitSha(),
                        files, reused, parserFallbacks, chunks, termsRecomputed, skippedById(),
                        (System.nanoTime() - started) / 1_000_000, phases.all());
                return Outcome.INDEXED;
            } catch (RepositorySnapshots.EmptyRepositoryException e) {
                recordOutcome(Outcome.EMPTY, null);
                log.info("Repository {} is empty: nothing to index ({})", repository.id(), phases.ofReached());
                return Outcome.EMPTY;
            } catch (LimitExceededException e) {
                return failed(Outcome.LIMIT_EXCEEDED, e);
            } catch (RuntimeException e) {
                return failed(Outcome.FAILED, e);
            }
        }

        private Outcome failed(Outcome outcome, RuntimeException e) {
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            String reached = phases.ofReached();
            String timing = reached.isEmpty() ? "" : " (" + reached + ")";
            if (outcome == Outcome.LIMIT_EXCEEDED || e instanceof StoppedException) {
                log.warn("Indexing repository {} stopped: {}{}", repository.id(), error, timing);
            } else {
                log.error("Indexing repository {} failed: {}{}", repository.id(), error, timing, e);
            }
            index.whileOwned(repository.id(), owner, () -> {
                if (revisionId != null) {
                    index.fail(repository.id(), revisionId, error, files, chunks, skippedById());
                }
                index.recordRun(repository.id(), outcome.name(), error);
            });
            return outcome;
        }

        private void recordOutcome(Outcome outcome, String error) {
            index.whileOwned(repository.id(), owner, () -> index.recordRun(repository.id(), outcome.name(), error));
        }

        private void visit(RepositorySnapshots.Entry entry) {
            stopIfAsked();
            if (!entry.regularFile()) {
                skip(SkipReason.NOT_A_FILE);
                return;
            }
            Optional<SkipReason> reason = policy.beforeLoading(entry.path(), entry.size());
            if (reason.isPresent()) {
                skip(reason.get());
                return;
            }
            if (entry.blobId().equals(activeBlobs.get(entry.path()))) {
                // unchanged since the active revision: copied with its chunks and embeddings, not read
                countFile(entry);
                reused++;
                FileClassifier.FileClass fileClass = FileClassifier.classify(entry.path());
                pendingReuse.put(entry.path(), fileClass.contentKind().id());
                if (SymbolExtraction.covers(fileClass)) {
                    pendingReuseSymbols.add(entry.path());
                }
                if (pendingReuse.size() >= REUSE_BATCH) {
                    flushReuse();
                }
                return;
            }
            FilePolicy.Decoded decoded = phases.time(Phase.READ, () -> FilePolicy.decode(entry.content().load()));
            if (decoded.skipReason() != null) {
                skip(decoded.skipReason());
                return;
            }
            countFile(entry);
            String text = decoded.text();
            FileClassifier.FileClass fileClass = FileClassifier.classify(entry.path());
            ChunkingStrategies.ChunkedFile chunked = phases.time(Phase.READ, () -> chunking.chunk(fileClass, text));
            if (chunked.fallback()) {
                parserFallbacks++;
            }
            StoredFile file = new StoredFile(entry.path(), entry.blobId(), fileClass.language(),
                    fileClass.fileType(), fileClass.contentKind().id(), (int) entry.size(),
                    GenericTextChunker.lineCount(text), text, chunked.strategy(), chunked.fallback());
            phases.run(Phase.WRITE, () -> index.insertFile(revisionId, file));
            if (SymbolExtraction.covers(fileClass)) {
                extractSymbols(entry.path(), fileClass, text);
            }
            for (GenericTextChunker.TextChunk chunk : chunked.chunks()) {
                checkLimit(chunks + pending.size() + 1 > limits.maxChunks(),
                        "it has more than max-chunks (%d) chunks", limits.maxChunks());
                pending.add(new PendingChunk(entry.path(), fileClass, chunked.strategy(), chunk));
                if (pending.size() >= properties.indexing().embeddingBatchSize()) {
                    flush();
                }
            }
        }

        private void extractSymbols(String path, FileClassifier.FileClass fileClass, String text) {
            SymbolExtractor.Extraction extraction = phases.time(Phase.READ,
                    () -> symbolExtraction.extract(fileClass, path, text));
            if (!extraction.symbols().isEmpty() || !extraction.references().isEmpty()) {
                phases.run(Phase.WRITE, () -> symbols.insert(revisionId, repository.id(), extraction.symbols(),
                        extraction.references()));
            }
        }

        private void countFile(RepositorySnapshots.Entry entry) {
            checkLimit(files + 1 > limits.maxFiles(), "it has more than max-files (%d) files to index",
                    limits.maxFiles());
            checkLimit(indexedBytes + entry.size() > limits.maxIndexedSize().toBytes(),
                    "it has more than max-indexed-size (%s) of text to index", limits.maxIndexedSize());
            files++;
            indexedBytes += entry.size();
        }

        private void stopIfAsked() {
            if (stopping) {
                throw new StoppedException();
            }
        }

        private void flushReuse() {
            if (pendingReuse.isEmpty()) {
                return;
            }
            chunks += phases.time(Phase.COPY,
                    () -> index.copyFromActive(repository.id(), revisionId, pendingReuse, pendingReuseSymbols));
            if (recomputeTerms) {
                termsRecomputed += phases.time(Phase.TERMS,
                        () -> index.recomputeIdentifierTerms(revisionId, pendingReuse.keySet(),
                                IdentifierTerms::forIndex));
            }
            pendingReuse.clear();
            pendingReuseSymbols.clear();
            checkLimit(chunks > limits.maxChunks(), "it has more than max-chunks (%d) chunks", limits.maxChunks());
        }

        private void flush() {
            if (pending.isEmpty()) {
                return;
            }
            stopIfAsked();
            // The path and the heading path are embedded with the content: they often say what it is about.
            List<String> texts = pending.stream().map(p -> embeddingIdentity.passage(p.path() + "\n"
                    + (p.chunk().headingPath() == null ? "" : p.chunk().headingPath() + "\n")
                    + p.chunk().content())).toList();
            long started = System.nanoTime();
            List<float[]> embeddings = phases.time(Phase.EMBED, () -> embeddingModel.embed(texts));
            metrics.chunksEmbedded(repository.id(), repository.corpus(), texts.size(), Duration.ofNanos(System.nanoTime() - started));
            phases.run(Phase.WRITE, () -> insertChunks(embeddings));
            pending.clear();
        }

        /** Stores the pending chunks with their embeddings and terms. */
        private void insertChunks(List<float[]> embeddings) {
            List<StoredChunk> stored = new ArrayList<>(pending.size());
            for (int i = 0; i < pending.size(); i++) {
                PendingChunk p = pending.get(i);
                GenericTextChunker.TextChunk chunk = p.chunk();
                stored.add(new StoredChunk(chunkId(p.path(), chunk.index()), p.path(), chunk.index(),
                        chunk.startLine(), chunk.endLine(), p.fileClass().language(), p.fileClass().fileType(),
                        p.fileClass().contentKind().id(), p.strategy(), chunk.content(),
                        sha256(chunk.content()), IdentifierTerms.forIndex(chunk.content()), embeddings.get(i),
                        chunk.headingPath(), chunk.symbolName(), chunk.symbolKind()));
            }
            index.insertChunks(revisionId, repository.id(), stored);
            chunks += stored.size();
        }

        private void checkLimit(boolean exceeded, String reason, Object... args) {
            if (exceeded) {
                throw new LimitExceededException("Repository '%s' exceeds a limit: %s"
                        .formatted(repository.id(), reason.formatted(args)));
            }
        }

        private UUID chunkId(String path, int index) {
            return UUID.nameUUIDFromBytes((revisionId + "\n" + path + "\n" + index).getBytes(StandardCharsets.UTF_8));
        }

        private void skip(SkipReason reason) {
            skipped.merge(reason, 1, Integer::sum);
        }

        private Map<String, Integer> skippedById() {
            Map<String, Integer> byId = new LinkedHashMap<>();
            skipped.forEach((reason, count) -> byId.put(reason.id(), count));
            return byId;
        }
    }

    private record PendingChunk(String path, FileClassifier.FileClass fileClass, String strategy,
                                GenericTextChunker.TextChunk chunk) {
    }

    private static final class LimitExceededException extends RuntimeException {
        private LimitExceededException(String message) {
            super(message);
        }
    }

    private static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
