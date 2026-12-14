package ch.admin.bit.jeap.context.web.api.repositories;

import ch.admin.bit.jeap.context.domain.indexing.RepositoryOverview;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;

import java.time.Instant;
import java.util.Map;

/**
 * A repository known for indexing - configured or discovered -, as the API shows it.
 *
 * @param id     the id the repository is known by
 * @param source {@code configured}, or the source it was discovered from ({@code github:<organisation>},
 *               {@code bitbucket:<project key>})
 * @param uri    where the repository is cloned from
 * @param branch the branch indexed, or none for the default branch of the remote
 * @param status its indexing status, absent if it was never indexed
 */
record RepositoryDto(String id, String corpus, String source, String uri, String branch, IndexStatusDto status) {

    static RepositoryDto from(RepositoryOverview.Entry entry) {
        return new RepositoryDto(entry.repository().id(), entry.repository().corpus(), entry.source(), entry.repository().uri(),
                entry.repository().branch(),
                entry.status() == null ? null : IndexStatusDto.from(entry.status(), entry.languages()));
    }

    /**
     * @param running        whether an indexing run currently holds the repository
     * @param lastRunOutcome {@code INDEXED}, {@code UP_TO_DATE}, {@code EMPTY}, {@code FAILED} or
     *                       {@code LIMIT_EXCEEDED}
     * @param lastError      why the last run failed, if it did
     * @param active         the revision queries see, if any
     */
    record IndexStatusDto(boolean running, String lastRunOutcome, Instant lastRunAt, String lastError,
                          ActiveRevisionDto active) {

        static IndexStatusDto from(RepositoryStatus status, Map<String, Integer> languages) {
            RepositoryStatus.ActiveRevision active = status.activeRevision();
            return new IndexStatusDto("RUNNING".equals(status.runState()), status.lastRunOutcome(),
                    status.lastRunAt(), status.lastError(), active == null ? null : new ActiveRevisionDto(
                    active.branch(), active.commitSha(), active.indexedAt(), active.fileCount(), active.chunkCount(),
                    active.reusedFiles(), active.strategies(), active.parserFallbacks(), active.skipped(),
                    languages));
        }
    }

    /**
     * @param reusedFiles     files taken over unchanged from the previous revision
     * @param strategies      files per chunking strategy
     * @param parserFallbacks files a structure-aware strategy failed on, chunked generically
     * @param skipped         files not indexed, per reason
     * @param languages       indexed files per language (only for a single repository)
     */
    record ActiveRevisionDto(String branch, String commitSha, Instant indexedAt, int files, int chunks,
                             int reusedFiles, Map<String, Integer> strategies, int parserFallbacks,
                             Map<String, Integer> skipped, Map<String, Integer> languages) {
    }
}
