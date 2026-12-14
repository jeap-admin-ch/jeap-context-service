package ch.admin.bit.jeap.context.web.api.sources;

import ch.admin.bit.jeap.context.domain.catalog.SourceReport;

import java.time.Instant;
import java.util.List;

/**
 * A source of repositories, as the API shows it.
 *
 * @param source             the key of the source, {@code github:<organisation>} or {@code bitbucket:<project key>}:
 *                           the {@code source} of its repositories in {@code /api/repositories}
 * @param kind               {@code github} or {@code bitbucket}
 * @param name               the organisation or the project key
 * @param listedAt           when the listing in use was made, by this or another instance; absent if the source was
 *                           never listed successfully - then it contributes no repository, and nothing is removed
 * @param lastAttemptAt      when this instance last tried to list the source
 * @param lastOutcome        {@code SUCCEEDED} or {@code FAILED}; absent if this instance has not tried yet
 * @param lastError          why the last attempt failed - also when the listing was empty while the last one had
 *                           repositories
 * @param found              repositories in the listing, those that cannot be cloned included
 * @param included           of those, the repositories known for indexing
 * @param excludedByPattern  left out by {@code include-repositories} or {@code exclude-repositories}
 * @param archived           left out as archived
 * @param forks              left out as forks
 * @param skipped            left out because their id is taken, their name gives none, or they cannot be cloned
 */
record SourceDto(String source, String kind, String name, Instant listedAt, Instant lastAttemptAt,
                 String lastOutcome, String lastError, int found, int included, int excludedByPattern, int archived,
                 int forks, List<SkippedRepositoryDto> skipped) {

    static SourceDto from(SourceReport report) {
        return new SourceDto(report.source(), report.kind(), report.name(), report.listedAt(), report.lastAttemptAt(),
                report.lastOutcome(), report.lastError(), report.found(), report.included(),
                report.excludedByPattern(), report.archived(), report.forks(), report.skipped().stream()
                .map(skipped -> new SkippedRepositoryDto(skipped.name(), skipped.id(), skipped.reason())).toList());
    }

    /**
     * @param name   the repository's name in the source
     * @param id     the id its name gives, if any; none for a repository that cannot be cloned
     * @param reason why it is left out, e.g. the id is taken by a configured repository
     */
    record SkippedRepositoryDto(String name, String id, String reason) {
    }
}
