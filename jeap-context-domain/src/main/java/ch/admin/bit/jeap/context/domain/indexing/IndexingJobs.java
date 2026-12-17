package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.KnownRepository;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue.Claim;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Submissions commit in PostgreSQL before the admin request returns. Each replica consumes the same queue. */
public class IndexingJobs implements ApplicationListener<ApplicationReadyEvent>, AutoCloseable {
    public enum Submission { ACCEPTED, ALREADY_QUEUED, ALREADY_RUNNING, UNKNOWN_REPOSITORY, BUSY }
    public enum Trigger { SCHEDULE, API }

    private static final Logger log = LoggerFactory.getLogger(IndexingJobs.class);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);
    private static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(20);
    private final RepositoryCatalog catalog;
    private final IndexingService service;
    private final IndexingQueue queue;
    private final IndexingMetrics metrics;
    private final TermStatistics statistics;
    private final IndexingProperties.Indexing settings;
    private final ScheduledExecutorService workers;
    private final ScheduledExecutorService heartbeat = Executors.newScheduledThreadPool(2);
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final Set<IndexingQueue.Tick> activeTicks = ConcurrentHashMap.newKeySet();
    private volatile Duration shutdownWait = SHUTDOWN_WAIT;
    private volatile boolean closing;

    public IndexingJobs(IndexingProperties properties, RepositoryCatalog catalog, IndexingService service,
                        IndexingQueue queue, IndexingMetrics metrics, TermStatistics statistics) {
        this.catalog = catalog;
        this.service = service;
        this.queue = queue;
        this.metrics = metrics;
        this.statistics = statistics;
        this.settings = properties.indexing();
        catalog.onRemoval(this::removed);
        this.workers = Executors.newScheduledThreadPool(settings.concurrency(),
                Thread.ofPlatform().name("context-index-", 0).factory());
    }

    void shutdownWait(Duration shutdownWait) {
        this.shutdownWait = shutdownWait;
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        long heartbeatMillis = Math.max(1, settings.leaseTimeout().toMillis() / 3);
        heartbeat.scheduleWithFixedDelay(() -> renew(active, queue::renew),
                heartbeatMillis, heartbeatMillis, TimeUnit.MILLISECONDS);
        heartbeat.scheduleWithFixedDelay(() -> renew(activeTicks, queue::renewTick),
                heartbeatMillis, heartbeatMillis, TimeUnit.MILLISECONDS);
        for (int i = 0; i < settings.concurrency(); i++) {
            workers.scheduleWithFixedDelay(this::drain, 0, POLL_INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    public Submission submit(String repository, boolean force) {
        if (closing) {
            return Submission.BUSY;
        }
        return catalog.repository(repository)
                .map(entry -> queue.submit(List.of(entry.repository()), force, null).get(repository))
                .orElse(Submission.UNKNOWN_REPOSITORY);
    }

    void schedule(Instant tick) {
        queue.schedule(tick);
    }

    public Map<String, Submission> submitAll(boolean force, Trigger trigger) {
        if (closing) {
            Map<String, Submission> results = new LinkedHashMap<>();
            catalog.repositoryIds().forEach(id -> results.put(id, Submission.BUSY));
            return results;
        }
        return queue.submit(discoverRepositories(), force, trigger.name().toLowerCase(Locale.ROOT));
    }

    private List<IndexingProperties.Repository> discoverRepositories() {
        catalog.discover();
        return catalog.repositories().stream().map(KnownRepository::repository).toList();
    }

    private void processTick(IndexingQueue.Tick tick) {
        activeTicks.add(tick);
        try {
            queue.finishTick(tick, discoverRepositories());
        } catch (RuntimeException e) {
            try {
                if (closing) {
                    queue.releaseTick(tick);
                } else {
                    queue.retryTick(tick);
                }
            } catch (RuntimeException releaseFailure) {
                e.addSuppressed(releaseFailure);
            }
            throw e;
        } finally {
            activeTicks.remove(tick);
        }
    }

    private void processPendingTick() {
        try {
            queue.claimTick(UUID.randomUUID()).ifPresent(this::processTick);
        } catch (RuntimeException e) {
            log.error("Could not process the scheduled indexing tick", e);
        }
    }

    private void drain() {
        long nextTickCheck = System.nanoTime();
        try {
            while (!closing) {
                // Keep checking the schedule between jobs even when the repository queue never empties.
                if (System.nanoTime() - nextTickCheck >= 0) {
                    processPendingTick();
                    if (closing) {
                        return;
                    }
                    nextTickCheck = System.nanoTime() + POLL_INTERVAL.toNanos();
                }
                var claim = queue.claim(service.newRunOwner(), settings.leaseTimeout(), catalog.repositoryIds());
                if (claim.isEmpty()) {
                    return;
                }
                execute(claim.get());
            }
        } catch (RuntimeException e) {
            log.error("Could not process the indexing queue", e);
        }
    }

    private void execute(Claim job) {
        active.add(job.owner());
        try {
            var entry = catalog.repository(job.repository());
            if (entry.isEmpty()) {
                // The local catalog changed between claiming this job and reading its configuration.
                queue.defer(job);
                return;
            }
            service.indexClaimed(entry.get().repository(), job.force(), job.owner(), job.batch() == null);
            if (closing) {
                queue.retry(job);
            } else {
                queue.finish(job).ifPresent(this::completed);
            }
        } catch (RuntimeException e) {
            queue.retry(job);
            throw e;
        } finally {
            active.remove(job.owner());
        }
    }

    private void completed(IndexingQueue.CompletedBatch batch) {
        metrics.allRunsCompleted(batch.trigger(), batch.duration());
        if (batch.published()) {
            statistics.refreshSoon();
        }
    }

    /** A removal changes the term frequencies, and it ends a batch whose last request was a deferred one. */
    private void removed(IndexRepository.Removal removal) {
        removal.endedBatches().forEach(batch -> metrics.allRunsCompleted(batch.trigger(), batch.duration()));
        statistics.refreshSoon();
    }

    private <T> void renew(Set<T> leases, java.util.function.Consumer<T> renewal) {
        for (T lease : leases) {
            try {
                renewal.accept(lease);
            } catch (RuntimeException e) {
                log.error("Could not renew indexing lease {}", lease, e);
            }
        }
    }

    @Override
    public void close() throws InterruptedException {
        closing = true;
        service.stop();
        workers.shutdown();
        try {
            if (!workers.awaitTermination(shutdownWait.toMillis(), TimeUnit.MILLISECONDS)) {
                workers.shutdownNow();
                // a run still waiting, e.g. for a clone, must not lock its repository until the lease timeout
                service.releaseLeases();
                releaseTicks();
            }
        } finally {
            heartbeat.shutdownNow();
        }
    }

    /** A discovery still waiting, e.g. for a listing, must not hold back the scheduled run until the lease timeout. */
    private void releaseTicks() {
        for (IndexingQueue.Tick tick : activeTicks) {
            try {
                queue.releaseTick(tick);
            } catch (RuntimeException e) {
                log.warn("Could not release the scheduled run of {}; another replica takes it over after the lease "
                        + "timeout", tick.instant(), e);
            }
        }
    }
}
