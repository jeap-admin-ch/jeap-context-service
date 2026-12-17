# Observability

Besides the meters of the jEAP MCP starter (`jeap.mcp.tool.calls`, `jeap.mcp.tool.result.size`) and of Spring Boot,
the service measures indexing, discovery and search. The repository id is a tag; it comes from the configuration or
from the configured sources, so its values are bounded.

| Meter                                  | Type         | Tags                                        | What it measures                                                                                                                                                    |
|----------------------------------------|--------------|---------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `jeap.context.runs`                   | timer        | `repository`, `corpus`, `outcome`                     | Every indexing run of one repository and its duration: clone, chunking, embedding, publication                                                                      |
| `jeap.context.runs.phase`             | timer        | `repository`, `corpus`, `phase`                       | Where the time of a run went, per phase it reached (see below)                                                                                                      |
| `jeap.context.runs.all`               | timer        | `trigger` (`schedule`, `api`)               | A run over all repositories, from the start of the first to the end of the last                                                                                     |
| `jeap.context.files`                  | counter      | `repository`, `corpus`, `result`                      | Files of published runs: `indexed`, of which `reused` and `parser_fallback`, or the skip reason                                                                     |
| `jeap.context.embedding`              | timer        | `repository`, `corpus`                      | Each call of the embedding model while indexing                                                                                                                     |
| `jeap.context.embedding.chunks`       | counter      | `repository`, `corpus`                      | Chunks embedded - with the timer above, the embedding throughput                                                                                                    |
| `jeap.context.search`                 | timer        | `phase` (see below)                         | Where the time of a search goes                                                                                                                                     |
| `jeap.context.search.results`         | distribution | -                                           | Results returned per search                                                                                                                                         |
| `jeap.context.discovery`              | timer        | `source`, `outcome` (`SUCCEEDED`, `FAILED`) | Every listing of a source (`github:<organisation>`, `bitbucket:<project key>`) and how long it took; an empty listing of a source that had repositories is `FAILED` |
| `jeap.context.discovery.repositories` | gauge        | `source`                                    | Repositories the local catalog includes from the source, updated on discovery and refresh from PostgreSQL                                                                   |
| `jeap.context.repositories.removed`   | counter      | -                                           | Repositories removed from the index after being neither configured nor discovered for the grace period                                                              |

`outcome` is `INDEXED`, `UP_TO_DATE`, `EMPTY` (the repository has no commit yet - nothing to index, no failure),
`FAILED` or `LIMIT_EXCEEDED`. A run that finds the repository held by another run ends at once and is not recorded.

The skip reasons of `jeap.context.files` (`result`) are `excluded` (an exclude pattern, or below `.git`),
`not_included` (no include pattern), `binary`, `oversize`, `not_utf8` and `not_a_file` (a symbolic link or submodule).
A rising `not_included` after a configuration change is expected; `indexed` dropping to near zero is not - the include
list is probably wrong.

## Run durations

`jeap.context.runs` times one repository from taking its lease to releasing it - cloning, chunking, embedding and
publishing; the time a run waits in the database queue is not part of it. `UP_TO_DATE` runs are short (a fetch
and a comparison), so look at `INDEXED` for the cost of indexing a repository.

`jeap.context.runs.all` times a run over all known repositories: the scheduled run (`trigger="schedule"`) and
`POST /api/repositories/indexing` (`trigger="api"`). It starts when the first repository's run starts - after the
discovery of the sources that precedes it, which `jeap.context.discovery` times - and ends when the last one ends,
however many run at the same time (`concurrency`); it is recorded once all of them have ended, whatever their
outcome. Nothing is recorded when no repository was accepted (all already queued or running). A
run over all waits only for the runs it queued itself: the repositories it skipped because an earlier submission had
queued them already are part of that submission, and of its duration if it was a run over all as well. The worker acknowledging the final repository records the duration of the whole batch.

## Run phases

The log line of a run ends with the time of its phases, and `jeap.context.runs.phase` records them per repository:

```
Indexed repository jeap-crypto at 3f2a...: 412 files (398 reused, 0 parser fallbacks), 2310 chunks (0 with recomputed
terms), skipped {not_included=57} in 42628 ms (clone 0.9 s, read 1.2 s, embed 1.3 s, write 0.4 s, copy 37.8 s,
terms 0.0 s, publish 1.1 s)
```

