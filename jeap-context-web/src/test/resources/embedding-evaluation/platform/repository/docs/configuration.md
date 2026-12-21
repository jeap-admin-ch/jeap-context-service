# Configuration

A service built on Acme Platform reads its settings from outside the image: the same artifact runs on every stage,
and values can change without a new build. This document describes where configuration comes from, in which order the
sources override each other, how secrets are provided and how values are refreshed while the service runs.

## Sources and precedence

The platform adds two sources to Spring Boot's usual ones. From lowest to highest precedence:

1. `application.yml` inside the image - defaults that hold everywhere,
2. `application-<stage>.yml` inside the image - non-secret values per stage,
3. the **configuration service** - values maintained per service and stage outside the code,
4. the **secret store** - credentials and keys,
5. environment variables set by the deployment - for emergencies only.

A value from a higher source replaces the same key from a lower one. Keep the defaults in `application.yml` complete,
so that a missing entry in the configuration service does not leave a property unset.

## Configuration service

The configuration service holds YAML documents per service and stage in a Git repository that operations can change
without involving the development team. The service loads its document at startup:

```yaml
acme:
  platform:
    config:
      server-url: https://config.example.org
      application: permit-service
      fail-fast: true
```

With `fail-fast: true` (the default on `ref` and `prod`) a service that cannot reach the configuration service does not
start. Starting with defaults instead could, for example, point a production service at a test endpoint.

## Secrets from the secret store

Passwords, client secrets and API keys are kept in the secret store and are never committed, not even encrypted. The
service authenticates to the store with the identity of its workload - no bootstrap password is needed - and reads the
secrets under its own path:

```yaml
acme:
  platform:
    secrets:
      store-url: https://secrets.example.org
      path: services/permit-service
```

Each secret becomes a property with the same name. In configuration files, refer to it with a placeholder:

```yaml
spring:
  datasource:
    password: ${db-password}
```

Secrets are read once at startup. After a secret has been rotated in the store, restart the service; the secrets are
deliberately not refreshed at runtime, so that a half-rotated credential cannot leave replicas in different states.

## Refreshing values at runtime

Some values - limits, texts, timeouts of external calls - should be changeable without a restart. Bind them to a
properties class annotated with `@RefreshScope`:

```java
@RefreshScope
@ConfigurationProperties("permit.limits")
public record PermitLimits(int maxAttachments, Duration reviewDeadline) { }
```

When a document in the configuration service changes, the service publishes a refresh notification on the bus topic
`config-refresh`. Every replica reloads its configuration and rebinds the refreshable beans. Other beans keep the
values they were created with.

Not every setting can be refreshed safely. Connection pool sizes, ports or the broker address are read once while the
application starts; changing them at runtime has no effect. Mark such properties in their Javadoc.

## Validating configuration

Annotate properties classes with `@Validated` and constraints such as `@NotNull` or `@Positive`. A missing or invalid
value then stops the startup with a clear message instead of causing an error on the first request that needs it.

Print the effective configuration of a running replica, with secrets masked, through the management endpoint
`/actuator/configprops` using a token with the role `actuator_read`.
