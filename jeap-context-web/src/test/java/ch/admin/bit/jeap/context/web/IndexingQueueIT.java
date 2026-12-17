package ch.admin.bit.jeap.context.web;

import ch.admin.bit.jeap.context.domain.IndexingProperties.Repository;
import ch.admin.bit.jeap.context.domain.indexing.IndexingJobs.Submission;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue;
import ch.admin.bit.jeap.context.persistence.JdbcCatalogStore;
import ch.admin.bit.jeap.context.persistence.JdbcIndexRepository;
import ch.admin.bit.jeap.context.persistence.JdbcIndexingQueue;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

class IndexingQueueIT extends IndexingIntegrationTestBase {
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}

    @Autowired
    private JdbcTemplate admin;

    @ParameterizedTest(name = "claim committed before submission: {0}")
    @ValueSource(booleans = {true, false})
    void blockedBatchSubmissionLeavesRunningJobsAvailableForRenewal(boolean commitBeforeSubmission,
            @Autowired IndexingQueue queue, @Autowired DataSource db, @Autowired PlatformTransactionManager transactions)
            throws Exception {
        var running = new Repository("batch-lock-a", "https://example.org/a", null, null, null, null, "apps");
        var waiting = new Repository("batch-lock-b", "https://example.org/b", null, null, null, null, "apps");
        var both = List.of(running, waiting);
        try (var executor = Executors.newSingleThreadExecutor(); var lock = db.getConnection();
             var statement = lock.prepareStatement(
                     "SELECT pg_backend_pid() FROM repository_state WHERE repository_id = ? FOR UPDATE")) {
            queue.submit(both, false, null);
            lock.setAutoCommit(false);
            statement.setString(1, waiting.id());
            try (var result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                int waitingRowBlocker = result.getInt(1);
                var tx = transactions.getTransaction(TransactionDefinition.withDefaults());
                try {
                    var claim = queue.claim("batch-lock-test", Duration.ofMinutes(5), List.of(running.id())).orElseThrow();
                    var before = admin.queryForObject("SELECT run_started_at FROM repository_state WHERE repository_id = ?",
                            Timestamp.class, running.id());
                    int claimBlocker = admin.queryForObject("SELECT pg_backend_pid()", Integer.class);
                    if (commitBeforeSubmission) {
                        transactions.commit(tx);
                    }
                    var submit = executor.submit(() -> queue.submit(both, true, null));
                    if (!commitBeforeSubmission) {
                        // The submitter saw A queued and is waiting to lock it. Committing now makes it see A running.
                        awaitBlockedBy(claimBlocker);
                        transactions.commit(tx);
                    }
                    awaitBlockedBy(waitingRowBlocker);
                    queue.renew(claim.owner());
                    assertThat(admin.queryForObject("SELECT run_started_at FROM repository_state WHERE repository_id = ?",
                            Timestamp.class, running.id())).isAfter(before);
                    lock.rollback();
                    assertThat(submit.get(5, TimeUnit.SECONDS)).containsExactlyInAnyOrderEntriesOf(Map.of(
                            running.id(), Submission.ALREADY_RUNNING, waiting.id(), Submission.ALREADY_QUEUED));
                } finally {
                    if (!tx.isCompleted()) {
                        transactions.rollback(tx);
                    }
                    lock.rollback();
                }
            }
        } finally {
            admin.update("DELETE FROM repository_state WHERE repository_id IN (?, ?)", running.id(), waiting.id());
        }
    }

    private void awaitBlockedBy(int blocker) {
        await().atMost(Duration.ofSeconds(5)).until(() -> admin.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                    WHERE datname = current_database() AND ? = ANY(pg_blocking_pids(pid)))
                """, Boolean.class, blocker));
    }

    @Test
    void replicasShareJobsRecoverExpiredClaimsAndCompleteTheBatchOnce() throws Exception {
        String database = "queue_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + database);
        try (var context = new AnnotationConfigApplicationContext()) {
            DataSource db = otherDatabaseAsSuperuser(database);
            Flyway.configure().dataSource(db).load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(db);
            context.register(Transactions.class);
            context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(db));
            context.registerBean(JdbcIndexingQueue.class, () -> new JdbcIndexingQueue(jdbc, Duration.ofSeconds(30)));
            context.refresh();
            var queue = context.getBean(IndexingQueue.class);
            var timeout = Duration.ofSeconds(30);
            var ids = List.of("one", "two");
            var tick = Instant.now();
            var one = new Repository("one", "https://example.org/one", null, null, null, null, "apps");
            var two = new Repository("two", "https://example.org/two", null, null, null, null, "infra");
            queue.schedule(tick);
            var lost = queue.claimTick(UUID.randomUUID()).orElseThrow();
            queue.schedule(tick);
            assertThat(queue.claimTick(UUID.randomUUID())).isEmpty();
            jdbc.update("UPDATE pending_indexing_tick SET claimed_at = now() - interval '1 hour'");
            var recovered = queue.claimTick(UUID.randomUUID()).orElseThrow();
            try (var locked = db.getConnection(); var statement = locked.createStatement()) {
                locked.setAutoCommit(false);
                statement.executeUpdate("DELETE FROM pending_indexing_tick");
                CompletableFuture.runAsync(() -> queue.renewTick(recovered)).get(5, TimeUnit.SECONDS);
                locked.rollback();
            }
            queue.finishTick(lost, List.of(one));
            assertThat(queue.claim("worker", timeout, ids)).isEmpty();
            jdbc.execute("ALTER TABLE repository_state ADD CONSTRAINT reject_two CHECK (repository_id <> 'two')");
            assertThatThrownBy(() -> queue.finishTick(recovered, List.of(one, two)))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(queue.claim("worker", timeout, ids)).isEmpty();
            jdbc.execute("ALTER TABLE repository_state DROP CONSTRAINT reject_two");
            queue.finishTick(recovered, List.of(one, two));
            queue.schedule(tick);
            assertThat(queue.claimTick(UUID.randomUUID())).isEmpty();
            assertThat(queue.submit(List.of(one), true, null)).containsEntry("one", Submission.ALREADY_QUEUED);
            IndexingQueue.Claim second;
            // Hold the first queue row on a separate connection while another replica claims work.
            try (var locked = db.getConnection()) {
                locked.setAutoCommit(false);
                try (var statement = locked.prepareStatement("SELECT repository_id FROM repository_state WHERE repository_id = 'one' FOR UPDATE")) {
                    statement.execute();
                    second = CompletableFuture.supplyAsync(() -> queue.claim("worker-b", timeout, ids).orElseThrow())
                            .get(5, TimeUnit.SECONDS);
                    assertThat(second.repository()).isEqualTo("two");
                } finally {
                    locked.rollback();
                }
            }
            var first = queue.claim("worker-a", timeout, ids).orElseThrow();
            var index = new JdbcIndexRepository(jdbc,
                    new TransactionTemplate(context.getBean(DataSourceTransactionManager.class)), timeout);
            var revision = index.createRevision(first.repository(), "main", "abc", "chunking", "selection", 1);
            jdbc.update("UPDATE repository_state SET run_started_at = now() - interval '1 hour'");
            index.whileOwned(first.repository(), first.owner(), () -> {
                // Heartbeats skip the publishing job and still renew the other worker.
                CompletableFuture.runAsync(() -> {
                    queue.renew(first.owner());
                    queue.renew(second.owner());
                }).orTimeout(5, TimeUnit.SECONDS).join();
                assertThat(CompletableFuture.supplyAsync(() -> queue.claim("contender", timeout, ids))
                        .orTimeout(5, TimeUnit.SECONDS).join()).isEmpty();
                index.publish(first.repository(), revision, 0, 0, 0, Map.of());
            });
            // No intervening heartbeat: the publication itself must leave a valid lease until finish.
            assertThat(queue.claim("contender", timeout, ids)).isEmpty();
            assertThat(jdbc.queryForObject("""
                    SELECT s.run_started_at > r.finished_at FROM repository_state s
                    JOIN index_revision r ON r.id = s.active_revision_id WHERE r.id = ?
                    """, Boolean.class, revision)).isTrue();
            assertThat(first.force()).isTrue();
            assertThat(second.repository()).isNotEqualTo(first.repository());
            assertThat(queue.submit(List.of(one), true, null)).containsEntry("one", Submission.ALREADY_RUNNING);
            assertThat(queue.claim("worker-c", timeout, ids)).isEmpty();
            jdbc.update("UPDATE repository_state SET run_started_at = now() - interval '1 hour' WHERE run_owner = 'worker-a'");
            assertThat(queue.submit(List.of(one), true, null)).containsEntry("one", Submission.ALREADY_QUEUED);
            var retry = queue.claim("worker-c", timeout, ids).orElseThrow();
            assertThat(retry.repository()).isEqualTo(first.repository());
            assertThat(queue.finish(first)).isEmpty();
            assertThat(queue.finish(second)).isEmpty();
            assertThat(queue.finish(retry)).get().extracting(IndexingQueue.CompletedBatch::trigger).isEqualTo("schedule");
            assertThat(queue.claim("worker-b", timeout, ids)).isEmpty();
            jdbc.update("UPDATE repository_state SET run_state = 'RUNNING', run_started_at = now() - interval '1 day' WHERE repository_id = 'one'");
            assertThat(queue.submit(List.of(one), false, null)).containsEntry("one", Submission.ACCEPTED);
            var unknownHere = queue.claim("after-upgrade", timeout, ids).orElseThrow();
            assertThat(queue.submit(List.of(two), false, null)).containsEntry("two", Submission.ACCEPTED);
            queue.defer(unknownHere);
            // A replica with a different catalog skips both jobs without changing their queue position.
            var queued = jdbc.queryForList("SELECT repository_id, queued_at FROM repository_state ORDER BY repository_id");
            for (int poll = 0; poll < 2; poll++) {
                assertThat(queue.claim("unknown-here", timeout, List.of("elsewhere"))).isEmpty();
            }
            assertThat(jdbc.queryForList("SELECT repository_id, queued_at FROM repository_state ORDER BY repository_id"))
                    .isEqualTo(queued);
            assertThat(queue.claim("other-replica", timeout, List.of("one")).orElseThrow().repository()).isEqualTo("one");
            assertThat(queue.claim("other-replica", timeout, ids).orElseThrow().repository()).isEqualTo("two");
            assertThat(jdbc.queryForList("SELECT corpus FROM repository_state", String.class))
                    .containsExactlyInAnyOrder("apps", "infra");
            queue.schedule(tick.plusSeconds(60));
            var held = queue.claimTick(UUID.randomUUID()).orElseThrow();
            assertThat(queue.claimTick(UUID.randomUUID())).isEmpty();
            queue.releaseTick(held);
            var takenOver = queue.claimTick(UUID.randomUUID()).orElseThrow();
            assertThat(takenOver.instant()).isEqualTo(held.instant());
            queue.finishTick(held, List.of());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pending_indexing_tick", Integer.class)).isOne();

            var attempt = takenOver;
            for (int minutes : List.of(1, 2, 4, 8, 16, 32, 60, 60)) {
                var before = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
                queue.retryTick(attempt);
                queue.releaseTick(attempt);
                assertThat(queue.claimTick(UUID.randomUUID())).isEmpty();
                var due = jdbc.queryForObject("SELECT retry_after FROM pending_indexing_tick", Timestamp.class).toInstant();
                var after = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
                assertThat(due).isBetween(before.plus(Duration.ofMinutes(minutes)), after.plus(Duration.ofMinutes(minutes)));
                jdbc.update("UPDATE pending_indexing_tick SET retry_after = now()");
                attempt = queue.claimTick(UUID.randomUUID()).orElseThrow();
            }
            queue.retryTick(attempt);
            queue.schedule(tick.plusSeconds(120));
            var next = queue.claimTick(UUID.randomUUID()).orElseThrow();
            assertThat(next.instant()).isAfter(attempt.instant());
        } finally {
            admin.execute("DROP DATABASE " + database);
        }
    }

    @Test
    void removingTheRepositoryOfTheLastDeferredRequest_endsItsBatch() {
        String database = "removal_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + database);
        try (var context = new AnnotationConfigApplicationContext()) {
            DataSource db = otherDatabaseAsSuperuser(database);
            Flyway.configure().dataSource(db).load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(db);
            var transactions = new DataSourceTransactionManager(db);
            context.register(Transactions.class);
            context.registerBean(DataSourceTransactionManager.class, () -> transactions);
            context.registerBean(JdbcIndexingQueue.class, () -> new JdbcIndexingQueue(jdbc, Duration.ofSeconds(30)));
            context.refresh();
            var queue = context.getBean(IndexingQueue.class);
            var index = new JdbcIndexRepository(jdbc, new TransactionTemplate(transactions), Duration.ofSeconds(30));
            var timeout = Duration.ofSeconds(30);
            var known = new Repository("known", "https://example.org/known", null, null, null, null, "apps");
            var gone = new Repository("gone", "https://example.org/gone", null, null, null, null, "apps");
            var catalog = new JdbcCatalogStore(jdbc, new TransactionTemplate(transactions));
            var grace = Duration.ofMinutes(15);
            queue.submit(List.of(known, gone), false, "schedule");
            assertThat(catalog.needsReconciliation(grace, List.of("known", "gone"))).isFalse();
            assertThat(catalog.needsReconciliation(grace, List.of("known"))).isTrue();
            catalog.markMissing(List.of("gone"));
            assertThat(catalog.needsReconciliation(grace, List.of("known"))).isFalse();
            catalog.clearMissing(List.of("gone"));

            var first = queue.claim("worker", timeout, List.of("known", "gone")).orElseThrow();
            var second = queue.claim("worker", timeout, List.of("known", "gone")).orElseThrow();
            var deferred = first.repository().equals("gone") ? first : second;
            queue.defer(deferred);
            assertThat(queue.finish(deferred == first ? second : first)).isEmpty();

            var since = Instant.parse("2026-01-01T00:00:00Z");
            assertThat(index.remove("gone", since, timeout).removed()).isFalse();
            var newMark = since.plusSeconds(10);
            jdbc.update("INSERT INTO missing_repository(repository_id, missing_since) VALUES ('gone', ?)",
                    java.sql.Timestamp.from(newMark));
            assertThat(index.remove("gone", since, timeout).removed()).isFalse();
            assertThat(index.indexedRepositoryIds()).contains("gone");
            IndexRepository.Removal removal = index.remove("gone", newMark, timeout);

            assertThat(removal.removed()).isTrue();
            assertThat(removal.endedBatches()).singleElement()
                    .extracting(IndexingQueue.CompletedBatch::trigger).isEqualTo("schedule");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM indexing_batch", Integer.class)).isZero();
            assertThat(index.remove("gone", newMark, timeout).endedBatches()).isEmpty();
        } finally {
            admin.execute("DROP DATABASE " + database);
        }
    }
}
