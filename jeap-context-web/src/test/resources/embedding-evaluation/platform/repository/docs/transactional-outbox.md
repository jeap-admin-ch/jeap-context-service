# Transactional Outbox

A service that changes its database and then publishes a message about the change faces a dual-write problem: the
database commit may succeed while sending to the broker fails, or the other way round. Either the message is lost or
it announces a change that never happened. The transactional outbox removes this gap.

## How it works

Instead of sending the message to the broker directly, the service writes it into the table `outbox_message` - in the
**same database transaction** as the business change. Either both are committed or neither is.

```java
@Transactional
public void approve(PermitId id) {
    Permit permit = permits.get(id);
    permit.approve();
    outbox.send("permit-approved", new PermitApprovedEvent(permit));
}
```

`TransactionalOutbox.send` only inserts a row. It requires an active transaction and throws an exception when called
outside of one, so that a missing `@Transactional` is noticed in the first test rather than in production.

## The relay

A background component, the `OutboxRelay`, reads pending rows and hands them to the broker. A row is marked as sent
only after the broker has acknowledged it. If the service crashes in between, the relay sends the row again after the
restart: the outbox guarantees *at-least-once* delivery, never *exactly-once*. Consumers must therefore tolerate
duplicates, see [Idempotent consumers](idempotency.md).

```yaml
acme:
  platform:
    outbox:
      relay:
        poll-interval: 500ms
        batch-size: 100
      cleanup:
        retention: 7d
        cron: "0 15 3 * * *"
```

The relay is woken up immediately after a transaction with outbox rows commits; the poll interval only matters for
rows left over after a failure or written by another replica.

### Only one relay at a time

With several replicas, each one runs a relay, but only one of them holds the relay lease at any moment. The lease is a
row in `outbox_lease` with an owner and an expiry; the holder renews it with every batch. If the holder disappears,
another replica takes over once the lease has expired. This keeps the messages in order without locking the outbox
table for long.

## Ordering

Rows are sent in the order of their insertion id. Messages written in the same transaction are sent in the order in
which `send` was called. Across topics there is no ordering guarantee.

When the broker rejects a message, the relay stops at that row and retries it with an increasing delay. It does not
skip ahead, because sending later messages first would break the order a consumer sees. A row that keeps failing shows
up in the gauge `acme.outbox.oldest.pending.age`; alert on it.

## Cleanup of sent messages

Sent rows are kept for the configured retention, which helps when a delivery has to be investigated. A housekeeping job
deletes older sent rows in batches of 1000 so that the deletion does not hold long locks. Unsent rows are never
deleted, however old they are.

## When not to use the outbox

Messages that do not belong to a database change - a heartbeat, a notification triggered by a timer - gain nothing from
the outbox. Send them directly with the producer.
