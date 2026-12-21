# Operations

This page shows how to operate a running instance: start indexing, read the status of the repositories and the
sources, add and remove repositories, and act on a failed run or discovery. It assumes an instance like the one of
[Getting started](getting-started.md).

Every call needs a bearer token. Reading needs the role `<system-name>_@contextrepositories_#read`, starting indexing or a
discovery `<system-name>_@contextrepositories_#index` (see [Security](security.md)). The examples use:

```bash
BASE=https://indexing.example.org/jeap-context-service   # the instance, with its context path
TOKEN=...                                                 # an access token with the roles above
```

## Index one repository

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" "$BASE/api/repositories/<id>/indexing"
```

The request answers at once; the run goes on in the background and reports through the status. The answer says what
became of the request:

| HTTP status | `submission`         | Meaning                                                                                                                                     |
|-------------|----------------------|---------------------------------------------------------------------------------------------------------------------------------------------|
| `202`       | `ACCEPTED`           | The run is queued or running                                                                                                                |
| `202`       | `ALREADY_QUEUED`     | A run of the repository already waits in the shared database queue; it indexes the latest commit when it starts, so it is not queued again |
| `409`       | `ALREADY_RUNNING`    | Another run - of this or another instance - holds the repository; try again after it                                                        |
| `404`       | `UNKNOWN_REPOSITORY` | The id is neither configured nor discovered; `GET /api/repositories` lists the known ids                                                    |
| `503`       | `BUSY`               | The instance is shutting down. Retry against an available instance |

A commit that is already indexed with the same configuration is only checked, not indexed again: the run ends with
`UP_TO_DATE`.

## Index all repositories

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" "$BASE/api/repositories/indexing"
```

