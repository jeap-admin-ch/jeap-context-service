package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.KnownRepository;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue.Claim;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.boot.context.event.ApplicationReadyEvent;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class IndexingJobsTest {
    @Test
    void submitsKnownRepositoriesToTheSharedQueue() throws Exception {
        IndexingProperties properties = mock(IndexingProperties.class, Answers.RETURNS_DEEP_STUBS);
        when(properties.indexing().concurrency()).thenReturn(1);
        var repository = new IndexingProperties.Repository("orders", "https://example.org/orders", null,
                null, null, null, "applications");
        var catalog = mock(RepositoryCatalog.class);
        when(catalog.repository("orders")).thenReturn(Optional.of(new KnownRepository(repository, "configured")));
        var queue = mock(IndexingQueue.class);
        when(queue.submit(List.of(repository), true, null))
                .thenReturn(Map.of("orders", IndexingJobs.Submission.ALREADY_QUEUED));
        try (var jobs = new IndexingJobs(properties, catalog, mock(IndexingService.class), queue,
                mock(IndexingMetrics.class), mock(TermStatistics.class))) {
            assertThat(jobs.submit("unknown", true)).isEqualTo(IndexingJobs.Submission.UNKNOWN_REPOSITORY);
            assertThat(jobs.submit("orders", true)).isEqualTo(IndexingJobs.Submission.ALREADY_QUEUED);
            verify(queue).submit(List.of(repository), true, null);
            verifyNoMoreInteractions(queue);
        }
    }

    @Test
    void workerDiscoversAndSubmitsForThePersistedTick() throws Exception {
        var catalog = mock(RepositoryCatalog.class);
        var queue = mock(IndexingQueue.class);
        var tick = new IndexingQueue.Tick(Instant.now(), java.util.UUID.randomUUID());
        when(queue.claimTick(any())).thenReturn(Optional.of(tick), Optional.empty());
        try (var jobs = new IndexingJobs(properties(), catalog, mock(IndexingService.class), queue,
                mock(IndexingMetrics.class), mock(TermStatistics.class))) {
            jobs.onApplicationEvent(mock(ApplicationReadyEvent.class));
            verify(queue, timeout(5000)).finishTick(tick, List.of());
            verify(catalog).discover();
        }
    }

    @Test
    void aFailingTickReleasesItsClaimAndAllowsAnAcceptedRepositoryJobToRun() throws Exception {
        var repository = new IndexingProperties.Repository("orders", "https://example.org/orders", null,
                null, null, null, "applications");
        var catalog = mock(RepositoryCatalog.class);
        when(catalog.repositoryIds()).thenReturn(List.of("orders"));
        when(catalog.repository("orders")).thenReturn(Optional.of(new KnownRepository(repository, "configured")));
        var queue = mock(IndexingQueue.class);
        var tick = new IndexingQueue.Tick(Instant.now(), java.util.UUID.randomUUID());
        when(queue.claimTick(any())).thenReturn(Optional.of(tick));
        doThrow(new IllegalStateException("cannot submit batch")).when(queue).finishTick(eq(tick), any());
        var accepted = new Claim("orders", false, "worker", null);
        when(queue.claim(any(), any(), eq(List.of("orders")))).thenReturn(Optional.of(accepted), Optional.empty());
        var service = mock(IndexingService.class);
        try (var jobs = new IndexingJobs(properties(), catalog, service, queue,
                mock(IndexingMetrics.class), mock(TermStatistics.class))) {
            jobs.onApplicationEvent(mock(ApplicationReadyEvent.class));
            verify(queue, timeout(5000)).finish(accepted);
            verify(queue, atLeastOnce()).releaseTick(tick);
            verify(service).indexClaimed(repository, false, "worker", true);
        }
    }

    @Test
    void jobLeaseIsRenewedWhileATickHeartbeatIsBlocked() throws Exception {
        var settings = properties();
        when(settings.indexing().concurrency()).thenReturn(2);
        when(settings.indexing().leaseTimeout()).thenReturn(Duration.ofMillis(90));
        var catalog = mock(RepositoryCatalog.class);
        var repository = new IndexingProperties.Repository("orders", "https://example.org/orders", null,
                null, null, null, "applications");
        when(catalog.repository("orders")).thenReturn(Optional.of(new KnownRepository(repository, "configured")));
        var queue = mock(IndexingQueue.class);
        var tick = new IndexingQueue.Tick(Instant.now(), java.util.UUID.randomUUID());
        when(queue.claimTick(any())).thenReturn(Optional.of(tick), Optional.empty());
        var job = new Claim("orders", false, "worker", null);
        when(queue.claim(any(), any(), any())).thenReturn(Optional.of(job), Optional.empty());

        var release = new CountDownLatch(1);
        var blocked = new CountDownLatch(1);
        var renewedWhileBlocked = new CountDownLatch(1);
        var service = mock(IndexingService.class);
        org.mockito.stubbing.Answer<Void> waitForRelease = call -> {
            release.await();
            return null;
        };
        doAnswer(waitForRelease).when(queue).finishTick(eq(tick), any());
        doAnswer(waitForRelease).when(service).indexClaimed(any(), anyBoolean(), any(), anyBoolean());
        doAnswer(call -> {
            blocked.countDown();
            release.await();
            return null;
        }).when(queue).renewTick(tick);
        doAnswer(call -> {
            if (blocked.getCount() == 0) {
                renewedWhileBlocked.countDown();
            }
            return null;
        }).when(queue).renew("worker");

        try (var jobs = new IndexingJobs(settings, catalog, service, queue,
                mock(IndexingMetrics.class), mock(TermStatistics.class))) {
            jobs.onApplicationEvent(mock(ApplicationReadyEvent.class));
            try {
                assertThat(renewedWhileBlocked.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void tickArrivingDuringIndexingIsProcessedWhileJobsRemainQueued() throws Exception {
        var catalog = mock(RepositoryCatalog.class);
        var repository = new IndexingProperties.Repository("orders", "https://example.org/orders", null,
                null, null, null, "applications");
        when(catalog.repository("orders")).thenReturn(Optional.of(new KnownRepository(repository, "configured")));
        when(catalog.repositoryIds()).thenReturn(List.of("orders"));
        var queue = mock(IndexingQueue.class);
        var tick = new IndexingQueue.Tick(Instant.now(), java.util.UUID.randomUUID());
        when(queue.claimTick(any())).thenReturn(Optional.empty(), Optional.of(tick), Optional.empty());
        var job = new Claim("orders", false, "worker", null);
        when(queue.claim(any(), any(), eq(List.of("orders")))).thenReturn(Optional.of(job));
        var service = mock(IndexingService.class);
        doAnswer(call -> {
            Thread.sleep(25);
            return null;
        }).when(service).indexClaimed(any(), anyBoolean(), any(), anyBoolean());

        try (var jobs = new IndexingJobs(properties(), catalog, service, queue,
                mock(IndexingMetrics.class), mock(TermStatistics.class))) {
            jobs.onApplicationEvent(mock(ApplicationReadyEvent.class));
            verify(queue, timeout(5000)).finishTick(tick, List.of());
            verify(queue, atLeastOnce()).finish(job);
        }
    }

    @Test
    void aRemoval_completesTheBatchesItEnded_andRefreshesTheTerms() throws Exception {
        var catalog = mock(RepositoryCatalog.class);
        var metrics = mock(IndexingMetrics.class);
        var statistics = mock(TermStatistics.class);
        try (var jobs = new IndexingJobs(properties(), catalog, mock(IndexingService.class), mock(IndexingQueue.class),
                metrics, statistics)) {
            var listener = org.mockito.ArgumentCaptor.<java.util.function.Consumer<IndexRepository.Removal>>captor();
            verify(catalog).onRemoval(listener.capture());

            listener.getValue().accept(new IndexRepository.Removal(true, List.of(
                    new IndexingQueue.CompletedBatch("scheduled", Duration.ofMinutes(3), false))));

            verify(metrics).allRunsCompleted("scheduled", Duration.ofMinutes(3));
            verify(statistics).refreshSoon();
        }
    }

    @Test
    void aClaimedRepositoryThisReplicaDoesNotKnow_isDeferredNotFinished() throws Exception {
        var catalog = mock(RepositoryCatalog.class);
        when(catalog.repository("elsewhere")).thenReturn(Optional.empty());
        var queue = mock(IndexingQueue.class);
        var claim = new Claim("elsewhere", false, "replica/1", null);
        when(queue.claim(any(), any(), any())).thenReturn(Optional.of(claim), Optional.empty());
        var service = mock(IndexingService.class);
        try (var jobs = new IndexingJobs(properties(), catalog, service, queue,
                mock(IndexingMetrics.class), mock(TermStatistics.class))) {
            jobs.onApplicationEvent(mock(ApplicationReadyEvent.class));
            verify(queue, timeout(5000)).defer(claim);
        }
        verify(queue, never()).finish(any());
        verify(service, never()).indexClaimed(any(), anyBoolean(), any(), anyBoolean());
    }

    @Test
    void close_releasesTheLeasesOfRunsThatDoNotStop() throws Exception {
        var repository = new IndexingProperties.Repository("orders", "https://example.org/orders", null,
                null, null, null, "applications");
        var catalog = mock(RepositoryCatalog.class);
        when(catalog.repository("orders")).thenReturn(Optional.of(new KnownRepository(repository, "configured")));
        var queue = mock(IndexingQueue.class);
        when(queue.claim(any(), any(), any())).thenReturn(Optional.of(new Claim("orders", false, "replica/1", null)),
                Optional.empty());
        var service = mock(IndexingService.class);
        var running = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            running.countDown();
            while (true) {
                try {
                    release.await();
                    return null;
                } catch (InterruptedException ignored) {
                    // a run waiting for a clone does not react to the interrupt either
                }
            }
        }).when(service).indexClaimed(any(), anyBoolean(), any(), anyBoolean());
        var jobs = new IndexingJobs(properties(), catalog, service, queue, mock(IndexingMetrics.class),
                mock(TermStatistics.class));
        jobs.shutdownWait(Duration.ofMillis(100));
        try {
            jobs.onApplicationEvent(mock(ApplicationReadyEvent.class));
            assertThat(running.await(5, TimeUnit.SECONDS)).isTrue();
            jobs.close();
            verify(service).releaseLeases();
        } finally {
            release.countDown();
        }
    }

    @Test
    void close_releasesAScheduledRunWhoseDiscoveryDoesNotStop() throws Exception {
        var catalog = mock(RepositoryCatalog.class);
        var queue = mock(IndexingQueue.class);
        var tick = new IndexingQueue.Tick(Instant.now(), java.util.UUID.randomUUID());
        when(queue.claimTick(any())).thenReturn(Optional.of(tick), Optional.empty());
        var discovering = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            discovering.countDown();
            while (true) {
                try {
                    release.await();
                    return List.of();
                } catch (InterruptedException ignored) {
                    // a listing over HTTP does not react to the interrupt either
                }
            }
        }).when(catalog).discover();
        var jobs = new IndexingJobs(properties(), catalog, mock(IndexingService.class), queue,
                mock(IndexingMetrics.class), mock(TermStatistics.class));
        jobs.shutdownWait(Duration.ofMillis(100));
        try {
            jobs.onApplicationEvent(mock(ApplicationReadyEvent.class));
            assertThat(discovering.await(5, TimeUnit.SECONDS)).isTrue();
            jobs.close();
            verify(queue).releaseTick(tick);
        } finally {
            release.countDown();
        }
    }

    private static IndexingProperties properties() {
        IndexingProperties properties = mock(IndexingProperties.class, Answers.RETURNS_DEEP_STUBS);
        when(properties.indexing().concurrency()).thenReturn(1);
        when(properties.indexing().leaseTimeout()).thenReturn(Duration.ofMinutes(10));
        return properties;
    }
}
