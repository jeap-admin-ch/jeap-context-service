package ch.admin.bit.jeap.context.web;

import ch.admin.bit.jeap.context.domain.IndexingProperties.Repository;
import ch.admin.bit.jeap.context.domain.indexing.IndexingJobs.Submission;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue;
import ch.admin.bit.jeap.context.persistence.JdbcIndexingQueue;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class IndexingQueueIT extends IndexingIntegrationTestBase {
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}

    @Autowired
    private JdbcTemplate admin;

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
            var tick = Instant.now();
            var one = new Repository("one", "https://example.org/one", null, null, null, null, "apps");
            var two = new Repository("two", "https://example.org/two", null, null, null, null, "infra");
            assertThat(queue.submit(List.of(one, two), false, "schedule", tick)).hasSize(2);
            assertThat(queue.submit(List.of(one, two), false, "schedule", tick)).isEmpty();
            assertThat(queue.submit(List.of(one), true, null, null)).containsEntry("one", Submission.ALREADY_QUEUED);
            IndexingQueue.Claim second;
            // Hold the first queue row on a separate connection while another replica claims work.
            try (var locked = db.getConnection()) {
                locked.setAutoCommit(false);
                try (var statement = locked.prepareStatement("SELECT repository_id FROM repository_state WHERE repository_id = 'one' FOR UPDATE")) {
                    statement.execute();
                    second = CompletableFuture.supplyAsync(() -> queue.claim("worker-b", timeout).orElseThrow())
                            .get(5, TimeUnit.SECONDS);
                    assertThat(second.repository()).isEqualTo("two");
                } finally {
                    locked.rollback();
                }
            }
            var first = queue.claim("worker-a", timeout).orElseThrow();
            assertThat(first.force()).isTrue();
            assertThat(second.repository()).isNotEqualTo(first.repository());
            assertThat(queue.submit(List.of(one), true, null, null)).containsEntry("one", Submission.ALREADY_RUNNING);
            assertThat(queue.claim("worker-c", timeout)).isEmpty();
            jdbc.update("UPDATE repository_state SET run_started_at = now() - interval '1 hour' WHERE run_owner = 'worker-a'");
            assertThat(queue.submit(List.of(one), true, null, null)).containsEntry("one", Submission.ALREADY_QUEUED);
            var retry = queue.claim("worker-c", timeout).orElseThrow();
            assertThat(retry.repository()).isEqualTo(first.repository());
            assertThat(queue.finish(first)).isEmpty();
            assertThat(queue.finish(second)).isEmpty();
            assertThat(queue.finish(retry)).get().extracting(IndexingQueue.CompletedBatch::trigger).isEqualTo("schedule");
            assertThat(queue.claim("worker-b", timeout)).isEmpty();
            jdbc.update("UPDATE repository_state SET run_state = 'RUNNING', run_started_at = now() - interval '1 day' WHERE repository_id = 'one'");
            assertThat(queue.submit(List.of(one), false, null, null)).containsEntry("one", Submission.ACCEPTED);
            assertThat(queue.claim("after-upgrade", timeout)).isPresent();
            assertThat(jdbc.queryForList("SELECT corpus FROM repository_state", String.class))
                    .containsExactlyInAnyOrder("apps", "infra");
        } finally {
            admin.execute("DROP DATABASE " + database);
        }
    }
}