This first discovers the repositories of the [sources](#check-the-sources), then queues a run for every known
repository, and answers `202` with the `submission` of each. A source that cannot be listed keeps its last listing;
its repositories are indexed all the same. The scheduled run does the same, see [The schedule](#the-schedule).

Each repository has one queue entry shared by all replicas. Scheduled and API runs can overlap.
Submissions return `ALREADY_QUEUED` or `ALREADY_RUNNING` for work another replica has accepted.
Workers renew their leases. A surviving worker can reclaim an expired lease after a crash. A replica that shuts down
waits briefly for its runs to stop and then releases their leases and its claim on a scheduled run whose discovery
has not ended, so that another replica takes them over at once. If discovery or submission throws an exception while
processing a scheduled tick, PostgreSQL delays its next attempt by one minute. Repeated failures double the delay up
to one hour. Other ticks and queued repository jobs remain eligible.

## Index everything again

Add `force=true` to either request:

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" "$BASE/api/repositories/indexing?force=true"
```

A forced run indexes the commit even if it is already indexed, and parses and embeds every file again instead of
taking unchanged files over from the previous revision. Use it to rebuild a suspect index.
The service detects changes to the model, its tokenizer, token limit, pooling or passage prefix, and to the
chunking configuration, and rebuilds affected revisions on the next run (see
[Switch the embedding model](#switch-the-embedding-model)). A custom embedding implementation can supply its
identity through `EmbeddingIdentity`.

A forced request for a repository whose run still waits in the queue makes that run a forced one (`ALREADY_QUEUED`).
One for a repository being indexed answers `ALREADY_RUNNING` and leaves the run as it is: request it again once the
run has ended.

## Read the status

```bash
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/repositories"        # all known repositories
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/repositories/<id>"   # one, with its files per language
```

Each repository has its `id`, its `corpus`, its `source` (`configured`, `github:<organisation>` or `bitbucket:<project key>`), the
`uri` and `branch` it is cloned from, and a `status` - absent if it was never indexed:

- `running`: whether a run holds the repository now;
- `lastRunOutcome`, `lastRunAt` and `lastError`: the last run, and why it failed if it did;
- `active`: the revision searches see - its branch, commit, `indexedAt`, files and chunks, the files reused from the
  previous revision, per chunking strategy, parser fallbacks, and the skipped files per reason.

A repository that is not known - never configured, or no longer configured or discovered - answers `404`, even while
its index is still in the database.

## Check the sources

```bash
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/sources"
```

For each configured GitHub organisation and Bitbucket project: when the listing in use was made (`listedAt`), the
last attempt of this instance (`lastAttemptAt`, `lastOutcome`, `lastError`), how many repositories it found and
included, how many were left out by pattern, as archived or as forks, and the repositories `skipped` with the reason.
Each instance reports its own attempts; the listing in use may have been made by another instance.

To discover the sources now, rather than at the next run over all repositories:

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" "$BASE/api/sources/discovery"
```

It answers when every source has been listed, with the same report. It indexes nothing: a newly discovered repository
is indexed by the next run over all repositories, or at once with [Index one repository](#index-one-repository).

## Add a repository or a source

There is no API that adds one: add it to the configuration of the instance (`jeap.context.repositories` or
`jeap.context.sources`, see [Configuration](configuration.md)) and deploy it.

- **A repository** is known from the startup on. Index it with [Index one repository](#index-one-repository), or let
  the next scheduled run do it.
- **A source** is discovered in the background after the startup; the service starts even if it cannot be reached.
  Check the result with `GET /api/sources`, then index all repositories, or wait for the next scheduled run.

If a discovered repository is `skipped` because its id is taken, give the source an `id-prefix` of its own or exclude
the stale copy with `exclude-repositories`.

## Remove a repository or a source

Remove its entry from the configuration, or exclude it with a pattern of its source, and deploy. A repository deleted,
archived or renamed in its source is gone the same way at the next discovery.

The repository disappears at once from the API and the MCP tools. Its index is deleted once it has been missing for
`jeap.context.indexing.removal-grace` (`15m` by default): the discovery at startup marks it as missing, and a
discovery the instance schedules for the end of the grace period deletes it. A run over all repositories or an
explicit discovery after the grace period deletes it as well. `0s` deletes during the discovery at startup - only for
instances whose replicas always run with the same configuration, since a replica with an older configuration would
delete the repositories of a newer one during a rolling deployment.

Nothing is deleted after a discovery in which a source failed, or while a source has never been listed. A source
whose listing is suddenly empty counts as failed: to empty a source on purpose, remove it from the configuration.
While a deletion is due and a source fails, the instance discovers again after one minute, then after two, four and
so on up to one hour, until every source is listed again.
`jeap.context.repositories.removed` counts the removals (see [Observability](observability.md)).

## Change a repository's id

The id is the key of the index. A configured repository with a new id, or a source with a new `id-prefix`, is
indexed again under the new ids - index it, or let the next run over all repositories do it -, and the old ids are
deleted after the grace period, as in [Remove a repository or a source](#remove-a-repository-or-a-source). Until then
both are in the database, but only the new ids are known.

## Change which files are indexed

A change of the include or exclude patterns, `max-file-size`, a limit or `chunk-size` takes effect on the next run of
each repository, without a new commit and without `force`: a revision records what it was indexed with, and a run
under a different configuration indexes the commit again. Files no longer included are dropped, newly included ones
are embedded, unchanged ones are taken over with their embeddings. To apply the change now rather than at the next
scheduled run, [index all repositories](#index-all-repositories). The same holds after an upgrade of the service
that changes chunking, classification or the term extraction.

## Switch the embedding model

For example to granite-embedding-107m-multilingual, so that German and English questions find content in both
languages ([Configuration](configuration.md#embedding-model) has its settings):

1. Unpack the model's artifact into an image layer of the instance
   ([jEAP Embedding Models: getting started](https://github.com/jeap-admin-ch/jeap-embedding-models/blob/main/docs/getting-started.md))
   and set the SHA-256 of its files in the configuration: the startup fails on other files.
2. Give the instance the memory the model needs outside the Java heap. A model of other dimensions than the database
   column fails the startup; it needs a schema change first.
3. Deploy. Queries are embedded with the new model at once; until a repository's next run they are compared with
   the vectors of the old one, so its semantic results are poor in the meantime. Keyword and exact matches are not
   affected.
4. [Index all repositories](#index-all-repositories) right after the deployment. No file is reused from a revision
   of the old model: the run takes as long as building the index from scratch, and the database holds the old and
   the new revision of a repository until the new one is published.
5. Follow the runs in the [status](#read-the-status).

## When a run fails

`lastRunOutcome` in the status, and the tag `outcome` of `jeap.context.runs`, say how the last run ended. Whatever
the outcome, the revision searched before stays active until a run publishes a new one.

| Outcome          | Meaning                                                              | What to do                                                                                                                   |
|------------------|----------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------|
| `INDEXED`        | A new revision is published                                          | -                                                                                                                            |
| `UP_TO_DATE`     | The commit was already indexed with the same configuration           | -                                                                                                                            |
| `EMPTY`          | The repository has no commit yet                                     | Nothing; it is tried again on the next run                                                                                   |
| `LIMIT_EXCEEDED` | The repository exceeds a limit; `lastError` names it                 | Exclude what need not be indexed (`exclude-patterns`), or raise the limit (`jeap.context.indexing.limits.*`), then index it |
| `FAILED`         | The clone, the embedding or the write failed; `lastError` says which | Fix the cause - URI, branch, credentials, network, database -, then index it                                                 |

A run also ends as `FAILED` when the instance shuts down during it, and the next run indexes the repository. If an
instance disappears without shutting down, its runs keep their repositories for `jeap.context.indexing.lease-timeout`
(2 hours by default): until then a request answers `ALREADY_RUNNING`.

The log line of every run gives the time of its phases, which tells a slow Git host from a slow database; see
[Observability](observability.md) for the meters and what to alarm on.

## When a discovery fails

`GET /api/sources` shows `lastOutcome` `FAILED` and the reason in `lastError`; `jeap.context.discovery` counts it
with `outcome="FAILED"`. The source keeps its last listing - new repositories are not found, none is removed - until a
discovery succeeds.

- An HTTP status such as `401`, `403` or `404`: the credentials of the source no longer have access, the token was
  revoked, the GitHub App is no longer installed on the organisation, or the project key is wrong.
- `The listing is empty, while the last one had N repositories`: usually the same - a revoked token or a removed
  installation answers with an empty list rather than an error. If the source has really been emptied, remove it from
  the configuration.
- An exhausted rate limit: a GitHub organisation listed without credentials is limited to 60 requests per hour and IP
  address. Discover it less often, or give it credentials.

Once the cause is fixed, call `POST /api/sources/discovery` to list the sources again.

## The schedule

By default every known repository is indexed every night at 23:17, Europe/Zurich time, preceded by a discovery of the
sources - the same as [Index all repositories](#index-all-repositories). Every instance triggers it; the lease lets
one of them index each repository. Change it with `jeap.context.indexing.schedule` and `schedule-zone`, or switch it
off with `schedule: "-"` and index through the API only (see [Configuration](configuration.md#indexing)).

## Related

- [Getting started](getting-started.md) - run an instance locally and index a first repository
- [Configuration](configuration.md) - repositories, sources, credentials, schedule, limits and grace period
- [Observability](observability.md) - the meters and log lines of runs and discoveries, and what to alarm on
- [Security](security.md) - the roles of the REST API
- [Architecture](architecture.md#repository-catalog) - how the catalog, discovery and removal work

## Upgrade from 2.0.0 to 3.0.0

3.0.0 takes the default model all-MiniLM-L6-v2 from its jEAP artifact instead of LangChain4j's jar. The files differ,
so every instance on the default model embeds all its content again once. An instance that switches to another
model with this upgrade embeds it only once: follow [Switch the embedding model](#switch-the-embedding-model) instead.

1. Remove the settings of the default model, if the instance has any: `jeap.context.embedding.model-sha256` and
   `jeap.context.embedding.tokenizer-sha256`, and the former locations `classpath:all-minilm-l6-v2.onnx` and
   `classpath:all-minilm-l6-v2-tokenizer.json`. With them, the startup fails.
2. Give the database the headroom for two revisions of each repository: it holds the old and the new revision of a
   repository until the new one is published.
3. Deploy, then [index all repositories](#index-all-repositories) right away. The run takes as long as building the
   index from scratch; until a repository is indexed again, its semantic results are poor. Keyword and exact matches
   are not affected.
4. Follow the runs in the [status](#read-the-status).

## Upgrade from 0.1.0 to 0.2.0

1. Keep repository and source settings unchanged while rolling out 0.2.0 to all replicas.
2. Confirm that all 0.1.0 workers have stopped. They can acknowledge jobs for unknown repositories without
   indexing them, remove unconfigured sources immediately and delete indexes with the old default grace of `0s`.
3. Apply repository and source changes in a separate rollout. Allow enough time for the rollout to finish
   within `jeap.context.indexing.removal-grace` (default `15m`). Check for an explicit `0s` override before starting.

## Upgrade an Indexing Service PoC instance

Before starting the Context Service against an existing PoC database, move the configuration from
`jeap.indexing.*` to `jeap.context.*`, including the complete repository and source lists. The first successful
discovery marks the entries missing from those lists, and they are removed after
`jeap.context.indexing.removal-grace` (`15m` by default). Set a longer grace period during the cutover if you need a
longer reconciliation window. Configure the new OAuth roles and stop the old workers
before starting the new service against the same database.

Flyway retains the checksums of the PoC migrations. The queue migration assigns existing repositories to the
`default` corpus until they are submitted with their configured corpus. The first indexing run with the new
embedding fingerprint rebuilds the affected revisions. Plan database headroom for the old and new revision
during that run.
