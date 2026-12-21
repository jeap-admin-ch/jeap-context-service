# Database Migrations

Each service owns its database schema and changes it with versioned migration scripts run by Flyway at startup. This
document describes how migrations are organised and how to change a schema while old and new versions of the service
run side by side during a rolling deployment.

## Migration scripts

Scripts live in `src/main/resources/db/migration` and follow Flyway's naming scheme:

```text
db/migration/
  V1__create_permit.sql
  V2__add_permit_status.sql
  V3__create_outbox.sql
```

Rules:

- A script that has been applied on any shared stage is never edited. Flyway stores a checksum of every applied script
  and refuses to start if it has changed. Fix a mistake with a new script.
- Version numbers are increasing integers. Two branches that both add `V7` will clash; agree on the number before
  merging, or rename the later one.
- Keep each script small and focused on one change.

The platform's own tables (outbox, inbox, deduplication, audit) come with their own scripts in a separate location,
`classpath:db/platform`, and a separate history table, so their numbers never collide with the service's.

```yaml
acme:
  platform:
    db-migration:
      enabled: true
      validate-on-startup: true
      lock-timeout: 30s
```

Replicas starting at the same time wait for each other: Flyway takes a database lock, and the replicas that do not
get it within `lock-timeout` fail their startup and are restarted.

## Changes that survive a rolling deployment

During a rolling deployment the new version migrates the schema while replicas of the old version are still serving
requests against it. Every migration must therefore be **backward compatible**: the old code must keep working on the
new schema.

Safe in a single step:

- adding a table,
- adding a nullable column or a column with a default,
- adding an index (use `CREATE INDEX CONCURRENTLY` on large tables).

Not safe in a single step:

- renaming or dropping a column or a table,
- making a column `NOT NULL`,
- changing a column's type.

## Expand and contract

Unsafe changes are split over several releases. To rename `permit.holder` to `permit.applicant`:

1. **Expand** (release 1): add the column `applicant`. The code writes both columns and reads `holder`. A migration
   copies the existing values.
2. **Switch** (release 2): the code reads `applicant` and still writes both.
3. **Contract** (release 3): the code no longer touches `holder`; a migration drops it.

Each release can be rolled out, and rolled back, while the previous one runs. The contract step is only applied once
no replica of release 2 is left.

## Long-running migrations

A migration that updates millions of rows holds locks and blocks the startup of every replica. Move large data
changes out of Flyway into a job that works in batches, and keep the schema migration itself quick. Flyway's
`statement-timeout` (default 5 minutes) stops a migration that runs away.

## Testing migrations

The test support starts a PostgreSQL container and applies all scripts, so every integration test runs on the real
schema. Add a test with data from the previous version for any migration that transforms existing rows.
