package ch.admin.bit.jeap.context.domain.port;

import ch.admin.bit.jeap.context.domain.IndexingProperties.Repository;
import ch.admin.bit.jeap.context.domain.indexing.IndexingJobs.Submission;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Durable index requests shared by all replicas of an instance. */
public interface IndexingQueue {
    record Claim(String repository, boolean force, String owner, UUID batch) {}
    record CompletedBatch(String trigger, Duration duration, boolean published) {}

    record Tick(Instant instant, UUID owner) {}

    /** Persist the scheduled instant once across all replicas. */
    void schedule(Instant tick);
    Optional<Tick> claimTick(UUID owner);
    void renewTick(Tick tick);

    /** Gives up a claimed tick, so that another replica takes it over at once instead of after the lease timeout. */
    void releaseTick(Tick tick);

    /** Release a failed tick after a shared backoff period. */
    void retryTick(Tick tick);

    /** Enqueue a scheduled batch and acknowledge its tick in one transaction, if still owned. */
    void finishTick(Tick tick, List<Repository> repositories);

    Map<String, Submission> submit(List<Repository> repositories, boolean force, String trigger);

    /** Claim the oldest available job for a repository this replica knows. */
    Optional<Claim> claim(String owner, Duration leaseTimeout, List<String> repositoryIds);
    void renew(String owner);
    Optional<CompletedBatch> finish(Claim claim);
    void retry(Claim claim);

    /** Releases a claim and queues the repository again behind the others, keeping its request and batch. */
    void defer(Claim claim);
}
