# Role Concept

Acme Platform protects every service endpoint with roles carried in the access token. This document explains which
kinds of roles exist, how a role name is built, and how a service makes sure that a token really comes from the
authorization server before it trusts any of the roles in it.

## Two kinds of roles

### User roles

A user role is granted to a person directly and applies wherever that person works. An administrator assigns it in
the identity management, and it appears in the token claim `userroles` as a plain list:

```json
"userroles": ["permit_read", "permit_approve"]
```

### Business-partner roles

A business-partner role is granted to a person only **for a partner organisation**, for example a company the person
represents. The same person may hold `permit_write` for one partner and nothing for another. The token carries these
roles grouped by the partner's identification number in the claim `bproles`:

```json
"bproles": {
  "CHE-100.200.300": ["permit_write"],
  "CHE-400.500.600": ["permit_read"]
}
```

A check against a business-partner role always needs the partner the request is about. The platform never merges the
two lists: holding `permit_write` for one partner does not allow writing data of any other partner.

## Semantic role names

A role name is composed of a **resource** and an **operation**, separated by an underscore: `permit_read`,
`invoice_cancel`, `document_archive`. The resource is a noun of the service's domain, the operation a verb. A service
declares the roles it checks with the annotation provided by `acme-platform-security`:

```java
@PreAuthorize("hasRole('permit', 'approve')")
public void approve(PermitId id) { ... }

@PreAuthorize("hasBusinessPartnerRole('permit', 'write', #partnerId)")
public void update(String partnerId, PermitChange change) { ... }
```

Name roles after what they allow, never after a group of people. A role such as `clerk` says nothing about what it
permits and tends to grow until it allows everything.

## Signed access tokens

The authorization server issues access tokens as JSON Web Tokens and **signs** each one with a private key that only
it holds. The signature covers the header and all claims, roles included. Any change to a claim invalidates it.

### How a service verifies a token

1. The service reads the issuer's public keys from its JWKS endpoint, configured in
   `acme.platform.security.jwks-uri`.
2. It takes the key id (`kid`) from the token header and selects the matching public key.
3. It checks the signature, then the issuer, the audience and the expiry.

Only after all four checks pass are the roles evaluated.

```yaml
acme:
  platform:
    security:
      issuer: https://auth.example.org/realms/acme
      jwks-uri: https://auth.example.org/realms/acme/keys
      audience: permit-service
```

### Key rotation

The authorization server rotates its signing key regularly. It publishes the new public key in the key set before it
starts signing with it, and keeps the old key published until the last token signed with it has expired. The
verifier caches the key set and reloads it when it meets an unknown `kid`, so a rotation needs no restart.

### Rejected tokens

A token is rejected with `401 Unauthorized` when it is unsigned (`alg: none`), signed with a symmetric key, signed by
a key that is not in the issuer's key set, or issued by an issuer other than the configured one. Accepting such a
token would let anybody write their own roles into it.
