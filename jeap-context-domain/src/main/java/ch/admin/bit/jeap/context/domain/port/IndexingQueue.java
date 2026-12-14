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

    Map<String, Submission> submit(List<Repository> repositories, boolean force, String trigger, Instant scheduledAt);
    Optional<Claim> claim(String owner, Duration leaseTimeout);
    void renew(String owner);
    Optional<CompletedBatch> finish(Claim claim);
    void retry(Claim claim);
}
