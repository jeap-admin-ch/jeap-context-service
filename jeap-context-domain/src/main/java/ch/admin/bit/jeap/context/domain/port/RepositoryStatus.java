package ch.admin.bit.jeap.context.domain.port;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The indexing status of one repository.
 *
 * @param repositoryId   the repository
 * @param runState       {@code RUNNING} while an indexing run holds it, {@code IDLE} otherwise
 * @param runStartedAt   when the current or last run started
 * @param lastRunOutcome {@code INDEXED}, {@code UP_TO_DATE} or {@code FAILED}
 * @param lastRunAt      when the last run ended
 * @param lastError      why the last run failed, if it did
 * @param activeRevision the revision queries see, if any
 */
public record RepositoryStatus(String repositoryId, String runState, Instant runStartedAt, String lastRunOutcome,
                               Instant lastRunAt, String lastError, ActiveRevision activeRevision) {

    /**
     * @param reusedFiles     files taken over unchanged from the previous revision, without parsing or embedding
     * @param strategies      files per chunking strategy
     * @param parserFallbacks files a structure-aware strategy failed on, chunked generically
     * @param symbolCount     definitions found, for code navigation - in main code; test code has none
     * @param referenceCount  references found, in main code as well
     */
    public record ActiveRevision(UUID id, String branch, String commitSha, Instant indexedAt, int fileCount,
                                 int chunkCount, Map<String, Integer> skipped, int reusedFiles,
                                 Map<String, Integer> strategies, int parserFallbacks, int symbolCount,
                                 int referenceCount) {
    }
}
