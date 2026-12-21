# Idempotent Consumers

The broker, the outbox relay and the error-handling service all deliver *at least once*. Sooner or later every consumer
receives a message it has already processed: after a rebalance, after a crash before the offset was committed, after
an operator resent a failure. An idempotent consumer produces the same result whether a message arrives once or five
times.

## The idempotence id

Every message published through Acme Platform carries an **idempotence id** in its header `acme-idempotence-id`. The
producer chooses it so that it identifies the business fact, not the delivery:

```java
outbox.send("permit-approved", event, IdempotenceId.of("permit-approved", permit.id(), permit.version()));
```

Two sends of the same fact get the same id. Two different facts - the same permit approved, revoked and approved again
- get different ids because the version differs. A random UUID per send would defeat the purpose: a retried send would
look like a new fact.

## Deduplication table

On the consumer side, annotate the listener method:

```java
@IdempotentListener
@MessageListener(topic = "permit-events")
public void on(PermitApprovedEvent event) {
    invoices.createFor(event.permitId());
}
```

Before calling the method, the platform inserts the pair of consumer name and idempotence id into the table
`processed_message`, within the same transaction as the listener's own changes. The pair is the table's primary key.

- If the insert succeeds, the message is new: the listener runs, and the row is committed together with its work.
- If the insert fails with a key violation, the message was processed before: the listener is **skipped**, the offset
  is committed, and the counter `acme.idempotency.duplicates` is increased.

Because the row and the business change commit together, there is no window in which the work is done but the id not
recorded, or the other way round.

## What happens on redelivery

| Case | Result |
|---|---|
| Message processed and committed, then delivered again | Skipped, logged at debug level |
| Listener failed, transaction rolled back, message delivered again | Processed normally, the row was rolled back too |
| Two replicas receive the same message at the same time | One commits; the other's insert waits on the key, then fails and skips |

## Retention of processed ids

The table grows with every message. Rows older than the retention are deleted by a nightly job:

```yaml
acme:
  platform:
    idempotency:
      retention: 30d
      cleanup-cron: "0 0 4 * * *"
```

The retention must be longer than the longest time a duplicate can still arrive. An operator may resend a failure from
the error-handling service weeks later; choose the retention accordingly.

## Side effects outside the database

The deduplication table only protects changes in the same database. Calls to other systems - sending an e-mail,
calling a REST API - are not rolled back with the transaction. Make them idempotent themselves, for example by passing
the idempotence id as a request header that the receiver checks, or move them behind the
[transactional outbox](transactional-outbox.md).

## Natural idempotence

Some listeners are idempotent without help: setting a status to a fixed value, or an upsert keyed by the message's
business key. They do not need the annotation, and skipping it saves a write per message.
