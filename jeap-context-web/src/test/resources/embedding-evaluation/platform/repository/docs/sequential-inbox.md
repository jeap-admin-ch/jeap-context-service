# Sequential Inbox

Messages from different producers, or from different partitions of a topic, can arrive in any order. Some consumers
need them in a business order: a payment must not be booked before the invoice it pays has been created. The
sequential inbox holds a message back until the messages it depends on have been processed.

## Sequences

A **sequence** groups the messages that belong to the same business object and defines in which order their types
must be handled. Sequences are declared in a YAML file on the classpath, `inbox/sequences.yml`:

```yaml
sequences:
  - name: invoice-lifecycle
    retention-period: 14d
    context-id: "$.invoiceNumber"
    messages:
      - type: InvoiceCreatedEvent
      - type: PaymentReceivedEvent
        predecessors: [InvoiceCreatedEvent]
      - type: InvoiceClosedEvent
        predecessors: [PaymentReceivedEvent]
```

`context-id` is a JSON path into the payload that identifies the instance of the sequence - here the invoice number.
Two payments for different invoices never wait for each other.

## What happens when a message arrives

1. The inbox computes the context id and looks up the sequence instance, creating it on first contact.
2. If all predecessors of the message type have been processed in this instance, the message is handed to the
   listener immediately.
3. Otherwise it is **buffered**: stored in the table `buffered_message` with its type, context id and raw payload,
   and the broker offset is committed.

Committing the offset of a buffered message is safe because the message is now persisted in the service's own
database. The consumer can go on reading the partition instead of stalling on one early message.

## Release of buffered messages

After a message has been processed successfully, the inbox checks the buffer of the same sequence instance. Each
buffered message whose predecessors are now complete is released and processed in the same thread, which may in turn
release further messages. In the example, a buffered `InvoiceClosedEvent` is released right after the
`PaymentReceivedEvent` it waited for.

Releasing happens in a new transaction per message. If a released message fails, it stays in the buffer with the state
`FAILED` and is retried by the error handling, while the messages already released remain processed.

## Housekeeping

A sequence instance that never completes - because a predecessor was never sent - would keep its buffered messages
forever. Each sequence therefore has a `retention-period`. The housekeeping job removes instances, and their buffered
messages, that are older than the retention:

```yaml
acme:
  platform:
    inbox:
      housekeeping:
        cron: "0 30 2 * * *"
        batch-size: 500
```

Before a buffered message is removed, its type and context id are logged as a warning and counted in
`acme.inbox.expired.messages`. A rising count usually means a producer has stopped sending one of the message types.

## Monitoring

| Metric | Meaning |
|---|---|
| `acme.inbox.buffered.messages` | Messages currently waiting, per sequence |
| `acme.inbox.waiting.age` | Age of the oldest waiting message |
| `acme.inbox.expired.messages` | Messages removed unprocessed by housekeeping |

A message that waits for hours is not an error by itself, but a steadily growing buffer is.
