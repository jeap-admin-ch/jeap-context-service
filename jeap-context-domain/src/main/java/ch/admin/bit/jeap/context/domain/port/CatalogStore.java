package ch.admin.bit.jeap.context.domain.port;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * What the repository catalog keeps in the database: the last successful listing of every source - so that a restart
 * while the source cannot be reached does not forget its repositories, and all instances start from the same list -
 * and since when each indexed repository has been neither configured nor discovered.
 */
public interface CatalogStore {

    /** Forget the persisted listings of sources removed from the configuration. */
    void removeUnconfiguredSources(Collection<String> configured);

    /** The last successful listing of each of the given sources, by source; a source never listed is absent. */
    Map<String, Listing> listings(Collection<String> sources);

    /**
     * Replaces the listing of a source, in one transaction.
     *
     * @return when it was listed, by the clock of the database
     */
    Instant saveListing(String source, List<RepositoryDiscovery.DiscoveredRepository> repositories);

    /**
     * Records the repositories that are missing now: those not recorded yet are missing from now on, those recorded
     * keep the time they were first missed, and every other repository is forgotten - it is known again, or gone.
     *
     * @param repositoryIds the indexed repositories that are neither configured nor discovered
     * @return since when each of them is missing, and the current time, both by the clock of the database
     */
    Missing markMissing(Collection<String> repositoryIds);

    /**
     * @param listedAt     when the source was listed
     * @param repositories what the listing found, unfiltered
     */
    record Listing(Instant listedAt, List<RepositoryDiscovery.DiscoveredRepository> repositories) {

        public Listing {
            repositories = List.copyOf(repositories);
        }
    }

    /**
     * @param now   the current time of the database
     * @param since since when each missing repository is missing, by id
     */
    record Missing(Instant now, Map<String, Instant> since) {

        public Missing {
            since = Map.copyOf(since);
        }
    }
}
