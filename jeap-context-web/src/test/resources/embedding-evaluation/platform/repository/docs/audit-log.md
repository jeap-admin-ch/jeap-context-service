# Audit Log

Some actions must be traceable long after they happened: who approved a permit, who changed a bank account, who
looked at a confidential file. The application log is not suited for this - it is verbose, rotated after a few weeks
and may be changed by a configuration switch. Acme Platform provides a separate audit log for business-relevant
actions.

## What is an audit event

An audit event records one action that matters to the business or to a later investigation. It always contains:

| Field | Content |
|---|---|
| `timestamp` | When the action took place, in UTC |
| `actor` | Who acted: the user's subject id, or the client id of a service |
| `onBehalfOf` | The business partner the actor acted for, if any |
| `action` | A verb such as `APPROVE`, `UPDATE`, `VIEW`, `EXPORT` |
| `object` | Type and id of the business object |
| `outcome` | `SUCCESS` or `DENIED` |
| `details` | A small map of additional values chosen by the service |

The actor, the partner and the timestamp are taken from the security context and the clock automatically; the service
only names the action and the object.

## Recording events

The simplest way is the annotation:

```java
@Audited(action = "APPROVE", objectType = "Permit", objectId = "#id")
public void approve(PermitId id) { ... }
```

For cases where the details are only known inside the method, use the `AuditLog` bean:

```java
auditLog.record(AuditEvent.of("UPDATE", "BankAccount", account.id())
        .detail("field", "iban"));
```

Denied access is recorded as well: when a role check fails on an audited method, an event with outcome `DENIED` is
written before the exception propagates.

## What must not be recorded

The audit log answers *who did what to which object*, not *what the data looked like*. Do not put payloads, document
contents, passwords or personal data beyond the actor's id into `details`. Record that a field changed, not its old and
new value. If the previous value is needed, keep it in the service's own history table, which is subject to the
service's own data protection rules.

## Storage and delivery

Events are written into the table `audit_event` in the same transaction as the action. An action that is rolled back
therefore leaves no audit trace, and an action that is committed always has one. A forwarder publishes the events to
the central audit store and marks them as delivered:

```yaml
acme:
  platform:
    audit:
      enabled: true
      forward:
        topic: audit-events
        batch-size: 200
      local-retention: 14d
```

Delivered events are deleted from the local table after `local-retention`.

## Retention in the central store

The central audit store keeps events for ten years by default. A service may request a longer period for specific
object types in its onboarding; a shorter one is not possible. Events cannot be changed or deleted individually,
not even by administrators. Access to the store's search interface is restricted to persons with the role
`audit_read` and every search is itself recorded.

## Audit or log?

Use the audit log when the question "who did this?" may be asked by someone outside the team - a supervisor, an
auditor, a court. For technical diagnostics use the regular logs described in [Logging](logging.md).
