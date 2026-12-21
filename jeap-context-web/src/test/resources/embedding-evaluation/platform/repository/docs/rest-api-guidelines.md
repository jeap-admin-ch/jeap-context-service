# REST API Guidelines

Every service built on Acme Platform that offers an HTTP API follows the same conventions, so that a client familiar
with one API finds its way in another. The platform's web module enforces some of them; the others are checked in
reviews.

## Resource naming

- URLs name **resources**, written as plural nouns in kebab case: `/api/permits`, `/api/permit-types`.
- Verbs belong in the HTTP method, not in the path: `POST /api/permits` rather than `/api/createPermit`.
- Sub-resources express ownership: `/api/permits/{permitId}/attachments`.
- An action that does not map to creating, reading, updating or deleting becomes a sub-resource as well:
  `POST /api/permits/{permitId}/approval`.
- Identifiers in paths are opaque strings. Clients must not parse them.

JSON property names are written in camel case, timestamps as ISO 8601 in UTC, amounts as strings with a separate
currency field.

## Versioning

The major version is part of the path: `/api/v1/permits`. Within a major version, changes must not break existing
clients. Allowed without a new version:

- adding an endpoint,
- adding an optional request field or a response field,
- adding a value to an enumeration that clients are documented to tolerate.

Removing or renaming a field, changing its type or making an optional field mandatory requires a new major version.
The old version is kept until all known clients have moved; mark it with the response header
`Deprecation: true` and a `Sunset` date.

## Error responses

All errors use the problem details format with the media type `application/problem+json`:

```json
{
  "type": "https://errors.example.org/permit/validation",
  "title": "Request is invalid",
  "status": 400,
  "detail": "The end date lies before the start date.",
  "instance": "/api/v1/permits",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "violations": [
    { "field": "endDate", "message": "must not be before startDate" }
  ]
}
```

The platform's `ProblemExceptionHandler` produces this format for validation errors, authorization failures and
unexpected exceptions. For an unexpected exception it never returns the message or stack trace, only a generic title
and the trace id.

Use the status codes for what they mean: `400` for a malformed or invalid request, `404` when the resource does not
exist *or* the caller may not know that it exists, `409` for a conflict with the current state, `422` for a request
that is well-formed but violates a business rule.

## Pagination

Collections that can grow are always paginated. The client passes `page` (zero-based) and `size`; the default size is
20, the maximum 200:

```text
GET /api/v1/permits?page=2&size=50&sort=createdAt,desc
```

The response wraps the items with the paging information:

```json
{
  "content": [ ... ],
  "page": { "number": 2, "size": 50, "totalElements": 1234, "totalPages": 25 }
}
```

For very large or constantly changing collections, offer cursor pagination instead: the response contains a
`nextCursor` that the client passes back to get the following items. It avoids skipped or repeated items when entries
are inserted while a client pages through.

## Documentation

Every API publishes an OpenAPI description at `/api-docs`, generated from the code and annotated with descriptions of
each operation and field.

```yaml
acme:
  platform:
    web:
      openapi:
        title: Permit Service API
        enabled: true
```
