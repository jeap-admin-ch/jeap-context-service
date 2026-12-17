# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/), and this project adheres
to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.2.0] - 2026-12-16

### Changed

- `jeap.context.indexing.removal-grace` defaults to `15m` instead of `0s`: during a rolling deployment, a replica with
  an older configuration no longer deletes the repositories a newer one has just added, and the reverse. The discovery
  at startup marks the missing repositories, and a discovery scheduled for the end of the grace period removes them.
  `0s` still removes at once, for instances whose replicas always share their configuration. If a source cannot be
  listed at startup or while a removal is due, the discovery is retried after one minute, doubling the delay after
  each failure up to one hour, also with scheduled indexing disabled; a removal waiting for a running job is retried
  every minute.
- The grace period for a source starts when discovery first finds it absent from the configuration. Follow-up
  discoveries handle staggered removal deadlines. Surviving replicas check for overdue removals every minute.
  A partial discovery resets the grace period for repositories confirmed present.
- Scheduled ticks survive a worker restart. Workers claim them before discovery and acknowledge them atomically with
  the queued jobs. A worker whose acknowledgement fails, and a shutdown while the discovery of a tick is still going,
  release the claim, so that another replica takes the tick over at once instead of after `lease-timeout`. All
  replicas periodically refresh their catalogs from the stored listings.
- A shutdown releases the leases of runs that have not stopped after 20 seconds, so that another replica takes their
  repositories over at once instead of after `lease-timeout`. Before, the queued runs were claimed under an owner the
  shutdown did not know, and their repositories stayed locked.
- The source reports (repositories skipped by a source) and the gauge `jeap.context.discovery.repositories` come from
  the listings stored in PostgreSQL and are refreshed on every replica, not only on the one that listed the source. A
  name listed on overlapping pages counts once. When the pages disagree on availability, the cloneable entry wins.
- Each replica claims jobs for repositories in its local catalog. Other jobs stay queued for a replica that knows
  them. Removing a repository also completes a batch whose last job belonged to that repository.
- Workers continue processing accepted repository jobs if a scheduled tick fails.

### Added

- MCP error `CORPUS_NOT_FOUND` for a corpus no known repository is in (`query_codebase`, `search_documentation`,
  `get_statistics`), instead of an empty result. An empty `corpus` parameter is no restriction, like an empty
  `repository`.

## [0.1.0] - 2026-12-14

### Added
- Initial project structure: `jeap-context-web` and the POM-only `jeap-context-service-instance`.
- Configuration of the repositories to index (`jeap.context.repositories`), checked at startup.
- Indexing of public Git repositories: shallow, bare clones read from the object database; every UTF-8 text file is
  split into line-based chunks, embedded locally (all-MiniLM-L6-v2 on ONNX Runtime) and stored with its full content
  in PostgreSQL with pgvector. Skipped files are counted per reason. A new revision becomes visible only when it is
  complete; a failed run keeps the previous one.
- Hybrid search: pgvector cosine similarity and PostgreSQL full-text search with identifier splitting, fused by
  reciprocal rank fusion; filters by repository, path prefix, language, file type and content kind.
- MCP tools `query_codebase`, `read_file` and `get_statistics` via the jEAP MCP starter, role
  `<system-name>_@contextindex_#read`.
- REST API: `GET /api/repositories[/{id}]` with the indexing status (role `@contextrepositories_#read`),
  `POST /api/repositories[/{id}]/indexing` to start indexing (role `@contextrepositories_#index`).
- `compose.yaml` with PostgreSQL and pgvector for local development.
- Modules along ports and adapters: `jeap-context-domain`, `-git`, `-persistence`, `-embedding`, `-metrics`, `-mcp`
  and `-web`, each with its own auto-configuration.
- Limits per repository (`jeap.context.indexing.limits.*`: clone size, files, indexed text, chunks); a run that
  exceeds one ends with `LIMIT_EXCEEDED` and publishes nothing.
