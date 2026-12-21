# Health Checks

The container platform asks every replica of a service, at regular intervals, whether it is alive and whether it can
take traffic. The answers decide whether the replica is restarted and whether the load balancer sends requests to it.
Acme Platform configures these probes for each service; this document explains what they report and why.

## Three probes

| Probe | Question | Consequence of a failure |
|---|---|---|
| Startup | Has the service finished starting? | Other probes wait; restart after the startup limit |
| Liveness | Is the process still able to work at all? | The container is restarted |
| Readiness | Should this replica receive requests now? | Removed from the load balancer, not restarted |

The probes are served on the management port:

```text
GET :9090/actuator/health/liveness
GET :9090/actuator/health/readiness
```

## Liveness

Liveness answers only for the process itself. It fails when the service is in a state it cannot leave by itself,
for example after an `OutOfMemoryError` or when the application context failed to refresh.

Liveness deliberately does **not** include the database, the broker or any other dependency. If it did, a short
database outage would make every replica of every service fail its liveness probe at the same moment, and the
platform would restart all of them - turning a brief disruption into a long one.

## Readiness

Readiness tells whether a replica can serve requests right now. A replica is **not ready** when:

- it is still warming up (caches loading, first schema validation running),
- the database connection pool cannot obtain a connection,
- it is shutting down and draining requests,
- a component has explicitly reported itself not ready.

```yaml
acme:
  platform:
    health:
      readiness:
        include: [db, broker, migrations]
        db-timeout: 2s
```

A replica that is not ready keeps running and keeps consuming messages; it only stops receiving HTTP traffic. When the
condition clears, it becomes ready again without a restart.

A component can contribute to readiness by publishing an availability change:

```java
AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
```

Do not add downstream REST services to readiness. If a service you call is down, answer the affected requests with an
error; taking yourself out of the load balancer helps nobody.

## Startup probe

Some services take long to start - many migrations, a large cache to load. Without a startup probe, the liveness
probe would fail during that time and the platform would restart the container before it ever finished. The startup
probe gives the service a separate, longer window:

```yaml
probes:
  startup:
    period: 5s
    failure-threshold: 60    # up to 5 minutes
  liveness:
    period: 10s
    failure-threshold: 3
  readiness:
    period: 5s
    failure-threshold: 2
```

Only once the startup probe has succeeded does the platform start checking liveness and readiness.

## Reading a probe failure

The probe endpoints return only `UP` or `DOWN` to keep them cheap. For the details, call `/actuator/health` with a
token holding the role `actuator_read`; it lists every contributor and why it is down.
