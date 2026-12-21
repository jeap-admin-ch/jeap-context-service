# Acme Platform

Acme Platform is a set of Java libraries and Spring Boot starters for building microservices that run on a shared
container platform. It bundles the cross-cutting concerns every service needs - security, messaging, persistence,
operations - so that a team can concentrate on its own domain instead of wiring the same infrastructure again.

All code lives below the Java package `org.example.platform`, and every module is configured through properties under
the prefix `acme.platform.*`. A service adds the starter it needs as a Maven dependency; the starter contributes its
beans through Spring Boot auto-configuration and steps back where the service defines its own.

## Modules

| Module | Purpose |
|---|---|
| `acme-platform-security` | Resource server support, role checks, service-to-service calls, TLS |
| `acme-platform-messaging` | Message types and contracts, outbox, inbox, idempotent consumers, error handling |
| `acme-platform-persistence` | Database migrations, encryption of stored values, audit log |
| `acme-platform-operations` | Metrics, tracing, logging, health probes, scheduling, caching, feature flags |
| `acme-platform-archive` | Long-term archive for business documents |
| `acme-platform-test` | Test support: embedded broker, token factory, contract test helpers |

## Documentation

Security

- [Role concept and token verification](docs/role-concept.md)
- [Calling other services](docs/client-credentials.md)
- [TLS and truststores](docs/tls.md)

Messaging

- [Transactional outbox](docs/transactional-outbox.md)
- [Sequential inbox](docs/sequential-inbox.md)
- [Error handling for messages](docs/error-handling.md)
- [Message contracts](docs/message-contracts.md)
- [Idempotent consumers](docs/idempotency.md)

Persistence and data protection

- [Audit log](docs/audit-log.md)
- [Encryption](docs/encryption.md)
- [Database migrations](docs/database-migrations.md)
- [Document archive](docs/document-archive.md)

Operations

- [Observability](docs/observability.md)
- [Logging](docs/logging.md)
- [Health checks](docs/health-checks.md)
- [Deployment](docs/deployment.md)
- [Configuration](docs/configuration.md)
- [Scheduling](docs/scheduling.md)
- [Caching](docs/caching.md)
- [Feature flags](docs/feature-flags.md)

API design and testing

- [REST API guidelines](docs/rest-api-guidelines.md)
- [Testing](docs/testing.md)

## Getting started

Add the parent and the starters you need:

```xml
<parent>
    <groupId>org.example.platform</groupId>
    <artifactId>acme-platform-parent</artifactId>
    <version>4.2.0</version>
</parent>

<dependencies>
    <dependency>
        <groupId>org.example.platform</groupId>
        <artifactId>acme-platform-security</artifactId>
    </dependency>
    <dependency>
        <groupId>org.example.platform</groupId>
        <artifactId>acme-platform-messaging</artifactId>
    </dependency>
</dependencies>
```

A sample configuration with all commonly used properties is in `src/main/resources/application.yml`; the profile
`local` in `application-local.yml` points a service at the containers of a developer machine.

## Versioning

The platform follows semantic versioning. A minor release adds features and never removes a property; a major release
lists its breaking changes and the migration steps in the release notes.
