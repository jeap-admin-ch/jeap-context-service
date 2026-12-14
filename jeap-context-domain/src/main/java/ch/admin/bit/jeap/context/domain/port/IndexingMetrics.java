package ch.admin.bit.jeap.context.domain.port;

import java.time.Duration;
import java.util.Map;

/**
 * What indexing, discovery and search report about themselves. The repository id is a tag: it comes from the
 * configuration or from the configured sources, so the number of values is bounded.
 */
public interface IndexingMetrics {

    /**
     * An indexing run of one repository ended with the given outcome ({@code INDEXED}, {@code FAILED}, ...). The
     * duration is the whole run: clone, chunking, embedding and publishing, without the time waiting in the queue.
     */
    void runCompleted(String repositoryId, String corpus, String outcome, Duration duration);

    /**
     * Where the time of an indexing run of one repository went: the phases it reached ({@code clone}, {@code read},
     * {@code embed}, {@code write}, {@code copy}, {@code terms}, {@code publish}), each with the time of all its
     * steps. Reported once per run, after {@link #runCompleted}; the phases together take at most the run's duration.
     */
    void runPhases(String repositoryId, String corpus, Map<String, Duration> phases);

    /**
     * A run over all configured repositories ended, started by the given trigger ({@code schedule} or {@code api}).
     * The duration is from the start of the first repository's run to the end of the last one's.
     */
    void allRunsCompleted(String trigger, Duration duration);

    /**
     * The files of a published run: indexed (of which reused unchanged from the previous revision), the files a
     * structure-aware strategy failed on, and the files skipped per reason.
     */
    void filesIndexed(String repositoryId, String corpus, int indexed, int reused, int parserFallbacks, Map<String, Integer> skipped);

    /** One call of the embedding model. */
    void chunksEmbedded(String repositoryId, String corpus, int chunks, Duration duration);

    /**
     * One hybrid search, with the time each retrieval path took.
     *
     * @param testsHint the time counting the test code left out of it, or {@code null} if none was left out
     */
    void searchCompleted(Duration embedding, Duration semantic, Duration lexical, Duration testsHint, int results);

    /**
     * One discovery of a source ended.
     *
     * @param source   the key of the source ({@code github:<organisation>}, {@code bitbucket:<project key>})
     * @param outcome  {@code SUCCEEDED} or {@code FAILED}
     * @param duration how long listing it took
     */
    void discoveryCompleted(String source, String outcome, Duration duration);

    /** The repositories of a source the catalog holds now: listed, filtered and with an id of their own. */
    void discoveredRepositories(String source, int repositories);

    /** A repository that was neither configured nor discovered any more was removed from the index. */
    void repositoryRemoved();
}
