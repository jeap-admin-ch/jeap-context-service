package ch.admin.bit.jeap.context.domain.port;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the repository catalog keeps in the database: the last successful listing of every source - so that a restart
 * while the source cannot be reached does not forget its repositories, and all instances start from the same list -
 * and since when each indexed repository has been neither configured nor discovered.
 */
public interface CatalogStore {

    /**
     * Forget the persisted listings of sources removed from the configuration, once they have been absent for the grace period.
     * A partial discovery only clears absence marks for configured sources.
     * Returns the next outstanding removal deadline on the database clock.
     */
    Optional<Instant> reconcileSources(Collection<String> configured, Duration grace, boolean discoveryComplete);

    /** A removal is due, or a job for an unknown repository arrived without an absence mark. */
    boolean needsReconciliation(Duration grace, Collection<String> knownRepositoryIds);

    /** Forget absence marks only for repositories confirmed present during a partial discovery. */
    void clearMissing(Collection<String> repositoryIds);

    /** The last successful listing of each of the given sources, by source; a source never listed is absent. */
    Map<String, Listing> listings(Collection<String> sources);

    /**
     * Replaces the listing of a source, in one transaction.
     *
     * @return the stored listing with the timestamp assigned by the database
     */
    Listing saveListing(String source, RepositoryDiscovery.Found found);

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
     * @param repositories what the listing found, unfiltered and ordered by name
     * @param unavailable repositories that could not be cloned, with the reason
     */
    record Listing(Instant listedAt, List<RepositoryDiscovery.DiscoveredRepository> repositories,
                   List<RepositoryDiscovery.Unavailable> unavailable) {

        public Listing(Instant listedAt, List<RepositoryDiscovery.DiscoveredRepository> repositories) {
            this(listedAt, repositories, List.of());
        }

        public Listing {
            repositories = repositories.stream()
                    .sorted(Comparator.comparing(RepositoryDiscovery.DiscoveredRepository::name)).toList();
            unavailable = unavailable.stream().sorted(Comparator.comparing(RepositoryDiscovery.Unavailable::name)).toList();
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
