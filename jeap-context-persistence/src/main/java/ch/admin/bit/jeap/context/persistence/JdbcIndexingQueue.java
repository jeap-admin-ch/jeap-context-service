package ch.admin.bit.jeap.context.persistence;

import ch.admin.bit.jeap.context.domain.IndexingProperties.Repository;
import ch.admin.bit.jeap.context.domain.indexing.IndexingJobs.Submission;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class JdbcIndexingQueue implements IndexingQueue {
    private final JdbcTemplate jdbc;

    private final Duration leaseTimeout;

    public JdbcIndexingQueue(JdbcTemplate jdbc, Duration leaseTimeout) {
        this.leaseTimeout = leaseTimeout;
        this.jdbc = jdbc;
    }

    @Override
    public void schedule(Instant tick) {
        jdbc.update("""
                WITH scheduled AS (
                    INSERT INTO indexing_schedule (singleton, last_tick) VALUES (true, ?)
                    ON CONFLICT (singleton) DO UPDATE SET last_tick = excluded.last_tick
                    WHERE indexing_schedule.last_tick < excluded.last_tick
                    RETURNING last_tick
                )
                INSERT INTO pending_indexing_tick (tick) SELECT last_tick FROM scheduled
                """, Timestamp.from(tick));
    }

    @Override
    public Optional<Tick> claimTick(UUID owner) {
        return jdbc.query("""
                WITH candidate AS (
                    SELECT tick FROM pending_indexing_tick
                    WHERE (retry_after IS NULL OR retry_after <= now())
                      AND (claimed_at IS NULL OR claimed_at <= now() - (? * interval '1 millisecond'))
                    ORDER BY tick LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE pending_indexing_tick p SET owner = ?, claimed_at = now()
                FROM candidate WHERE p.tick = candidate.tick RETURNING p.tick
                """, (rs, row) -> new Tick(rs.getTimestamp(1).toInstant(), owner),
                leaseTimeout.toMillis(), owner).stream().findFirst();
    }

    @Override
    public void renewTick(Tick tick) {
        jdbc.update("""
                UPDATE pending_indexing_tick SET claimed_at = now() WHERE tick IN (
                    SELECT tick FROM pending_indexing_tick WHERE tick = ? AND owner = ? FOR UPDATE SKIP LOCKED
                )
                """,
                Timestamp.from(tick.instant()), tick.owner());
    }

    @Override
    public void releaseTick(Tick tick) {
        jdbc.update("UPDATE pending_indexing_tick SET owner = NULL, claimed_at = NULL WHERE tick = ? AND owner = ?",
                Timestamp.from(tick.instant()), tick.owner());
    }

    @Override
    public void retryTick(Tick tick) {
        jdbc.update("""
                UPDATE pending_indexing_tick
                SET owner = NULL, claimed_at = NULL,
                    retry_after = clock_timestamp() + least(60, 1 << failures) * interval '1 minute',
                    failures = least(6, failures + 1)
                WHERE tick = ? AND owner = ?
                """, Timestamp.from(tick.instant()), tick.owner());
    }

    @Override
    @Transactional
    public void finishTick(Tick tick, List<Repository> repositories) {
        if (jdbc.update("DELETE FROM pending_indexing_tick WHERE tick = ? AND owner = ?",
                Timestamp.from(tick.instant()), tick.owner()) == 1) {
            submit(repositories, false, "schedule");
        }
    }

    @Override
    @Transactional
    public Map<String, Submission> submit(List<Repository> repositories, boolean force, String trigger) {
        UUID batch = null;
        if (trigger != null) {
            batch = UUID.randomUUID();
            jdbc.update("INSERT INTO indexing_batch (id, trigger_name) VALUES (?, ?)", batch, trigger);
        }
        Map<String, Submission> submissions = new LinkedHashMap<>();
        repositories.forEach(repository -> submissions.put(repository.id(), null));
        // A consistent lock order also permits two different discovery snapshots to be submitted concurrently.
        for (Repository repository : repositories.stream().sorted(Comparator.comparing(Repository::id)).toList()) {
            submissions.put(repository.id(), submitRepository(repository, force, batch));
        }
        if (batch != null && !submissions.containsValue(Submission.ACCEPTED)) {
            jdbc.update("DELETE FROM indexing_batch WHERE id = ?", batch);
        }
        return submissions;
    }

    private Submission submitRepository(Repository repository, boolean force, UUID batch) {
        String id = repository.id();
        while (true) {
            // The common no-op paths only read committed state, leaving the row free for heartbeats.
            Submission observed = submissionState(id, false);
            if (observed == Submission.ALREADY_RUNNING || (observed == Submission.ALREADY_QUEUED && !force)) {
                return observed;
            }
            if (observed == null && jdbc.update("""
                    INSERT INTO repository_state(repository_id, corpus, queued_at, force_index, batch_id)
                    VALUES (?, ?, clock_timestamp(), ?, ?) ON CONFLICT DO NOTHING
                    """, id, repository.corpus(), force, batch) == 1) {
                return Submission.ACCEPTED;
            }

            jdbc.execute("SAVEPOINT queue_submission");
            Submission locked = submissionState(id, true);
            if (locked == Submission.ACCEPTED) {
                jdbc.update("""
                        UPDATE repository_state SET corpus = ?, queued_at = clock_timestamp(), force_index = ?, batch_id = ?
                        WHERE repository_id = ?
                        """, repository.corpus(), force, batch, id);
            } else if (locked == Submission.ALREADY_QUEUED && force) {
                jdbc.update("UPDATE repository_state SET force_index = true WHERE repository_id = ?", id);
            } else {
                // A worker may have claimed the row since the first read. Drop this lock before processing the batch.
                jdbc.execute("ROLLBACK TO SAVEPOINT queue_submission");
            }
            jdbc.execute("RELEASE SAVEPOINT queue_submission");
            if (locked != null) {
                return locked;
            }
            // Cleanup deleted the row between the lookup and the lock. Try to insert it again.
        }
    }

    private Submission submissionState(String id, boolean lock) {
        String sql = """
                SELECT CASE WHEN run_state = 'RUNNING' AND run_started_at > clock_timestamp() - (? * interval '1 millisecond')
                            THEN 'ALREADY_RUNNING'
                            WHEN queued_at IS NOT NULL THEN 'ALREADY_QUEUED' ELSE 'ACCEPTED' END
                FROM repository_state WHERE repository_id = ?
                """;
        return jdbc.queryForList(lock ? sql + " FOR UPDATE" : sql, Submission.class, leaseTimeout.toMillis(), id)
                .stream().findFirst().orElse(null);
    }

    @Override
    @Transactional
    public Optional<Claim> claim(String owner, Duration timeout, List<String> repositoryIds) {
        if (repositoryIds.isEmpty()) {
            return Optional.empty();
        }
        var claims = jdbc.query("""
                WITH candidate AS (
                    SELECT repository_id FROM repository_state
                    WHERE queued_at IS NOT NULL AND repository_id = ANY (?) AND (run_state <> 'RUNNING' OR
                        run_started_at <= now() - (? * interval '1 millisecond'))
                    ORDER BY queued_at, repository_id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE repository_state s SET run_state = 'RUNNING', run_owner = ?, run_started_at = now()
                FROM candidate WHERE s.repository_id = candidate.repository_id
                RETURNING s.repository_id, s.force_index, s.batch_id
                """, (rs, i) -> new Claim(rs.getString(1), rs.getBoolean(2), owner, rs.getObject(3, UUID.class)),
                repositoryIds.toArray(String[]::new), timeout.toMillis(), owner);
        claims.stream().filter(job -> job.batch() != null).forEach(job ->
                jdbc.update("UPDATE indexing_batch SET started_at = now() WHERE id = ? AND started_at IS NULL",
                        job.batch()));
        return claims.stream().findFirst();
    }

    @Override
    public void renew(String owner) {
        jdbc.update("""
                UPDATE repository_state SET run_started_at = now() WHERE repository_id IN (
                    SELECT repository_id FROM repository_state WHERE run_owner = ? FOR UPDATE SKIP LOCKED
                )
                """, owner);
    }

    @Override
    @Transactional
    public Optional<CompletedBatch> finish(Claim claim) {
        int updated = jdbc.update("""
                UPDATE repository_state SET queued_at = NULL, force_index = false, batch_id = NULL,
                        run_state = 'IDLE', run_owner = NULL
                WHERE repository_id = ? AND run_owner = ?
                """, claim.repository(), claim.owner());
        if (updated == 0 || claim.batch() == null) {
            return Optional.empty();
        }
        // Serialize final acknowledgements so exactly one worker observes an empty batch.
        jdbc.queryForList("SELECT id FROM indexing_batch WHERE id = ? FOR UPDATE", UUID.class, claim.batch());
        return jdbc.query("""
                DELETE FROM indexing_batch WHERE id = ?
                    AND NOT EXISTS (SELECT 1 FROM repository_state WHERE batch_id = ?)
                RETURNING trigger_name, (extract(epoch FROM (clock_timestamp() - started_at)) * 1000)::bigint, published
                """, (rs, i) -> new CompletedBatch(rs.getString(1), Duration.ofMillis(rs.getLong(2)), rs.getBoolean(3)),
                claim.batch(), claim.batch()).stream().findFirst();
    }

    @Override
    public void defer(Claim claim) {
        jdbc.update("""
                UPDATE repository_state SET run_state = 'IDLE', run_owner = NULL, queued_at = clock_timestamp()
                WHERE repository_id = ? AND run_owner = ?
                """, claim.repository(), claim.owner());
    }

    @Override
    public void retry(Claim claim) {
        jdbc.update("""
                UPDATE repository_state SET run_state = 'IDLE', run_owner = NULL
                WHERE repository_id = ? AND run_owner = ?
                """, claim.repository(), claim.owner());
    }
}