| Phase     | What it measures                                                                         |
|-----------|------------------------------------------------------------------------------------------|
| `clone`   | Opening the snapshot: the shallow clone of the branch                                    |
| `read`    | Loading and decoding new or changed files, chunking them and extracting their symbols    |
| `embed`   | The calls of the embedding model                                                         |
| `write`   | Inserting new files, their chunks (with their terms) and their symbols                   |
| `copy`    | Copying unchanged files from the active revision, with their chunks and symbols          |
| `terms`   | Recomputing the identifier terms of copied chunks, after a change of the term extraction |
| `publish` | Switching to the new revision and deleting the old ones                                  |

The phases leave out the walk over the Git tree and a few bookkeeping queries, so together they take somewhat less
than the run. `in N ms` counts from the creation of the new revision, after the clone. A run that is up to date logs
only its `clone` (`Repository X is up to date at <sha> (clone 0.9 s)`), and a failed run the phases it reached.

Reading them: `read`, `embed` and the CPU of the task go together - the work of the instance itself. A slow `copy`,
`write`, `terms` or `publish` with low task CPU points at the database (its CPU, I/O or the vector index being
maintained), a slow `clone` at the Git host or the network.

## Phases of a search

`jeap.context.search` splits a search into `embedding` (the query's vector), `semantic` (the vector search, and when
the query names a repository, the same search restricted to it) and `lexical` (the lookup of the terms' frequencies,
the keyword search - again also restricted to a repository the query names -, and the files the query names with the
chunks mentioning its identifiers). When the search left test code out, `tests_hint` is the time it took to count the
test chunks matching the query (the keyword search and the exact match once more, over test code only); a search that
included test code records no `tests_hint`.

The term frequencies the keyword search uses are counted in the background after a publish; each count logs
`Counted the term frequencies of the active chunks in N ms` (`TermStatistics`), or a warning if it failed - searches
then use the previous counts. The publishes of a run over all repositories are counted once, after it has ended.
A search that could not correct a misspelled word because `pg_trgm` or its index is missing or the lookup failed logs
a warning (`TypoCorrection`, at most once a minute); the corrections themselves are logged at `DEBUG`.

## Discovery

Every discovery logs per source `Discovered N repositories of github:<organisation>` (or `bitbucket:<project key>`),
or a warning `Discovering the repositories of ... failed, its last listing stays in use: <reason>` - the reason names
the HTTP status, the page and, for a public GitHub listing, an exhausted rate limit, or
`The listing is empty, while the last one had N repositories`. A repository left out because its id is taken is
logged as a warning on every discovery (`Repository X of github:... is left out: the id is taken by ...`); a
Bitbucket repository that cannot be cloned - not Git, not `AVAILABLE`, no HTTP clone link - at `INFO`
(`Repository X of bitbucket:... is left out: its state is OFFLINE, not AVAILABLE`). A
repository no longer known is logged when it is first missed and each discovery after, with the time it was first
missed, and once more when it is removed (`Removed repository X from the index: ...`, with the rows deleted).
`GET /api/sources` shows per source the last discovery of the instance, when the listing in use was made, and what
became of the repositories it lists.

## What to alarm on

- `jeap.context.runs{outcome="FAILED"}` or `{outcome="LIMIT_EXCEEDED"}` increasing: a repository is no longer
  updated. The status (`GET /api/repositories/{id}`) has the error.
- No `jeap.context.runs{outcome=~"INDEXED|UP_TO_DATE"}` for a repository for longer than the reindex interval (a
  day with the default schedule).
- `jeap.context.runs.all{trigger="schedule"}` approaching a day, or `jeap.context.runs{outcome="INDEXED"}` of a
  repository approaching `lease-timeout`: the nightly run no longer fits, and a run could lose its lease.
- `jeap.context.search{phase="semantic"}` p95 rising: the HNSW index no longer fits in the database's memory.
- `jeap.context.discovery{outcome="FAILED"}` increasing: a source keeps its last listing - new repositories are not
  found, and no repository is removed. `GET /api/sources` has the error; an empty listing usually means that the
  token or the app's installation lost its access to the organisation or project.
- `jeap.context.discovery.repositories` of a source dropping sharply: a pattern, the app's installation, the token's
  permissions or the organisation or project changed; the repositories gone will be removed after the grace period.
