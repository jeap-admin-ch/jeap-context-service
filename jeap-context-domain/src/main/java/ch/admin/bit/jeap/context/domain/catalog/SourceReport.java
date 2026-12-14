package ch.admin.bit.jeap.context.domain.catalog;

import java.time.Instant;
import java.util.List;

/**
 * What the catalog knows about a source: its listing in use, the last discovery of this instance, and what became of
 * the repositories it lists.
 *
 * @param source             the key of the source ({@code github:<organisation>}, {@code bitbucket:<project key>})
 * @param kind               {@code github} or {@code bitbucket}
 * @param name               the organisation or the project key
 * @param listedAt           when the listing in use was made - by this or another instance; none if the source was
 *                           never listed successfully, and then it contributes no repository and nothing is removed
 * @param lastAttemptAt      when this instance last tried to list it; none if it has not tried yet
 * @param lastOutcome        {@code SUCCEEDED} or {@code FAILED}; none if this instance has not tried yet
 * @param lastError          why the last attempt failed, if it did - an empty listing of a source whose last listing
 *                           had repositories counts as failed
 * @param found              repositories in the listing, those that cannot be cloned included
 * @param included           of those, the repositories the catalog holds
 * @param excludedByPattern  left out by {@code include-repositories} or {@code exclude-repositories}
 * @param archived           left out as archived
 * @param forks              left out as forks
 * @param skipped            left out because their id is taken, because their name gives none, or because they
 *                           cannot be cloned
 */
public record SourceReport(String source, String kind, String name, Instant listedAt, Instant lastAttemptAt,
                           String lastOutcome, String lastError, int found, int included, int excludedByPattern,
                           int archived, int forks, List<Skipped> skipped) {

    public SourceReport {
        skipped = List.copyOf(skipped);
    }

    /**
     * A repository of the listing that has no id of its own.
     *
     * @param name   its name in the source
     * @param id     the id its name gives, if any
     * @param reason why it is left out
     */
    public record Skipped(String name, String id, String reason) {
    }
}