- Meters `jeap.context.runs`, `jeap.context.files`, `jeap.context.embedding[.chunks]`, `jeap.context.search[.results]`.
- Structure-aware chunking with a `ContentChunker` plugin point: Tree-sitter for Java, JavaScript, TypeScript and TSX
  (`jeap-context-treesitter`), and Markdown, YAML, JSON, XML, CSS, Dockerfile and HCL in the domain. Chunks carry
  their heading path and symbol; a failed parser falls back to generic chunking and is counted.
- Reuse of unchanged files: a file with the same Git blob and chunking is copied with its embeddings, not re-embedded.
- MCP tool `search_documentation`: documents, each once, with the best matching section.
- Scheduled indexing (`jeap.context.indexing.schedule`): nightly at 23:17 by default, evaluated in
  `jeap.context.indexing.schedule-zone` (default `Europe/Zurich`) rather than the container's zone; `-` switches it
  off. An invalid cron expression or zone fails the startup.
- Meter `jeap.context.runs.all` (tag `trigger`: `schedule`, `api`): the duration of a run over all repositories, from
  the start of the first to the end of the last. `jeap.context.runs` is documented as the duration of one
  repository's run.
- Credentials for private repositories: GitHub App installation tokens and access tokens
  (`jeap.context.git.credentials`, `jeap.context.repositories[n].credentials`). Installation tokens are requested
  with `contents: read` only, whatever else the app may do.
