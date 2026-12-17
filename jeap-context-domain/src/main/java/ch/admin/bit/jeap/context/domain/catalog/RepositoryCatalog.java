package ch.admin.bit.jeap.context.domain.catalog;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The repositories the service knows: those configured one by one ({@code jeap.context.repositories}) and those
 * discovered from the configured sources ({@code jeap.context.sources}). Every list of repositories and every check of
 * a repository id from a caller goes through the catalog: a repository it does not know is neither indexed, nor
 * listed, nor searched, even while its index is still in the database.
 * <p>
 * <b>Discovery</b> ({@link #discover()}) lists every source, keeps the listing in the database ({@link CatalogStore})
 * and merges the listings with the configured repositories ({@link CatalogBuilder}). It runs in the background at
 * startup - the service starts even if a source cannot be reached -, before every run over all repositories, and on
 * demand. Until the first discovery of an instance, it knows the configured repositories and the listings last stored
 * by any instance. A source that cannot be listed completely keeps its last listing: a failed discovery never shrinks
 * the catalog. An <b>empty</b> listing of a source whose last listing had repositories counts as failed too: a revoked
 * token or a removed app installation lists nothing without an error, and would otherwise remove every repository of
 * the source. A source that has really been emptied is removed from the configuration; its repositories are then
 * removed after the grace period.
 * <p>
 * <b>Removal.</b> After every discovery in which every source was listed successfully, an indexed repository the
 * catalog no longer knows - deleted, archived, renamed, excluded, its source or its configuration removed - is
 * recorded as missing, and removed from the index once it has been missing for
 * {@code jeap.context.indexing.removal-grace}. If a source fails, only confirmed repositories have their absence
 * marks cleared. While a repository waits for the end of its grace period,
 * a discovery is scheduled for then, so that it is removed without waiting for the next run over all repositories.
 * The grace period also covers replicas with different configurations, as during a rolling deployment: a replica that
 * does not know a repository yet marks it as missing, and the next discovery of a replica that knows it forgets the
 * mark again. The stored listing of a source that is no longer configured is deleted after the grace period too.
 */
public class RepositoryCatalog implements SmartInitializingSingleton, ApplicationListener<ApplicationReadyEvent>,
        DisposableBean {

    /** The source of the repositories configured one by one. */
    public static final String CONFIGURED = "configured";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String FAILED = "FAILED";

    private static final Logger log = LoggerFactory.getLogger(RepositoryCatalog.class);

    private static final Duration REMOVAL_RETRY_DELAY = Duration.ofMinutes(1);
    private static final Duration MAX_REMOVAL_RETRY_DELAY = Duration.ofHours(1);

    private final IndexingProperties properties;
    private final RepositoryDiscovery discovery;
    private final CatalogStore store;
    private final IndexRepository index;
    private final IndexingMetrics metrics;
    private final Map<String, CatalogStore.Listing> listings = new ConcurrentHashMap<>();
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    private final ScheduledExecutorService executor;
    private volatile Snapshot snapshot;
    private ScheduledFuture<?> pendingRemoval;
    private int consecutiveCleanupFailures;
    private volatile Consumer<IndexRepository.Removal> removalListener = removal -> {
    };

    @Autowired
    public RepositoryCatalog(IndexingProperties properties, RepositoryDiscovery discovery, CatalogStore store,
                             IndexRepository index, IndexingMetrics metrics) {
        this(properties, discovery, store, index, metrics, Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("repository-discovery").daemon().factory()));
    }

    RepositoryCatalog(IndexingProperties properties, RepositoryDiscovery discovery, CatalogStore store,
                      IndexRepository index, IndexingMetrics metrics, ScheduledExecutorService executor) {
        this.executor = executor;
        this.properties = properties;
        this.discovery = discovery;
        this.store = store;
        this.index = index;
        this.metrics = metrics;
        this.snapshot = build();
    }

    /** Called after a repository's index was removed, with the batches that ended with it. */
    public void onRemoval(Consumer<IndexRepository.Removal> listener) {
        this.removalListener = listener;
    }

    private boolean removed(String repositoryId, Instant missingSince) {
        IndexRepository.Removal removal = index.remove(repositoryId, missingSince, properties.indexing().leaseTimeout());
        if (removal.removed()) {
            metrics.repositoryRemoved();
            try {
                removalListener.accept(removal);
            } catch (RuntimeException e) {
                log.warn("Could not complete the batches that ended with the removal of {}", repositoryId, e);
            }
        }
        return removal.removed();
    }

    /** The known repositories: the configured ones in their order, then those of each source by name. */
    public List<KnownRepository> repositories() {
        return snapshot.repositories();
    }

    public List<String> repositoryIds() {
        return snapshot.repositoryIds();
    }

    public Optional<KnownRepository> repository(String id) {
        return Optional.ofNullable(id == null ? null : snapshot.byId().get(id));
    }

    public boolean isKnown(String id) {
        return repository(id).isPresent();
    }

    /** Every configured source, in the order of the configuration. */
    public List<SourceReport> sources() {
        Snapshot current = snapshot;
        List<SourceReport> reports = new ArrayList<>();
        for (IndexingProperties.Source source : properties.sources()) {
            CatalogStore.Listing listing = current.listings().get(source.key());
            CatalogBuilder.Counts counts = current.counts().get(source.key());
            Attempt attempt = attempts.get(source.key());
            List<SourceReport.Skipped> skipped = new ArrayList<>();
            List<RepositoryDiscovery.Unavailable> notCloneable = listing == null ? List.of() : listing.unavailable();
            notCloneable.forEach(repository -> skipped.add(new SourceReport.Skipped(repository.name(), null,
                    repository.reason())));
            if (counts != null) {
                skipped.addAll(counts.skipped());
            }
            reports.add(new SourceReport(source.key(), source.kind().id(), source.name(),
                    listing == null ? null : listing.listedAt(),
                    attempt == null ? null : attempt.at(), attempt == null ? null : attempt.outcome(),
                    attempt == null ? null : attempt.error(),
                    (counts == null ? 0 : counts.found()) + notCloneable.size(), counts == null ? 0 : counts.included(),
                    counts == null ? 0 : counts.excludedByPattern(), counts == null ? 0 : counts.archived(),
                    counts == null ? 0 : counts.forks(), skipped));
        }
        return reports;
    }

    /** Takes over the listings stored by the last discovery of any instance, before the first request. */
    @Override
    public void afterSingletonsInstantiated() {
        if (properties.sources().isEmpty()) {
            return;
        }
        try {
            refreshStoredListings();
            log.info("Known repositories at startup: {} ({} of them discovered, from the stored listings of {} of {} "
                            + "sources)", snapshot.repositories().size(),
                    snapshot.repositories().size() - properties.repositories().size(), listings.size(),
                    properties.sources().size());
        } catch (RuntimeException e) {
            log.warn("The stored listings of the sources could not be read: until the first discovery, only the "
                    + "configured repositories are known", e);
        }
    }

    /**
     * Discovers in the background once the application has started: a source that cannot be reached delays nothing.
     * If a source cannot be listed, the discovery is retried like one for a due removal, since the startup marks what
     * the configuration no longer has.
     */
    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        executor.execute(this::discoverForRemoval);
        executor.scheduleWithFixedDelay(this::refreshAndCheckRemovals, 1, 1, TimeUnit.MINUTES);
    }

    private synchronized void refreshAndCheckRemovals() {
        try {
            if (!properties.sources().isEmpty()) {
                refreshStoredListings();
            }
            // A stale replica can enqueue a job after the last discovery. Recheck against the refreshed catalog
            // and let a full discovery confirm the absence before starting the grace period.
            if (consecutiveCleanupFailures == 0
                    && store.needsReconciliation(properties.indexing().removalGrace(), repositoryIds())) {
                scheduleDiscovery(Duration.ZERO);
            }
        } catch (RuntimeException e) {
            log.warn("Could not refresh the catalog or check for due removals", e);
        }
    }

    /**
     * Lists every source, merges the listings with the configured repositories, and removes from the index what has
     * been missing for longer than the grace period. One discovery at a time; a second caller waits for the first.
     *
     * @return every source with what became of its listing
     */
    public synchronized List<SourceReport> discover() {
        discoverAndRemoveMissing();
        return sources();
    }

    /** Whether cleanup could check all sources and arrange any remaining removals. */
    private boolean discoverAndRemoveMissing() {
        List<String> failed = new ArrayList<>();
        for (IndexingProperties.Source source : properties.sources()) {
            if (!discover(source)) {
                failed.add(source.key());
            }
        }
        rebuild();
        for (IndexingProperties.Source source : properties.sources()) {
            CatalogBuilder.Counts counts = snapshot.counts().get(source.key());
            if (counts != null) {
                // an id collision is the operator's to resolve, with an id-prefix on one of the sources
                counts.skipped().forEach(skipped -> log.warn("Repository {} of {} is left out: {} (id {})",
                        skipped.name(), source.key(), skipped.reason(), skipped.id()));
            }
        }
        return removeMissing(failed);
    }

    /** @return whether the source was listed */
    private boolean discover(IndexingProperties.Source source) {
        String key = source.key();
        long started = System.nanoTime();
        try {
            RepositoryDiscovery.Found listed = discovery.list(source);
            List<RepositoryDiscovery.DiscoveredRepository> found = listed.repositories();
            if (found.isEmpty()) {
                int last = lastListed(key);
                if (last > 0) {
                    // a revoked token or a removed installation: the source is removed from the configuration if
                    // it has really been emptied
                    throw new RepositoryDiscovery.DiscoveryException(
                            "The listing is empty, while the last one had %d repositories".formatted(last));
                }
            }
            listings.put(key, store.saveListing(key, listed));
            attempts.put(key, new Attempt(Instant.now(), SUCCEEDED, null));
            log.info("Discovered {} repositories of {}", found.size(), key);
            listed.unavailable().forEach(repository -> log.info("Repository {} of {} is left out: {}",
                    repository.name(), key, repository.reason()));
            metrics.discoveryCompleted(key, SUCCEEDED, Duration.ofNanos(System.nanoTime() - started));
            return true;
        } catch (RuntimeException e) {
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            attempts.put(key, new Attempt(Instant.now(), FAILED, error));
            metrics.discoveryCompleted(key, FAILED, Duration.ofNanos(System.nanoTime() - started));
            log.warn("Discovering the repositories of {} failed, its last listing stays in use: {}", key, error);
            takeOverStoredListing(key);
            return false;
        }
    }

    /**
     * How many repositories the last listing of a source had - the stored one, which another instance may have made
     * since this one listed the source, or the one this instance holds.
     */
    private int lastListed(String key) {
        CatalogStore.Listing stored = store.listings(List.of(key)).get(key);
        CatalogStore.Listing held = listings.get(key);
        return Math.max(stored == null ? 0 : stored.repositories().size(),
                held == null ? 0 : held.repositories().size());
    }

    /** Another instance may have listed the source since this one last did. */
    private void takeOverStoredListing(String key) {
        try {
            CatalogStore.Listing stored = store.listings(List.of(key)).get(key);
            CatalogStore.Listing current = listings.get(key);
            if (stored != null && (current == null || stored.listedAt().isAfter(current.listedAt()))) {
                listings.put(key, stored);
            }
        } catch (RuntimeException e) {
            log.debug("The stored listing of {} could not be read", key, e);
        }
    }

    /**
     * Records the indexed repositories the catalog does not know as missing, and removes those missing for longer
     * than the grace period - one by one, each in transactions of its own. A partial discovery neither marks nor removes
     * repositories because a failed source may still contain them.
     */
    private boolean removeMissing(List<String> failed) {
        Snapshot current = snapshot;
        try {
            Duration grace = properties.indexing().removalGrace();
            Instant nextRemoval = store.reconcileSources(sourceKeys(), grace, failed.isEmpty()).orElse(null);
            if (!failed.isEmpty()) {
                // A cached listing of a failed source is not evidence that its repositories have returned.
                store.clearMissing(current.repositories().stream()
                        .filter(repository -> !failed.contains(repository.source()))
                        .map(KnownRepository::id).toList());
                log.info("Repositories that are no longer known are not looked for: the discovery of {} failed", failed);
                return false;
            }
            Set<String> missing = new TreeSet<>(index.indexedRepositoryIds());
            missing.removeAll(current.byId().keySet());
            CatalogStore.Missing marks = store.markMissing(missing);
            boolean blocked = false;
            for (String repositoryId : missing) {
                Instant since = marks.since().get(repositoryId);
                Instant due;
                if (since == null || since.plus(grace).isAfter(marks.now())) {
                    log.info("Repository {} is neither configured nor discovered since {}; its index is removed once "
                            + "it has been missing for {}", repositoryId, since, grace);
                    due = since == null ? marks.now().plus(grace) : since.plus(grace);
                } else if (removed(repositoryId, since)) {
                    log.info("Removed repository {} from the index: neither configured nor discovered since {}",
                            repositoryId, since);
                    continue;
                } else {
                    log.info("Repository {} could not be removed; discovery will be retried", repositoryId);
                    blocked = true;
                    due = marks.now().plus(removalRetryDelay(consecutiveCleanupFailures));
                }
                nextRemoval = nextRemoval == null || due.isBefore(nextRemoval) ? due : nextRemoval;
            }
            consecutiveCleanupFailures = blocked ? consecutiveCleanupFailures + 1 : 0;
            if (nextRemoval != null) {
                scheduleDiscovery(Duration.between(marks.now(), nextRemoval));
            }
            return true;
        } catch (RuntimeException e) {
            log.warn("Removing repositories that are no longer known failed", e);
            return false;
        }
    }

    /** At most one pending discovery; the clocks of the database and of the instance may differ by a little. */
    private void scheduleDiscovery(Duration delay) {
        long millis = Math.max(0, delay.toMillis()) + TimeUnit.SECONDS.toMillis(5);
        if (pendingRemoval != null && !pendingRemoval.isDone()) {
            if (pendingRemoval.getDelay(TimeUnit.MILLISECONDS) <= millis) {
                return;
            }
            pendingRemoval.cancel(false);
        }
        try {
            pendingRemoval = executor.schedule(
                    this::discoverForRemoval,
                    millis, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            log.debug("The instance is shutting down; the removal is left to the next discovery", e);
        }
    }

    private synchronized void discoverForRemoval() {
        pendingRemoval = null;
        try {
            if (discoverAndRemoveMissing()) {
                return;
            }
        } catch (RuntimeException e) {
            log.warn("The discovery for the removal of missing repositories failed", e);
        }
        scheduleDiscovery(removalRetryDelay(consecutiveCleanupFailures++));
    }

    /** Doubles with each failed attempt: a source that stays unavailable is not listed every minute. */
    static Duration removalRetryDelay(int failedAttempts) {
        Duration delay = REMOVAL_RETRY_DELAY.multipliedBy(1L << Math.min(failedAttempts, 6));
        return delay.compareTo(MAX_REMOVAL_RETRY_DELAY) > 0 ? MAX_REMOVAL_RETRY_DELAY : delay;
    }

    /** Refresh a replica from a discovery persisted by another worker. */
    public synchronized void refreshStoredListings() {
        var stored = store.listings(sourceKeys());
        if (!listings.equals(stored)) {
            listings.clear();
            listings.putAll(stored);
            rebuild();
        }
    }

    private void rebuild() {
        snapshot = build();
        for (IndexingProperties.Source source : properties.sources()) {
            CatalogBuilder.Counts counts = snapshot.counts().get(source.key());
            metrics.discoveredRepositories(source.key(), counts == null ? 0 : counts.included());
        }
    }

    private Snapshot build() {
        CatalogBuilder.Built built = CatalogBuilder.build(properties.repositories(), properties.sources(), listings);
        Map<String, KnownRepository> byId = new LinkedHashMap<>();
        built.repositories().forEach(repository -> byId.put(repository.id(), repository));
        return new Snapshot(built.repositories(), List.copyOf(byId.keySet()), Map.copyOf(byId), built.counts(), Map.copyOf(listings));
    }

    private Collection<String> sourceKeys() {
        return properties.sources().stream().map(IndexingProperties.Source::key).toList();
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }

    private record Snapshot(List<KnownRepository> repositories, List<String> repositoryIds, Map<String, KnownRepository> byId,
                            Map<String, CatalogBuilder.Counts> counts, Map<String, CatalogStore.Listing> listings) {
    }

    private record Attempt(Instant at, String outcome, String error) {
    }
}
