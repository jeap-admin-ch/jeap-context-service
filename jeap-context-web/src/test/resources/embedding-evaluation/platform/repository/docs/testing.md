# Testing

Services that use Acme Platform depend on a database, a broker, an authorization server and several platform services.
The test support module `acme-platform-test` provides stand-ins for them, so that integration tests run on a developer
machine and in the pipeline without access to any shared environment.

## Adding the test support

```xml
<dependency>
    <groupId>org.example.platform</groupId>
    <artifactId>acme-platform-test</artifactId>
    <scope>test</scope>
</dependency>
```

The module brings JUnit 5, AssertJ, Testcontainers and the platform's own helpers. Annotate an integration test with
`@PlatformTest` instead of `@SpringBootTest`:

```java
@PlatformTest
class PermitApprovalIT {

    @Autowired
    TestTokens tokens;

    @Autowired
    WebTestClient web;

    @Test
    void approvesPermit() {
        web.post().uri("/api/v1/permits/{id}/approval", "P-1")
           .headers(h -> h.setBearerAuth(tokens.user().withRole("permit", "approve").issue()))
           .exchange()
           .expectStatus().isNoContent();
    }
}
```

`@PlatformTest` starts the application context once per set of configuration and shares it between test classes,
which keeps the test suite fast.

## Database

A PostgreSQL container is started on the first test and reused for the whole run. Migrations are applied as on a real
stage. Each test should leave the database as it found it, or work with data that does not interfere with other
tests - for example by using random ids.

## Tokens

`TestTokens` issues access tokens signed by a key pair generated for the test run, and the service under test is
configured to trust exactly this key. Tests can therefore exercise the real role checks instead of disabling
security. Create tokens with user roles, business-partner roles or as a client:

```java
tokens.partner("CHE-100.200.300").withRole("permit", "write").issue();
tokens.client("reporting-service").withRole("permit", "read").issue();
```

## Embedded broker

The test support starts an in-memory broker and points the producer and consumers at it. Topics are created on first
use. To check what a service has published, use the `PublishedMessages` recorder:

```java
await().untilAsserted(() ->
    assertThat(published.ofType(PermitApprovedEvent.class))
        .singleElement()
        .extracting(PermitApprovedEvent::permitId)
        .isEqualTo("P-1"));
```

Messages pass through the outbox as in production, so a test that forgets `@Transactional` around a send fails just as
the real service would. Use `await()` rather than `Thread.sleep`, since the relay runs asynchronously.

To feed a message to a listener, publish it with `TestProducer`; it adds the headers a real producer would set.

## Contract tests

A consumer of another team's REST API writes a contract test that records its expectations - request and response
shape - into a contract file. The provider runs all contracts from its consumers in its own build:

```yaml
acme:
  platform:
    test:
      contracts:
        publish-url: https://contracts.example.org/rest
        provider: permit-service
```

A change in the provider that breaks a consumer's contract then fails the provider's build, before the change is
deployed anywhere. Message contracts are checked by the contract service and do not need separate tests.

## Unit tests

Domain logic that does not depend on Spring should be tested with plain unit tests. They run in milliseconds and pin
down business rules far more precisely than an integration test through HTTP.