- The embedding model all-MiniLM-L6-v2 is loaded from the classpath (LangChain4j's model jar, as a resource only):
  no download at runtime, the version fixed by the dependency, optional SHA-256 checks
  (`jeap.context.embedding.model-sha256`, `tokenizer-sha256`). The real model is tested in every build.
- The embedding model computes with as many threads as the JVM sees processors (`jeap.context.embedding.threads`),
  instead of ONNX Runtime's one per physical core, which used only half of the vCPUs of an ECS task.
- Reads are repeated once when the AWS JDBC wrapper replaced their connection (`@RetryOnDatabaseFailover` of
  `jeap-spring-boot-tx`, SQLState `08S02`): the first search on a connection that went stale no longer fails.
- A shutdown stops running runs at their next file or embedding batch; they end as failed.
- Code navigation: MCP tools `find_definition`, `find_references` and `get_call_graph` for Java, JavaScript, TypeScript
  and TSX, by position or by name. Definitions and references are extracted with Tree-sitter while indexing, stored per
  revision, reused with unchanged files, and resolved by name within the repository (precision `heuristic`).
- Exact identifier matches: a file named after an identifier of the query is a third, double-weighted list in the
  rank fusion, so `KeyReferenceCryptoService` finds the class rather than the documents explaining it.
- Include and exclude lists (`jeap.context.indexing.include-patterns`, `exclude-patterns`, and per repository
  `jeap.context.repositories[n].include-patterns`, `exclude-patterns`): a file is indexed if it matches an include
  pattern and no exclude pattern. Both lists have documented defaults - source code, documentation, build and
  deployment descriptors, configuration, schemas, contracts and registry descriptors in; generated and vendored
  directories, lock files, minified bundles and licence, security and contribution boilerplate out. Globs support
  `{a,b}` alternatives. Files matching no include pattern are counted as `not_included`.
- Names in any spelling: the canonical form of every compound (`KeyReferenceCryptoService`,
  `key_reference_crypto_service`, `JAVA_TOOL_OPTIONS`, `jeap-spring-boot-tx`,
  `jeap.datasource.aws.failover-retry.enabled` and its segments) is a search term, so the spellings find each other. A query naming a file (`application.yml`) or a
  path (`src/main/resources/application.yml`) ranks the files it names.
- A changed file selection, limit, chunking or term extraction takes effect on the next run, without a new commit:
  each revision records them, and a repository whose branch has not moved is indexed again when they differ. Unchanged
  files are reused with their embeddings; after a change of the term extraction only their terms are recomputed.
- Configuration of `jeap.context.git.credentials` documented, with both credential types.
- A class name written as one lower-case word (`keyreferencecryptoservice`) finds its file: a word without a case,
  digit or separator boundary is compared with the canonical form of file names (equality only) when it is the whole
  query or has at least 16 characters.
- Exact matches also list the chunks that mention an identifier of the query as a whole (its canonical form is one of
  their terms), after the files named after it and within the same limit. `SPRING_PROFILES_ACTIVE` now finds the
  README that sets it, ahead of chunks that merely repeat `spring`, `profiles` and `active`. Beside a named file, a
  mention counts less in the rank fusion, so the class still comes before the documents mentioning it.
- Phases of an indexing run: the run's log line ends with the time of `clone`, `read`, `embed`, `write`, `copy`,
  `terms` and `publish` (`... in 42628 ms (clone 0.9 s, read 1.2 s, ...)`), an up-to-date run logs its clone, a failed
  run the phases it reached. New meter `jeap.context.runs.phase` (tags `repository`, `phase`).
- Keyword search weighs terms by how common they are: per-term document frequencies over the chunks of the active
  revisions are kept in the new table `term_frequency`, counted with `ts_stat` in the background 30 seconds after a
  revision is published (publishes in between are counted together) and at startup if they never were. Properties
  `jeap.context.search.common-term-percent` (default 10) and `jeap.context.search.max-lexical-terms` (default 12).
- A repository id in a query (`how does jme-crypto-example encrypt objects it stores in S3`) searches that repository
  once more, semantically and by keyword, as two more lists of the rank fusion: its chunks rise, other repositories
  stay in the results. Only ids of at least two words count (`jeap` is a word of a question).
- The first results hold at most two chunks of one file and each content once (the same README in two repositories):
  the rest moves down, behind the other results, and fills the list only if there are not enough others.
- `query_codebase`, `search_documentation` and the server instructions say that the indexed content is English and
  that queries work best in English.
- Typo tolerance: a query word that no chunk contains (`sequentail inbox housekeping`) is replaced with the closest
  indexed term (`sequential`, `housekeeping`) for the keyword search and the embedded query text, before the terms are
  weighed. Plain words of at least five letters, within one edit (two from nine letters on, a swap of two letters
  counting one), at most four per query; candidates by trigram similarity over `term_frequency` with `pg_trgm`. Files
  named in the query are still matched as written. Property `jeap.context.search.typo-tolerance` (default `true`).
- Typo tolerance for rare words: a query word that a few chunks contain (at most
  `jeap.context.search.typo-max-word-chunks`, default 3) is corrected too, to a term in at least
  `jeap.context.search.typo-min-frequency-ratio` (default 20) times as many chunks - the same typo made once in a file
  no longer switches the correction off. Such a correction is added to the keyword search (`sequentail` finds the file
  with the typo and the files with `sequential`); the embedded query text keeps the word. A word no chunk contains is
  still replaced.
- Test code is a content kind of its own, `test`: every file below a directory `test`, `tests`, `__tests__` or `e2e`
  (`src/test/` included) unless it is below `src/main/`, and `*.spec.*` and `*.test.*` files of JavaScript and
  TypeScript. The main code of test-support libraries stays source. `query_codebase` takes `contentKind=test` and the
  new parameter `includeTests`.
- When `query_codebase` left test code out, its result says what it would have offered: `testsExcluded` (test excerpts
  matching the query by its words or names within the same filters, up to 20) and `topTestFiles` (at most three).
  Counted by the keyword search and the exact match over test code only, without embedding; new phase `tests_hint` of
  the meter `jeap.context.search`.
- **Discovery of the repositories of GitHub organisations** (`jeap.context.sources`): instead of listing repositories
  one by one, an instance indexes every repository of an organisation, listed through the GitHub API - as a GitHub
  App (the repositories of its installation, with the installation token cloning uses, `contents: read` only), with a
  token, or without credentials (public repositories, unauthenticated; GitHub allows 60 such requests per hour).
  Archived repositories and forks are left out unless the source includes them; `include-repositories` and
  `exclude-repositories` filter by glob patterns over the whole name, ignoring case (`*infra*`). The id of a
  discovered repository is its name as a lower-case slug after an optional `id-prefix`; when two repositories map to
  the same id, a configured repository wins, then the source listed first, and the repository left out is reported.
  Discovery runs in the background at startup, before every run over all repositories and on demand; each successful
  listing is stored, and a source that cannot be listed completely keeps its last listing. Static repositories and
  sources can be combined.
- REST API `GET /api/sources` (role `@contextrepositories_#read`): per source the listing in use, the last discovery of the
  instance and what became of the repositories listed - included, excluded by pattern, archived, forks, ids taken.
  `POST /api/sources/discovery` (role `@contextrepositories_#index`) discovers now. `GET /api/repositories` and the MCP tool
  `get_statistics` show the `source` of each repository: `configured` or `github:<organisation>`.
- **Repositories that are no longer known are removed from the index**: a repository neither configured nor
  discovered any more - deleted, archived, renamed, excluded, its source or its entry removed - is removed once it has
  been missing for `jeap.context.indexing.removal-grace` (default `0s`; `15m` since 0.2.0), counted from the first discovery that
  missed it; one that comes back within the grace period keeps its index. Nothing is removed after a discovery in
  which a source failed. The removal unpublishes the repository at once and deletes its rows in batches, each in a
  transaction of its own, under the repository's lease.
- An **empty repository** (no commit yet) is no longer a failed run: the run ends with the new outcome `EMPTY`, records
  nothing to index and leaves no lease behind, for configured and discovered repositories alike. Before, it failed
  with `Remote does not have HEAD available for fetch`.
- Meters `jeap.context.discovery` (timer, tags `source`, `outcome`), `jeap.context.discovery.repositories` (gauge,
  tag `source`) and `jeap.context.repositories.removed` (counter).
- **Discovery of the repositories of Bitbucket projects** (`jeap.context.sources[n].bitbucket-project`): a source
  names a GitHub organisation or a Bitbucket project, with the same filters, switches and file patterns. The
  repositories are listed through the REST API of the Bitbucket server (Data Center,
  `/rest/api/latest/projects/{key}/repos`, all pages, failing as a whole), named by their slug and cloned at the
  remote's default branch from their HTTP clone link; those that are not Git, not `AVAILABLE` or have no HTTP clone
  link are reported as skipped. The source key is `bitbucket:<project key>`.
- **Credentials type `bitbucket-token`** (`api-url` of the server, `token`): a Bitbucket HTTP access token sent as
  `Authorization: Bearer` to the REST API and to Git - as an additional HTTP header on cloning and on listing the
  remote's refs, only towards its server. For a project source, a project token with "Project read" is enough. A
  source's credentials must fit it (`github-app` or `token` for an organisation, `bitbucket-token` for a project).
- Documentation: `docs/getting-started.md` is a tutorial that runs an instance locally with the jEAP OAuth mock server,
  indexes a public repository and searches it over MCP; `docs/connect-an-agent-how-to.md` connects Claude Code or
  another MCP client; `docs/operations.md` covers indexing, discovery, status, adding and removing repositories and
  failed runs. How indexing works moved to `docs/architecture.md`, the build and IDE notes to `AGENTS.md`.

### Changed

- Rename the product, modules, role resources and configuration prefix to Context Service.
- Share indexing jobs, scheduled ticks and recoverable leases across replicas through PostgreSQL.
- Add corpora to repository discovery, search, statistics and indexing metrics.
- Use a released model artifact and fingerprint its model and tokenizer bytes for incremental indexing.
- Allow anonymous MCP on public instances and retain OAuth for all administration.
- Reconcile removed repositories on startup and read a consistent revision throughout each MCP tool call.
- **The id of a discovered repository carries its source**: the source's name or its `id-prefix`, a `-`, and the
  repository's name, as lower-case slugs - `example-org-orders` for `orders` of the organisation `Example-Org`,
  `jeap-jeap-messaging` for `jeap-messaging` of the Bitbucket project `JEAP`, `shop-orders` with `id-prefix: shop`.
  Before, the id was the repository's name alone, so organisations and projects that share repository names collided.
  An explicit `id-prefix` must be a non-empty slug. **Repositories discovered before get new ids**: they are indexed
  again under the new ids by the next run over all repositories, and their old ids are removed after the grace period.
- **`GET /api/sources` names a source by `kind` (`github`, `bitbucket`) and `name`** (organisation or project key)
  instead of `githubOrganisation` - an incompatible change of the API.
- **An empty listing of a source whose last listing had repositories counts as a failed discovery**: the last listing
  stays in use and nothing is removed after it. A revoked token or a removed app installation answers with an empty
  list, which would otherwise have removed every repository of the source after the grace period. A source that never
  had a repository may list none; a source that has really been emptied is removed from the configuration.
- **`query_codebase` leaves test code out by default**, in all its result lists, unless the question is about testing
  (words like `test`, `testing`, `JUnit`, `Mockito`, `mock`, `assert`, `fixture`, `IT`, or a name like
  `OrderServiceTest`; the list is in `docs/architecture.md`), `includeTests=true`, or a `contentKind` is asked for.
  Test code was 44% of the chunks of an index of jEAP repositories and crowded the answers to questions about concepts.
  `search_documentation` no longer returns documentation below test directories. The classification is part of the
  fingerprint of a run, so **the first run after the update indexes every repository once more**, even without a new
  commit: all unchanged files are reused with their embeddings and copied with their new content kind - nothing is
  embedded again, and no migration touches the `chunk` table.
- **Code navigation covers main code only**: `find_definition`, `find_references` and `get_call_graph` no longer
  return test code - no definition, reference or caller in a test. The symbols and references of test files are
  neither extracted nor copied; the references of test code were about 61% of the `symbol_reference` table, the
  largest table of an index of jEAP repositories. The uses in tests are found with `query_codebase` and
  `includeTests=true`. `symbol_count` and `reference_count` of a revision count main code only. Which files have
  symbols is part of the fingerprint of a run, so **the first run after the update indexes every repository once
  more**, even without a new commit: all files are reused with their embeddings, nothing is embedded again, and
  publishing the new revision deletes the symbols of test code with the old revision - no migration touches the
  `symbol` and `symbol_reference` tables.
- **`CHANGELOG.md` and `publiccode.yml` are no longer indexed by default**: both are on the default exclude list.
  They mention every name of their repository and crowded the results of questions they cannot answer. **The process
  templates of the process context service (`**/process/templates/*.json`) are now indexed by default.** The file
  selection changed, so the first run after the update indexes every repository once more, even without a new
  commit: the excluded files are dropped, the templates embedded, all other files reused with their embeddings. An
  instance that replaced a default list keeps its own list.
- **Keyword search leaves out very common terms**: a query term that more than 10% of all active chunks contain
  (`jeap`, `import`) is no longer searched for; if every term is that common, the two rarest are kept. At most 12
  terms are searched for, the rarest first, numbers after words. A pasted stack trace no longer matches nearly every
  chunk: its keyword search took seconds (8.5 s for the whole query on an index of 75,000 chunks). Until the
  frequencies are first counted, only the upper bound of 12 terms applies.
- Exact matches are more precise. The segments of a dotted name (`sequentialinbox` of
  `jeap.messaging.sequential-inbox.config-location`) match a file's name for equality only, no longer as the start of
  every class name of their library; the start of a file's name is compared with each whole identifier separately, and
  only its chunks containing that identifier count. An identifier that more than 100 chunks within the filters contain
  (`IllegalStateException`) no longer lists the chunks mentioning it. In a query of six words or more, mentions count
  0.5 instead of 2 even when no file is named. A repository id is no identifier, and a quoted lower-case kebab or snake
  case value in such a sentence (`There is no client registration with id 'task-service' configured.`) is a search
  term only - it no longer ranks `TaskService.java` first.
- Migration `V1_4_0` adds the small tables `term_frequency` and `term_frequency_basis` and changes no existing table,
  so it is fast however large the index is. They are filled at the first startup after the update.
- Migration `V1_5_0` tries to create the extension `pg_trgm` and continues without it if the database user may not.
  The trigram index over `term_frequency.term` is created by the service at startup and after every count of the
  terms once the extension is there; without it, search runs without typo tolerance and a warning is logged - also at
  most once a minute by a search that could not correct a word, and when the lookup of corrections fails (the search
  then runs as written). A missing index is checked again every 10 seconds instead of every minute.
- Counting the term frequencies updates only the rows that changed, in one statement, instead of rewriting the table:
  searches during a count keep seeing the previous vocabulary in full and do not wait, and the table and its trigram
  index no longer grow by a copy per count. The publishes of a run over all repositories are counted once, after it
  has ended, instead of every 30 seconds while it runs (a count reads every active chunk: about 13 seconds on Aurora
  with 250,000 chunks).
- **Fewer files are indexed by default.** What is indexed is now an include list: stylesheets, SVGs and other images,
  test data, `.txt` files, XML other than `pom.xml`, JSON other than `package.json`, schemas, OpenAPI documents, Spring
  configuration metadata and registry descriptors, and key and token files (`.pem`, `.env`, `.npmrc`) are no longer
  indexed; nor are `LICENSE*`, `NOTICE*`, `THIRD-PARTY*.md`, `SECURITY.md`, `CONTRIBUTING.md` and
  `CODE_OF_CONDUCT.md`. An instance that needs more adds include patterns, per repository or for all.
- The built-in excluded directories and lock files are now the default of `jeap.context.indexing.exclude-patterns`.
  Setting that property **replaces** the default list instead of adding to it: an instance that sets it must repeat
  the entries it wants to keep (the list is in `docs/configuration.md`).
- Exact matches compare the canonical form of the file name (`chunk.file_stem`) instead of a substring of the whole
  path. A word like `jEAP`, `OAuth2` or `S3` is no longer taken for an identifier, so a question naming the product no
  longer ranks every file below a `jeap` package first, and no longer reads nearly every chunk.
- Migration `V1_3_0` adds the columns `chunk.file_name` and `chunk.file_stem` with their indexes and
  `index_revision.selection` and `term_version`. The file name columns are filled when a chunk is written, not
  generated: the migration changes only the catalog and does not rewrite the `chunk` table or rebuild its vector
  index, so it stays fast however large the index is. **The first run after the update indexes every repository once
  more**, even without a new commit: files no longer included are dropped, newly included ones are embedded, all
  others are reused with their embeddings, get their terms recomputed and their file name filled. Until a repository's
  run has finished, its chunks are not found by file name; semantic and keyword search find them as before.
- The API and the MCP tools know the repositories of the catalog - configured and discovered - instead of the
  configuration: a repository id from a caller is checked against it. The queue of an instance holds as many waiting
  runs as there are known repositories (at least 100), so it grows with the sources.
- Migration `V1_6_0` adds the small tables `discovery_source`, `discovered_repository` and `missing_repository` and
  changes no existing table, so it is fast however large the index is. Removing a repository's index happens at
  runtime, never in a migration.
- An instance queues a repository at most once. A submission for a repository whose run still waits in the queue
  answers `ALREADY_QUEUED` (HTTP `202`; with `force=true` the waiting run becomes a forced one), one for a repository
  the instance is indexing `ALREADY_RUNNING` (`409`) as before. A run over all repositories that starts while an
  earlier one still has repositories queued - the schedule during a long run started through the API - skips them
  and logs one summary line (`Run over all repositories (schedule): N queued, M already queued, K already running`)
  instead of a warning per repository; it is a warning only if repositories were rejected because the queue is full.
  Before, such a run queued part of the repositories a second time and rejected the rest with one warning each.

### Dependencies
- **ch.admin.bit.jeap:jeap-spring-boot-parent**: 41.31.0, which manages `jeap-spring-boot-mcp-starter` 1.0.0 and
  Spring AI 2.0.2 - no longer pinned here.
