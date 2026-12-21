package ch.admin.bit.jeap.context.domain.port;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * The index: the lease on a repository, its revisions and their files and chunks, and the status read from them.
 * <p>
 * A revision is written while it is not visible and published at once: {@link #publish} makes it the one queries
 * see and removes every other revision of the repository, in one transaction.
 */
public interface IndexRepository {

    /**
     * Takes the lease on a repository for an indexing run. Fails if another run holds it, unless that run started
     * longer than the lease timeout ago - then it is taken to be dead.
     */
    boolean tryAcquire(String repositoryId, String owner, Duration leaseTimeout);

    /** Executes a final state transition only while this run still owns the repository. */
    void whileOwned(String repositoryId, String owner, Runnable action);

    void release(String repositoryId, String owner);

    /**
     * Releases every lease still held by an owner starting with the prefix and records the run as failed with the
     * error - for an instance shutting down while a run did not end in time. Without this, the repository would stay
     * locked until the lease timeout.
     *
     * @return the number of leases released
     */
    int abandonRuns(String ownerPrefix, String error);

    boolean isRunning(String repositoryId, Duration leaseTimeout);

    void recordRun(String repositoryId, String outcome, String error);

    Optional<String> activeCommitSha(String repositoryId);

    /** What the active revision of a repository was indexed from and how, or nothing if it has none. */
    Optional<ActiveRevision> activeRevision(String repositoryId);

    /**
     * @param chunking    the fingerprint of how its files are chunked (see {@code ChunkingStrategies#fingerprint})
     * @param selection   the fingerprint of everything that decides which files are indexed and how
     * @param termVersion the version of the term extraction its chunks are indexed with
     */
    UUID createRevision(String repositoryId, String branch, String commitSha, String chunking, String selection,
                        int termVersion);

    /**
     * The Git blob id of every file of the active revision, by path - if the active revision was chunked with the
     * given fingerprint. Otherwise, or without an active revision, nothing: no file can be reused.
     */
    Map<String, String> activeBlobs(String repositoryId, String chunking);

    /**
     * Copies files with their chunks (embeddings included) from the active revision into a new one, and the
     * definitions and references of those given in {@code withSymbols}. The files and their chunks get the content
     * kind given for them, not the one they had: so a file classified otherwise since the active revision was indexed
     * changes its kind without being embedded again, and a file navigation no longer covers loses its symbols.
     *
     * @param contentKinds the paths of the files to copy, each with its content kind under the current classification
     * @param withSymbols  the paths among them whose definitions and references are copied as well
     * @return the number of chunks copied
     */
    int copyFromActive(String repositoryId, UUID revisionId, Map<String, String> contentKinds,
                       Collection<String> withSymbols);

    /**
     * Recomputes the identifier terms of the chunks of the given files in a revision from their content - for chunks
     * copied from a revision indexed under another version of the term extraction. Their embeddings stay as they are.
     *
     * @return the number of chunks whose terms were recomputed
     */
    int recomputeIdentifierTerms(UUID revisionId, Collection<String> paths, UnaryOperator<String> termsOfContent);

    void insertFile(UUID revisionId, StoredFile file);

    void insertChunks(UUID revisionId, String repositoryId, List<StoredChunk> chunks);

    /**
     * Makes a completely written revision the active one and removes every other revision of the repository. The
     * strategies and fallbacks of its files are counted from what was written.
     */
    void publish(String repositoryId, UUID revisionId, int fileCount, int chunkCount, int reusedFiles,
                 Map<String, Integer> skipped);

    /**
     * Records a failed run and removes what it wrote. The active revision stays as it is; earlier failed revisions
     * are removed, so that only the latest failure is reported.
     */
    void fail(String repositoryId, UUID revisionId, String error, int fileCount, int chunkCount,
              Map<String, Integer> skipped);

    /**
     * Counts in how many chunks of the active revisions each term occurs and replaces the previous counts, which
     * {@code ChunkRetrieval#termFrequencies} reads. Reads every active chunk, so it belongs after a publish, never into
     * a query. Terms in only a few chunks are not stored.
     */
    void refreshTermFrequencies();

    /** Whether the term frequencies were ever computed. */
    boolean hasTermFrequencies();

    /**
     * The number of dimensions the index stores an embedding with - that of the database schema, which every
     * embedding must have. Empty if the schema does not fix it.
     */
    OptionalInt embeddingDimensions();

    /**
     * Creates the trigram index over the stored terms that {@code ChunkRetrieval#similarTerms} needs, if the database
     * offers trigram similarity ({@code pg_trgm}) and the index does not exist yet. Without {@code pg_trgm} it does
     * nothing: search then runs without typo tolerance.
     *
     * @return whether the index exists now
     */
    boolean indexTermsForSimilarity();

    /**
     * The ids of every repository the index holds anything of - a revision, a lease, a recorded run - whether it is
     * still configured or discovered or not.
     */
    Set<String> indexedRepositoryIds();

    /**
     * Removes a repository from the index: its revisions with their files, chunks and symbols, and its status. In one
     * transaction, validates the observed missing-since mark, acquires the lease and unpublishes the active revision.
     * Queries then stop seeing the index. Deletes in batches, each in a transaction of its own, so that a
     * large repository neither holds a long transaction nor locks the tables. Removal that stops halfway leaves an
     * unpublished remainder, which the next removal of the same repository deletes.
     *
     * A queued request of the repository leaves its batch with it; a batch left without requests ends with the removal.
     *
     * @return whether removal succeeded and which batches ended. A stale mark or an active lease prevents removal.
     */
    Removal remove(String repositoryId, Instant missingSince, Duration leaseTimeout);

    /** The status of the given repositories, keyed by id; repositories never indexed are absent. */
    Map<String, RepositoryStatus> status(Collection<String> repositoryIds);

    /** Files per language in a revision. */
    Map<String, Integer> languages(UUID revisionId);

    /** A file of the active revision of a repository. */
    Optional<StoredFileContent> activeFile(String repositoryId, String path);

    /**
     * What decides whether the active revision is up to date.
     *
     * @param commitSha   the commit it was indexed from
     * @param selection   the fingerprint of the file selection and chunking it was indexed with, or none for a
     *                    revision from before it was recorded
     * @param termVersion the version of the term extraction of its chunks
     */
    record ActiveRevision(String commitSha, String selection, int termVersion) {
    }

    /**
     * @param removed      false, and nothing removed, if an indexing run holds the repository
     * @param endedBatches the batches of runs that ended because their last request was the removed repository's
     */
    record Removal(boolean removed, List<IndexingQueue.CompletedBatch> endedBatches) {

        public static final Removal NOT_REMOVED = new Removal(false, List.of());

        public Removal {
            endedBatches = List.copyOf(endedBatches);
        }
    }
}
