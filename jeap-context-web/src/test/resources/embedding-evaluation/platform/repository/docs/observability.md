# Observability

When a service misbehaves in production, three kinds of signals help to find out why: metrics show *that* something is
wrong, traces show *where* a request spends its time, and logs show *what* happened in detail. This document covers
metrics and tracing; logs are described in [Logging](logging.md).

## Metrics

Acme Platform uses Micrometer and exposes all meters in the Prometheus format on the management port:

```text
GET :9090/actuator/prometheus
```

The platform's monitoring scrapes this endpoint every 30 seconds. Every meter is tagged with `service`, `version` and
`stage`, so dashboards can compare versions during a rollout.

### Built-in meters

Besides the JVM, HTTP server and connection pool meters of Spring Boot, the platform modules contribute their own:

| Meter | Module |
|---|---|
| `acme.outbox.oldest.pending.age` | Outbox |
| `acme.inbox.buffered.messages` | Sequential inbox |
| `acme.idempotency.duplicates` | Idempotent consumers |
| `acme.tls.certificate.expiry` | TLS |
| `acme.scheduling.job.duration` | Scheduling |

### Custom metrics

Count business events with a `Counter`, measure durations with a `Timer`, and expose current values with a `Gauge`:

```java
Counter.builder("permit.approvals").tag("type", type.name()).register(registry).increment();
```

Keep the number of distinct tag values small. A tag holding a user id or an order number creates a time series per
value and can bring down the monitoring.

## Distributed tracing

Every incoming request starts a trace, or continues the one passed in the `traceparent` header. The platform propagates
the trace context on outgoing REST calls and in message headers, so that a request can be followed across services and
through the broker.

```yaml
acme:
  platform:
    tracing:
      enabled: true
      sampling-probability: 0.1
      exporter:
        endpoint: https://otel-collector.example.org:4318
```

Spans are exported with OpenTelemetry. Sampling keeps one trace in ten by default; errors are always kept, whatever the
sampling decision.

Add spans for steps that matter to the diagnosis, not for every method:

```java
@Observed(name = "permit.pricing")
public Price calculate(Permit permit) { ... }
```

## What to alert on

Alerts wake people up, so they should fire for symptoms that affect users and require action. Recommended alerts for
every service:

| Condition | Why |
|---|---|
| Error rate of HTTP responses with status 5xx above 2 % for 5 minutes | Users see failures |
| 95th percentile of response time above the agreed limit for 10 minutes | Users wait |
| Outbox oldest pending age above 5 minutes | Messages are not leaving the service |
| Consumer lag growing for 15 minutes | Messages are not being processed |
| Certificate expiry below 14 days | Renewal failed |

Do not alert on CPU or memory usage alone; high usage without user impact is a capacity topic for the dashboards, not
a reason to page someone at night.

## Dashboards

The platform publishes a standard dashboard per service with the RED signals - rate, errors, duration - for HTTP and
messaging, and the platform meters above. Teams add their business meters to a dashboard of their own.
