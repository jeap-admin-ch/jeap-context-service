package org.example.platform.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Publishes the messages that services have written into the outbox table.
 * <p>
 * Services never send to the broker directly; {@link TransactionalOutbox#send} only inserts a row in the same
 * transaction as the business change. This relay picks up pending rows in insertion order and hands them to the
 * broker. A row is marked as sent only after the broker has acknowledged it, which gives at-least-once delivery:
 * after a crash between the acknowledgement and the update, the row is sent again.
 * <p>
 * Only the replica holding the relay lease publishes. The others keep polling the lease and take over once it has
 * expired, so that the order of the rows is preserved without a long-held table lock.
 */
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxRepository repository;
    private final RelayLease lease;
    private final MessagePublisher publisher;
    private final OutboxRelayProperties properties;
    private final Clock clock;

    /** Delay before the next attempt after the broker rejected a row; doubled on every consecutive failure. */
    private Duration backoff;

    public OutboxRelay(OutboxRepository repository, RelayLease lease, MessagePublisher publisher,
                       OutboxRelayProperties properties, Clock clock) {
        this.repository = repository;
        this.lease = lease;
        this.publisher = publisher;
        this.properties = properties;
        this.clock = clock;
        this.backoff = properties.initialBackoff();
    }

    /**
     * Runs one relay cycle: renews or acquires the lease, then sends up to one batch of pending rows.
     * Called by the poll timer and, right after a transaction with outbox rows has committed, by the
     * commit listener.
     *
     * @return the number of rows sent in this cycle
     */
    public int relayOnce() {
        if (!lease.acquireOrRenew(properties.leaseDuration())) {
            return 0; // another replica is relaying
        }
        List<OutboxMessage> batch = repository.findPending(properties.batchSize());
        int sent = 0;
        for (OutboxMessage message : batch) {
            if (!send(message)) {
                // Stop at the failing row: sending later rows first would reorder the messages a consumer sees.
                break;
            }
            sent++;
        }
        return sent;
    }

    private boolean send(OutboxMessage message) {
        try {
            publisher.publish(message.topic(), message.key(), message.headers(), message.payload())
                    .get(properties.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            repository.markSent(message.id(), Instant.now(clock));
            backoff = properties.initialBackoff();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("Broker rejected outbox message {} for topic {}, retrying in {}",
                    message.id(), message.topic(), backoff, e);
            repository.recordFailedAttempt(message.id(), e.getMessage());
            sleepQuietly(backoff);
            backoff = min(backoff.multipliedBy(2), properties.maxBackoff());
            return false;
        }
    }

    /**
     * Deletes sent rows older than the configured retention, in batches so that no long lock is held.
     * Rows that were never sent are kept, however old they are.
     *
     * @return the number of rows deleted
     */
    public int cleanUp() {
        Instant threshold = Instant.now(clock).minus(properties.retention());
        int total = 0;
        int deleted;
        do {
            deleted = repository.deleteSentBefore(threshold, properties.cleanupBatchSize());
            total += deleted;
        } while (deleted == properties.cleanupBatchSize());
        if (total > 0) {
            log.info("Removed {} sent outbox messages older than {}", total, threshold);
        }
        return total;
    }

    /** Age of the oldest row that has not been sent yet, exposed as a gauge for alerting. */
    public Duration oldestPendingAge() {
        return repository.oldestPendingCreatedAt()
                .map(created -> Duration.between(created, Instant.now(clock)))
                .orElse(Duration.ZERO);
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private static void sleepQuietly(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
