# Error Handling for Messages

A message listener can fail for many reasons: a database that is briefly unreachable, a payload that does not match
what the code expects, a bug. Acme Platform distinguishes between failures that may go away on their own and those
that will not, and gives operators a place to look at failed messages and send them again.

## Temporary and permanent errors

A **temporary** error is expected to disappear if the same message is processed again later: a timeout, a lock
conflict, an unavailable downstream service. A **permanent** error will occur again on every attempt: a missing
mandatory field, an unknown reference, a violated business rule.

The listener signals the kind by the exception it throws:

```java
throw new TemporaryProcessingException("Pricing service unavailable", cause);
throw new PermanentProcessingException("Unknown permit " + id);
```

Exceptions of other types are treated as temporary, since retrying is the safer default. Map known exceptions with a
`ProcessingErrorClassifier` bean if a library throws something that is clearly permanent.

## Retries with backoff

A temporary error is retried in the listener container with an exponential backoff:

```yaml
acme:
  platform:
    messaging:
      error-handling:
        retry:
          initial-interval: 1s
          multiplier: 2.0
          max-interval: 1m
          max-attempts: 5
```

While the retries run, the partition is paused, so later messages of the same partition wait. Keep the total retry
time short; long outages are better handled by the error-handling service than by blocking the consumer.

A permanent error is not retried at all.

## The error-handling service

When the retries are used up, or immediately on a permanent error, the message is published to the topic
`errorhandling.failed-messages` together with the stack trace, the listener, the original topic, partition and
offset. The consumer then commits the offset and continues with the next message.

The **error-handling service** consumes this topic and stores each failure. Its web interface at
`https://errors.example.org` lets an operator:

- list failures by service, message type and time,
- open a failure with its payload and stack trace,
- **resend** the original message to the original topic, once the cause has been fixed,
- mark a failure as resolved without resending it.

Temporary failures are resent automatically on a schedule, at most `acme.platform.error-service.auto-resend.max` times
(default 3). Permanent failures wait for a person.

### Resending and duplicates

A resent message is a copy of the original with the header `acme-resend-count` incremented. The consumer may already
have partly processed it before the failure, so the listener must be safe to run twice - see
[Idempotent consumers](idempotency.md).

## Errors in batch listeners

In a batch listener, a failing record is reported with its index; the records before it are committed, the failing one
goes to the error-handling service, and the rest of the batch is delivered again.

## What not to do

- Do not catch and log an exception in the listener and return normally: the message is then lost without a trace.
- Do not throw a temporary error for invalid data. It blocks the partition for the whole backoff and ends in the
  error-handling service anyway.
