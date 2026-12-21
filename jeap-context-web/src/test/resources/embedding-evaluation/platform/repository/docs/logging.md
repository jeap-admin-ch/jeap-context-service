# Logging

Log lines are read by machines first and by people second: a log aggregation system collects them from all replicas,
indexes them and lets you search across services. Acme Platform therefore writes logs as structured JSON, enriches
each line with the context needed to correlate it, and keeps sensitive data out.

## Structured JSON output

On every stage except `local`, the platform switches the console output to one JSON object per line:

```json
{"@timestamp":"2026-03-14T09:26:53.589Z","level":"WARN","logger":"org.example.permit.PricingClient",
 "message":"Pricing service slow, took 4200 ms","traceId":"4bf92f3577b34da6a3ce929d0e0e4736",
 "spanId":"00f067aa0ba902b7","service":"permit-service","thread":"http-nio-8443-exec-3"}
```

Nothing is written to files inside the container; the platform collects standard output. On the `local` profile the
familiar single-line text format is kept for readability.

Write messages for the reader who does not know the code. "Pricing service slow, took 4200 ms" is useful; "step 3
done" is not. Pass values as arguments, not by string concatenation, so that the formatting only happens when the
line is actually written:

```java
log.info("Permit {} approved by partner {}", permitId, partnerId);
```

## Correlating log lines

Each line carries the `traceId` and `spanId` of the current trace. Searching the log system for one trace id returns
the lines of every service that took part in the request, in order. The same id is returned to the caller in the
response header `X-Trace-Id`, so a user reporting a problem can quote it.

Message listeners continue the trace of the producer, so lines written while processing a message share the id of the
request that caused it.

Add your own context to all lines of a unit of work with the mapped diagnostic context:

```java
try (var ignored = MDC.putCloseable("permitId", permitId.toString())) {
    process(permit);
}
```

Every MDC entry becomes a field of the JSON object.

## Log levels

The default level is `INFO` for the service's own packages and `WARN` for libraries. Use the levels consistently:

| Level | For |
|---|---|
| `ERROR` | Something failed and needs attention; it should be rare enough to alert on |
| `WARN` | Something unexpected that the service handled |
| `INFO` | Important business or lifecycle steps |
| `DEBUG` | Details for diagnosis, off by default |

### Changing a level at runtime

To investigate a problem without a redeployment, change the level of a logger through the management endpoint:

```bash
curl -X POST https://permit-service.apps.example.ch:9090/actuator/loggers/org.example.permit \
     -H 'Content-Type: application/json' -d '{"configuredLevel":"DEBUG"}'
```

The change applies to the one replica that received the call and is lost on restart. The platform resets it
automatically after `acme.platform.logging.runtime-level-ttl` (default one hour), so a forgotten `DEBUG` does not flood
the log system.

## No personal data in logs

Logs are kept for 30 days, are visible to everyone in the operations team and are not covered by the data protection
measures of the business data. Therefore:

- never log names, addresses, dates of birth, identity numbers, e-mail addresses or free text entered by users,
- never log tokens, passwords or request bodies,
- log technical ids (`permitId`, `partnerId`) instead, which can be resolved by those authorised to do so.

The JSON encoder masks values of fields named `password`, `token`, `authorization` and `secret` as a safety net, but
the rule above is what protects the data.
