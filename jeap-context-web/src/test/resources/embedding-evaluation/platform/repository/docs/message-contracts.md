# Message Contracts

Services that exchange messages over the broker depend on each other as much as services that call each other's REST
APIs - only the dependency is less visible. Acme Platform makes it explicit: every message type has a registered
schema, and every producer and consumer declares a contract for the types it uses.

## Message types

A message type has a name, a version and an Avro schema. Events are named in the past tense after what happened
(`PermitApprovedEvent`), commands in the imperative after what should happen (`SendReminderCommand`). The schema is
maintained in the shared **message type registry**, a Git repository with one directory per type:

```text
types/
  PermitApprovedEvent/
    PermitApprovedEvent.json      # owner, description, topic, compatibility mode
    PermitApprovedEvent_v1.avdl
    PermitApprovedEvent_v2.avdl
```

The owning team is the only one that changes a type. Other teams propose changes through a pull request that the owner
reviews.

At build time, the Maven plugin `acme-message-types-maven-plugin` generates Java classes for the types a service
declares as dependencies, so producers and consumers compile against the same definition.

## Contracts

A contract states that a given service produces or consumes a given type in a given version on a given topic. It is
declared with an annotation on the application class:

```java
@MessageContract(role = PRODUCER, type = "PermitApprovedEvent", version = "2", topic = "permit-events")
@MessageContract(role = CONSUMER, type = "InvoicePaidEvent", version = "1", topic = "invoice-events")
@SpringBootApplication
public class PermitServiceApplication { }
```

During the build, the contracts are uploaded to the contract service at `https://contracts.example.org`. Before a
deployment, the pipeline asks it whether every consumer of the stage is still served by a compatible producer. A
deployment that would leave a consumer without a compatible producer is stopped.

At runtime, the producer refuses to send a type it has no contract for, which catches copy-and-paste mistakes early.

## Schema registry

Messages carry only the id of their schema, not the schema itself. The producer registers the schema in the schema
registry on first use; the consumer fetches it by id to deserialise.

```yaml
acme:
  platform:
    messaging:
      schema-registry:
        url: https://schemas.example.org
        auto-register: true
```

Disable `auto-register` on production stages: there, schemas are registered by the pipeline, never by a running
service.

## Evolving a message type

Each type declares a compatibility mode in its descriptor. The default is `BACKWARD`: a consumer using the new version
must be able to read messages written with the previous one.

Allowed under `BACKWARD`:

- adding a field **with a default value**,
- removing a field,
- adding a value at the end of an enum that has a default symbol.

Not allowed:

- adding a field without a default,
- renaming a field (it counts as remove plus add without default),
- changing a field's type, except widening `int` to `long`.

When a change cannot be made compatibly, create a new major version as a new type version and let the producer publish
both for a transition period. Remove the old version only once the contract service shows no consumer left for it.

## Naming topics

Topics are named after the owning domain and the kind of messages (`permit-events`, `reminder-commands`). Several
event types of the same aggregate share one topic so that their relative order on a partition is preserved.
