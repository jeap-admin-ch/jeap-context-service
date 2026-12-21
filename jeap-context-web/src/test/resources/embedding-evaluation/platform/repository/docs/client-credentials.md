# Calling Other Services

When one service calls the REST API of another, it has to authenticate itself. Acme Platform supports two ways: the
calling service obtains a token of its own with the OAuth2 client credentials grant, or it forwards the token of the
user on whose behalf it acts. This document describes both and when to use which.

## Machine-to-machine calls with client credentials

A service that acts on its own account - a nightly import, a reaction to an event, a background synchronisation - has
no user token at hand. It registers as a client at the authorization server and requests a token with its client id
and client secret:

```yaml
acme:
  platform:
    rest-client:
      clients:
        pricing:
          base-url: https://pricing.example.org
          grant: client-credentials
          client-id: permit-service
          client-secret: ${PRICING_CLIENT_SECRET}
          token-uri: https://auth.example.org/realms/acme/token
          scope: pricing
```

The platform creates a `RestClient` bean named after the entry (`pricingRestClient`) that attaches a bearer token to
every outgoing request. The roles of that token are those granted to the client itself, never those of a person.

### Token cache

Requesting a new token for each call would put needless load on the authorization server and add latency. The client
keeps the token in memory and reuses it until shortly before it expires. The margin is configured with
`acme.platform.rest-client.token-refresh-margin` (default 30 seconds). When the target answers `401`, the client
discards the cached token, fetches a new one and repeats the call once.

Each replica keeps its own cache; tokens are never written to a database or shared between instances.

## Forwarding the caller's token

When a service handles a user request and needs data from another service to answer it, the downstream service should
usually decide on the basis of the same person's roles. In this case configure the client with the grant
`propagate`:

```yaml
acme:
  platform:
    rest-client:
      clients:
        address:
          base-url: https://address.example.org
          grant: propagate
```

The client copies the `Authorization` header of the incoming request to the outgoing one. Outside of a request - in
a scheduled job or a message listener - there is nothing to forward, and the call fails with an
`IllegalStateException` instead of silently going out without credentials.

### Choosing between the two

| Situation | Grant |
|---|---|
| The downstream service must check the person's roles | `propagate` |
| The call happens without a user, e.g. in a job or a listener | `client-credentials` |
| The downstream data must not depend on the person's permissions | `client-credentials` |

## Timeouts and retries

Every client has a connect timeout of 2 seconds and a read timeout of 10 seconds unless configured otherwise. Calls
are not retried automatically: a retry of a non-idempotent request such as `POST` can create the same thing twice.
Enable retries per client with `retry.enabled: true` only for idempotent operations.

## Secrets

The client secret is never written into a configuration file. Reference it as a placeholder and let the secret store
provide it at startup, as described in [Configuration](configuration.md).
