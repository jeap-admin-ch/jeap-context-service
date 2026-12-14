package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.KnownRepository;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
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
    private final RepositoryCatalog catalog;
    private final IndexingService service;
    private final IndexingQueue queue;
    private final IndexingMetrics metrics;
    private final TermStatistics statistics;
    private final IndexingProperties.Indexing settings;
    private final ScheduledExecutorService workers;
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor();
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private volatile boolean closing;

    public IndexingJobs(IndexingProperties properties, RepositoryCatalog catalog, IndexingService service,
                        IndexingQueue queue, IndexingMetrics metrics, TermStatistics statistics) {
        this.catalog = catalog;
        this.service = service;
        this.queue = queue;
        this.metrics = metrics;
        this.statistics = statistics;
        this.settings = properties.indexing();
        this.workers = Executors.newScheduledThreadPool(settings.concurrency(),
                Thread.ofPlatform().name("context-index-", 0).factory());
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        long heartbeatMillis = Math.max(1, settings.leaseTimeout().toMillis() / 3);
        heartbeat.scheduleWithFixedDelay(this::renew, heartbeatMillis, heartbeatMillis, TimeUnit.MILLISECONDS);
        for (int i = 0; i < settings.concurrency(); i++) {
            workers.scheduleWithFixedDelay(this::drain, 0, 1, TimeUnit.SECONDS);
        }
    }

    public Submission submit(String repository, boolean force) {
        if (closing) {
            return Submission.BUSY;
        }
        return catalog.repository(repository)
                .map(entry -> queue.submit(List.of(entry.repository()), force, null, null).get(repository))
                .orElse(Submission.UNKNOWN_REPOSITORY);
    }

    public Map<String, Submission> submitAll(boolean force, Trigger trigger) {
        return submitAll(force, trigger, null);
    }

    Map<String, Submission> submitAll(boolean force, Trigger trigger, Instant tick) {
        if (closing) {
            Map<String, Submission> results = new LinkedHashMap<>();
            catalog.repositoryIds().forEach(id -> results.put(id, Submission.BUSY));
            return results;
        }
        catalog.discover();
        return queue.submit(catalog.repositories().stream().map(KnownRepository::repository).toList(),
                force, trigger.name().toLowerCase(Locale.ROOT), tick);
    }

    private void drain() {
        try {
            while (!closing) {
                var claim = queue.claim(UUID.randomUUID().toString(), settings.leaseTimeout());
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
                catalog.refreshStoredListings();
                entry = catalog.repository(job.repository());
            }
            entry.ifPresent(repo -> service.indexClaimed(repo.repository(), job.force(), job.owner(), job.batch() == null));
            if (closing) {
                queue.retry(job);
            } else {
                queue.finish(job).ifPresent(batch -> {
                    metrics.allRunsCompleted(batch.trigger(), batch.duration());
                    if (batch.published()) {
                        statistics.refreshSoon();
                    }
                });
            }
        } catch (RuntimeException e) {
            queue.retry(job);
            throw e;
        } finally {
            active.remove(job.owner());
        }
    }

    private void renew() {
        try {
            active.forEach(queue::renew);
        } catch (RuntimeException e) {
            log.error("Could not renew the indexing leases", e);
        }
    }

    @Override
    public void close() throws InterruptedException {
        closing = true;
        service.stop();
        workers.shutdown();
        try {
            if (!workers.awaitTermination(Duration.ofSeconds(20).toMillis(), TimeUnit.MILLISECONDS)) {
                workers.shutdownNow();
            }
        } finally {
            heartbeat.shutdownNow();
        }
    }
}
