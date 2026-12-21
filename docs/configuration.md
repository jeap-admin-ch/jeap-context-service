# Configuration

All properties of the indexing service are below `jeap.context`. A configuration error - a duplicate repository id,
an id that is not a slug, a URI with credentials, an invalid schedule or glob pattern, an empty include list, a source
configured twice or referring to credentials that are not configured or do not fit it - fails the startup rather than
the first request.

## Repositories

Only the repositories listed in `jeap.context.repositories` and those discovered from the
[sources](#sources-github-organisations-and-bitbucket-projects) are indexed and searched. There is no API that adds one: which content an
instance holds is decided by whoever deploys it.

| Property                                         | Required | Description                                                                        |
|--------------------------------------------------|----------|------------------------------------------------------------------------------------|
| `jeap.context.repositories[n].id`               | yes      | Stable id of the repository, a lower-case slug (`jeap-messaging`). Must be unique. |
| `jeap.context.repositories[n].uri`              | yes      | Git URI the repository is cloned from. Must not contain credentials.               |
| `jeap.context.repositories[n].branch`           | no       | Branch to index. Without it, the default branch of the remote is indexed.          |
| `jeap.context.repositories[n].include-patterns` | no       | Glob patterns of further paths to index in this repository, e.g. `**/*.xsd`.       |
| `jeap.context.repositories[n].exclude-patterns` | no       | Glob patterns of further paths not to index in this repository, e.g. `legacy/**`.  |
| `jeap.context.repositories[n].credentials`      | no       | Name of the credentials to clone with, see [Credentials](#credentials).            |

```yaml
jeap:
  context:
    repositories:
      - id: jeap-messaging
        uri: https://github.com/jeap-admin-ch/jeap-messaging.git
        branch: main
```

The patterns of a repository are added to the instance-wide lists, see
[Which files are indexed](#which-files-are-indexed). A private repository names the credentials it is cloned with,
see [Credentials](#credentials).

## Corpora

Set `jeap.context.repositories[n].corpus` or `jeap.context.sources[n].corpus` to a lower-case slug such as
`example-systems` or `example-infra`. Discovered repositories inherit the source's corpus. An omitted corpus
defaults to `default`. Repository IDs are unique across the instance. Corpus can be used to filter
search and statistics and to group indexing metrics.

## Sources: GitHub organisations and Bitbucket projects

Instead of listing repositories one by one, an instance can index every repository of a GitHub organisation or of a
Bitbucket project: `jeap.context.sources` lists them, and the service discovers their repositories through the
GitHub API or the REST API of the Bitbucket server (Data Center). Sources and the static list can be combined.

| Property                                        | Default   | Description                                                                                                |
|-------------------------------------------------|-----------|------------------------------------------------------------------------------------------------------------|
| `jeap.context.sources[n].github-organisation`  | -         | The organisation (its login, `Example-Org`); each source names this or `bitbucket-project`, not both          |
| `jeap.context.sources[n].bitbucket-project`    | -         | The key of a Bitbucket project (`JEAP`)                                                                    |
| `jeap.context.sources[n].credentials`          | none      | Credentials to list and clone with, see [Credentials](#credentials); none for what anonymous users may see |
| `jeap.context.sources[n].api-url`              | see below | Only without credentials: the GitHub API (`https://api.github.com` by default), or the Bitbucket server    |
| `jeap.context.sources[n].include-repositories` | all       | Glob patterns of the repository names to index; a repository matching none is left out                     |
| `jeap.context.sources[n].exclude-repositories` | none      | Glob patterns of the repository names not to index, even if included                                       |
| `jeap.context.sources[n].include-archived`     | `false`   | Index archived repositories too                                                                            |
| `jeap.context.sources[n].include-forks`        | `false`   | Index forks too                                                                                            |
| `jeap.context.sources[n].id-prefix`            | its name  | What the id of every repository of the source starts with, e.g. `shop`; the source's name by default       |
| `jeap.context.sources[n].include-patterns`     | none      | Glob patterns of further paths to index in the repositories of the source, as for a repository             |
| `jeap.context.sources[n].exclude-patterns`     | none      | Glob patterns of further paths not to index in the repositories of the source, as for a repository         |

Each organisation and each project may be configured once (compared ignoring case); an organisation and a project of
the same name are two sources.

```yaml
jeap:
  context:
    sources:
      # every internal and private repository the GitHub App is installed on, except the infrastructure ones
      - github-organisation: Example-Org
        credentials: sample-github-app
        exclude-repositories: ["*infra*"]
      # the public repositories of an organisation, listed without credentials
      - github-organisation: jeap-admin-ch
        exclude-repositories: [".github", "*.github.io"]
      # every repository of a Bitbucket project, with a project HTTP access token
      - bitbucket-project: JME
        credentials: bitbucket-jme
        id-prefix: jme-bitbucket
    git:
      credentials:
        sample-github-app:
          type: github-app
          app-id: "123456"
          private-key: ${GITHUB_APP_PRIVATE_KEY}
        bitbucket-jme:
          type: bitbucket-token
          api-url: https://bitbucket.example.org
          token: ${BITBUCKET_JME_TOKEN}
```

**Listing a GitHub organisation.** With credentials of the type `github-app`, the service lists the repositories the
app's installation on the organisation can see - private and internal ones included - with an installation token
restricted to `contents: read`, the same token it clones with. With `token` credentials, it lists the organisation's
repositories the token can see. Without credentials, it lists the organisation's **public** repositories,
unauthenticated: GitHub allows 60 unauthenticated requests per hour and IP address, and a listing takes one request
per 100 repositories - enough for a few public organisations, discovered a few times an hour. The GitHub API is the
`api-url` of the credentials, so GitHub Enterprise Server works the same way; a source without credentials sets its
own `api-url` if needed.

**Listing a Bitbucket project.** The service lists the project's repositories
(`GET {server}/rest/api/latest/projects/{key}/repos`, 1000 a page) - with credentials of the type `bitbucket-token`
on the server of the credentials, or without credentials, unauthenticated, on the server named by the source's
`api-url` (required then): only projects that anonymous users may read. A repository's name is its **slug**. It is
cloned over HTTPS from the clone link Bitbucket names, at the remote's default branch. Repositories that are not Git,
not `AVAILABLE` (e.g. still being created, or offline) or have no clone link over HTTP cannot be cloned: they are
counted as found and listed as `skipped` with the reason in `GET /api/sources`. A project that does not exist, or
that the token may not read, answers 404 - a failed discovery, not an empty project.

A source with credentials uses the server of its credentials; an `api-url` of its own that differs from theirs fails
the startup, and so do credentials of a type that does not fit the source: `github-app` or `token` for an
organisation, `bitbucket-token` for a project.

**Filters.** Archived repositories and forks (on Bitbucket: repositories with an origin) are left out unless the
source includes them. The repository patterns are globs like the file patterns - `*` any characters, `?` one, `{a,b}`
one of the alternatives - matched against the **whole** name, ignoring case: `*infra*` leaves out `shop-infra-config`
and `Infra`, `infra` only a repository called `infra`. With `include-repositories`, only the repositories matching
one of them are indexed; `exclude-repositories` wins over it.

**Ids.** A discovered repository's id always carries its source: the source's prefix, a `-`, and the repository's
name - both in lower case, every run of characters other than `a-z` and `0-9` replaced by one `-`, without a `-` at
either end. The prefix is the source's name unless `id-prefix` replaces it:

| Source                       | `id-prefix` | Repository       | Id                         |
|------------------------------|-------------|------------------|----------------------------|
| organisation `Example-Org`   | -           | `orders`         | `example-org-orders`       |
| organisation `Example-Org`   | `shop`      | `orders`         | `shop-orders`              |
| organisation `jeap-admin-ch` | -           | `Foo_Bar.js`     | `jeap-admin-ch-foo-bar-js` |
| Bitbucket project `JEAP`     | -           | `jeap-messaging` | `jeap-jeap-messaging`      |

An `id-prefix` must be a non-empty lower-case slug (`shop` and `shop-` are the same). The id is the key of the index, so
it must stay stable: changing the prefix of a source indexes its repositories again under new ids (and removes the
old ones after the grace period). Since every source has a prefix of its own, ids collide only between sources whose
prefixes are the same - e.g. a GitHub organisation and a Bitbucket project of the same name, where repositories were
migrated and the old copy still exists - and with configured repositories of such an id. Then a repository of
`jeap.context.repositories` wins, then the source listed first, then - within a source - the first name in
alphabetical order. The repository left out is reported in `GET /api/sources` (`skipped`) and logged as a warning on
every discovery; a different `id-prefix`, or an exclude pattern for the stale copies, resolves the collision.

**When.** The sources are discovered in the background at startup - the service starts even if a source cannot be
reached -, before every run over all repositories (the schedule and `POST /api/repositories/indexing`), and on demand
(`POST /api/sources/discovery`). Each discovery stores what it found in the database, so until the first discovery of
an instance, the repositories of the last stored listing are known. A source that cannot be listed completely - an
HTTP error on any page, a timeout, fewer repositories than GitHub reported, a page that does not lead to the next one -
keeps its last listing: a failed discovery never shrinks the list of repositories. A newly discovered repository is
indexed by the next run over all repositories; `POST /api/repositories/{id}/indexing` indexes it at once.

**An empty listing.** A source that lists no repository at all, while its last listing had some, counts as failed
(`The listing is empty, while the last one had N repositories`): it keeps its last listing, and nothing is removed
after that discovery. A revoked token, a removed GitHub App installation or a lost project permission answers with an
empty list rather than an error, and would otherwise remove every repository of the source after the grace period. A
source that has never had a repository may list none. If a source has really been emptied, remove it from the
configuration: its repositories are then removed after the grace period.

**Removal.** A repository that is neither configured nor discovered any more - deleted, archived, renamed, newly
excluded, its source or its entry removed from the configuration - disappears at once from the API and the tools, and
is removed from the index once it has been missing for `jeap.context.indexing.removal-grace` (`15m` by default),
counted from the first discovery that missed it. A repository that comes back within the grace period keeps its
index. Nothing is removed after a discovery in which a source failed, or while a source was never listed. The removal
deletes the repository's revisions, files, chunks and symbols in batches, each in a transaction of its own, and runs
when the repository is not being indexed. The discovery at startup marks the repositories the new configuration no
longer has, and a discovery scheduled for the end of the grace period removes them, without waiting for the next run
over all repositories. If a running job still holds the repository lease at that deadline, the catalog retries the cleanup
after one minute and doubles the delay on each blocked attempt up to one hour. The same backoff applies when a
source is unavailable at startup or during cleanup, even with scheduled indexing disabled.
Every replica checks the database once a minute for overdue repository and source removals, even without configured
sources. If the replica that scheduled cleanup stops, another replica can run discovery and complete the cleanup.
When a source fails, repositories confirmed by other sources or explicitly configured have their absence marks cleared.
Cached listings of failed sources cannot reset the grace period.

The [upgrade from 0.1.0](operations.md#upgrade-from-010-to-020) requires a separate configuration rollout.
During a configuration rollout on 0.2.0, a replica marks repositories missing from its catalog. A replica that
confirms a repository is present clears its mark and can process queued jobs for it. If a repository with stored state is
missing from the local catalog, the next periodic check triggers discovery to confirm its absence before starting
the grace period.
The same grace period applies to stored source listings, starting when discovery first finds the source absent
from the configuration. Use `0s` only if all replicas always share the same configuration.

**Empty repositories.** A repository without any commit - created, nothing pushed yet - is not a failure: its run
ends with the outcome `EMPTY`, records nothing to index, and is tried again on the next run. This holds for listed and
discovered repositories alike.

## Indexing

| Property                                      | Default         | Description                                                                        |
|-----------------------------------------------|-----------------|------------------------------------------------------------------------------------|
| `jeap.context.indexing.max-file-size`        | `1MB`           | A larger file is neither read nor chunked; it is counted as oversize               |
| `jeap.context.indexing.chunk-size`           | `700`           | Target size of a chunk in characters                                               |
| `jeap.context.indexing.embedding-batch-size` | `32`            | Chunks per call of the embedding model                                             |
| `jeap.context.indexing.lease-timeout`        | `2h`            | After this, a run holding a repository is taken to be dead                         |
| `jeap.context.indexing.concurrency`          | `1`             | Repositories one instance indexes at the same time                                 |
| `jeap.context.indexing.include-patterns`     | see below       | Glob patterns of the paths to index in every repository; replaces the default list |
| `jeap.context.indexing.exclude-patterns`     | see below       | Glob patterns of the paths never to index; replaces the default list               |
| `jeap.context.indexing.schedule`             | `0 17 23 * * *` | Spring cron expression on which all repositories are indexed; `-` for none         |
| `jeap.context.indexing.schedule-zone`        | `Europe/Zurich` | Time zone the schedule is evaluated in                                             |
| `jeap.context.indexing.removal-grace`        | `15m`           | How long a repository is no longer known before its index is removed               |

**Leases.** A run holds a lease on its repository, so that no two runs index it at the same time. When an instance
shuts down - a deployment replaces the task - its runs stop at the next file or embedding batch and end as failed,
keeping the previous revision, and the leases still held after 20 seconds are released, as is the claim on a
scheduled run whose discovery is still going. `lease-timeout` only matters
for an instance that disappears without shutting down.

**Schedule.** By default every known repository is indexed every night at 23:17 Swiss time: before midnight,
so that a long run is done before the next working day, and off the full hour, when other jobs tend to start. The
zone is fixed rather than taken from the container, which runs in UTC on ECS; daylight saving time is followed. The
expression has six fields (second, minute, hour, day of month, month, weekday), as for Spring's `@Scheduled`. The
database persists each scheduled tick once. A worker claims it for discovery and acknowledges it in the same
transaction that queues the runs. Another worker can recover the tick if the lease expires. Workers share a durable
queue and coalesce submissions for the same repository. Each run over all repositories discovers the
[sources](#sources-github-organisations-and-bitbucket-projects) first. To switch the schedule off - and index only through the API - set it
to `-`:

```yaml
jeap:
  context:
    indexing:
      schedule: "-"
```

An invalid cron expression or zone fails the startup.

### Which files are indexed

A file is indexed if its path matches an **include pattern** and no **exclude pattern** - exclude wins. Patterns are
globs over the path from the repository root: `*` within a directory, `**` across directories (`**/` also none), `?`
one character, `{a,b}` one of the alternatives. The instance-wide lists `jeap.context.indexing.include-patterns` and
`exclude-patterns` have the defaults below; **setting one replaces its default list**, so an instance that changes a
list repeats what it wants to keep of it. The lists of a repository (`jeap.context.repositories[n].include-patterns`,
`exclude-patterns`) are added to them.

Default include list - source code, documentation, build and deployment descriptors, configuration, schemas and
contracts, the JSON descriptors of message type and archive type registries, and the process templates of the process
context service:

```yaml
jeap:
  context:
    indexing:
      include-patterns: [
        "**/*.java", "**/*.kt", "**/*.ts", "**/*.tsx", "**/*.js", "**/*.mjs", "**/*.py", "**/*.go", "**/*.rs",
        "**/*.groovy", "**/*.html", "**/*.md", "**/*.adoc", "**/README*", "**/pom.xml", "**/build.gradle*",
        "**/package.json", "**/Dockerfile*", "**/Jenkinsfile*", "**/*.yml", "**/*.yaml", "**/*.properties",
        "**/*.toml", "**/*.tf", "**/*.hcl", "**/*.avdl", "**/*.avsc", "**/*.avpr",
        "**/additional-spring-configuration-metadata.json", "**/*.schema.json", "**/openapi*.{json,yaml,yml}",
        "**/descriptor/**/*.json", "**/archive-types/**/*.json", "**/process/templates/*.json", "**/*.sql",
        "**/*.sh", "**/*.bash", "**/META-INF/spring/*.imports", "**/spring.factories" ]
```

Default exclude list - generated, vendored and tool directories at any depth, lock files, Jest snapshots, minified
bundles and source maps, the Maven and Gradle wrappers, the boilerplate every repository repeats, and change logs and
`publiccode.yml`, which mention every name of a repository and crowded out the answers to questions they cannot
answer:

```yaml
jeap:
  context:
    indexing:
      exclude-patterns: [
        "**/node_modules/**", "**/target/**", "**/build/**", "**/dist/**", "**/out/**", "**/.next/**",
        "**/.nuxt/**", "**/.angular/**", "**/vendor/**", "**/.terraform/**", "**/.gradle/**", "**/.idea/**",
        "**/.vscode/**", "**/coverage/**", "**/__pycache__/**", "**/.venv/**", "**/venv/**", "**/.mvn/**",
        "**/package-lock.json", "**/npm-shrinkwrap.json", "**/yarn.lock", "**/pnpm-lock.yaml", "**/poetry.lock",
        "**/Pipfile.lock", "**/Cargo.lock", "**/composer.lock", "**/go.sum", "**/.terraform.lock.hcl", "**/mvnw",
        "**/mvnw.cmd", "**/gradlew", "**/gradlew.bat", "**/*.snap", "**/*.min.js", "**/*.min.css", "**/*.map",
        "**/THIRD-PARTY*.md", "**/SECURITY.md", "**/CONTRIBUTING.md", "**/CODE_OF_CONDUCT.md", "**/LICENSE*",
        "**/NOTICE*", "**/CHANGELOG.md", "**/publiccode.yml" ]
```

Everything else is left out because no pattern includes it: stylesheets, images and SVGs, test data, and key and
token files such as `.pem`, `.env` or `.npmrc` (see [Security](security.md)). Not configurable: nothing below `.git`,
no binary file (by extension or by NUL bytes), nothing larger than `max-file-size`, nothing that is not UTF-8. Every
skipped file is counted per reason in the status of the repository: `excluded`, `not_included`, `binary`, `oversize`,
`not_utf8`, `not_a_file`.

```yaml
jeap:
  context:
    repositories:
      - id: jeap-opensearch-index-type-registry
        uri: https://github.com/jeap-admin-ch/jeap-opensearch-index-type-registry.git
        include-patterns:
          - "index-types/**/*.json"
```

**Changes take effect on the next run.** A revision records a fingerprint of the effective lists, `max-file-size`,
the limits and the chunking, and the version of the term extraction. A repository whose branch has not moved is
indexed again when one of them differs from the active revision's: files no longer included are dropped, newly
included ones are embedded, unchanged ones are reused with their embeddings. A changed term extraction only
recomputes the search terms of the reused chunks - nothing is embedded again for it.

### Limits of a repository

A run that exceeds one of these stops with the outcome `LIMIT_EXCEEDED` and publishes nothing - the previous
revision stays active, and the status says which limit was hit. An index that silently lacked part of a repository
would answer wrongly without saying so. The defaults are about ten times the largest repositories we have measured.

| Property                                         | Default  | Limits                                               |
|--------------------------------------------------|----------|------------------------------------------------------|
| `jeap.context.indexing.limits.max-clone-size`   | `500MB`  | The fetched commit on disk (Git objects, compressed) |
| `jeap.context.indexing.limits.max-files`        | `25000`  | Files indexed                                        |
| `jeap.context.indexing.limits.max-indexed-size` | `250MB`  | Text indexed, summed over the files                  |
| `jeap.context.indexing.limits.max-chunks`       | `250000` | Chunks written                                       |

## Chunking

Files are split by their structure where a strategy knows it, and at line boundaries otherwise. Adjacent small
sections are merged up to `chunk-size` under their common path; a larger one is split, every part keeping its path.
The default size is chosen so that the embedding model sees nearly all of a chunk of code or documentation with its
path: the model reads 256 tokens (`max-tokens`), and code and Markdown come to about 3.2 characters per token. The
model ignores the rest of a longer input, which can then be found by keywords only. Measured on five jEAP repositories,
the vectors miss about 3 % of the text at 700 characters, against about 20 % at 1000. With another model, set both
together.

| Strategy                                       | Files                              | Sections                                                |
|------------------------------------------------|------------------------------------|---------------------------------------------------------|
| `treesitter-java`                              | Java                               | Type header and every member (`Type > member`)          |
| `treesitter-javascript`, `-typescript`, `-tsx` | JavaScript, TypeScript, TSX        | Functions, classes and their members, interfaces, types |
| `markdown`                                     | Markdown                           | Headings, with the headings above as path               |
| `yaml`                                         | YAML                               | Keys (`spring > datasource`), long blocks divided       |
| `json`                                         | JSON                               | Top-level keys                                          |
| `xml`                                          | XML (no DTD, no external entities) | Children of the root element (`project > dependencies`) |
| `css`                                          | CSS, SCSS                          | Rules and at-rules by selector                          |
| `dockerfile`                                   | Dockerfiles                        | Build stages                                            |
| `hcl`                                          | Terraform, HCL                     | Top-level blocks (`resource aws_ecs_service.orders`)    |
| `generic`                                      | Everything else, and fallback      | Lines up to `chunk-size`                                |

A file a strategy cannot parse - a syntax error, unbalanced brackets - is chunked generically and counted as a
parser fallback; it is never dropped.

**Reuse.** A file whose Git blob is unchanged since the active revision, chunked under the same configuration, is
copied with its chunks and embeddings instead of being parsed and embedded again; `force=true` reindexes everything.
When the term extraction changed since the active revision was indexed, the terms of the copied chunks are recomputed
from their content - the embeddings stay.

## Git

| Property                           | Default               | Description                                           |
|------------------------------------|-----------------------|-------------------------------------------------------|
| `jeap.context.git.work-directory` | `<tmp>/jeap-context` | Where a run clones to. Nothing in it outlives the run |
| `jeap.context.git.timeout`        | `3m`                  | Timeout of each network operation of a clone          |

### Credentials

Public repositories need none. A private repository refers by `jeap.context.repositories[n].credentials` to named
credentials below `jeap.context.git.credentials`, and a source by `jeap.context.sources[n].credentials` - its
repositories are listed and cloned with them; a reference to credentials that are not configured, credentials
without a type, token credentials without a token and Bitbucket tokens without their server fail the startup.
Credentials are never logged or returned.

| Property                                           | Default                  | Description                                                                                                                                             |
|----------------------------------------------------|--------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------|
| `jeap.context.git.credentials.<name>.type`        | -                        | `github-app`, `token` or `bitbucket-token`                                                                                                              |
| `jeap.context.git.credentials.<name>.app-id`      | -                        | `github-app`: the id of the GitHub App                                                                                                                  |
| `jeap.context.git.credentials.<name>.private-key` | -                        | `github-app`: the private key of the app in PEM (PKCS#1 or PKCS#8)                                                                                      |
| `jeap.context.git.credentials.<name>.api-url`     | `https://api.github.com` | The GitHub API of an app, and of a token for a source; GitHub Enterprise has its own. `bitbucket-token`: the base URL of the Bitbucket server, required |
| `jeap.context.git.credentials.<name>.token`       | -                        | `token`, `bitbucket-token`: the access token                                                                                                            |
| `jeap.context.git.credentials.<name>.username`    | `x-access-token`         | `token`: the user name sent with the token; GitHub ignores it, Bitbucket needs one                                                                      |

- **`github-app`**: a GitHub App installed on the owner of the repositories. For each repository, and for each source,
  the service looks up the app's installation and requests an installation token with read access to contents only,
  whatever else the app may do; tokens are kept in memory until shortly before they expire, and listing and cloning
  share them.
- **`token`**: an access token sent as HTTP basic credentials - a GitHub fine-grained token, or a Bitbucket HTTP
  access token with the user name it belongs to.
- **`bitbucket-token`**: a Bitbucket HTTP access token - of a project, of a repository or of a user - sent as
  `Authorization: Bearer`, so no user name is needed: to the REST API of the server when a Bitbucket project is
  listed, and as an additional HTTP header to Git when a repository is cloned. It is sent only to the server of its
  `api-url`; a repository on another host fails to clone with it. For a Bitbucket project source, a project HTTP
  access token with the permission "Project read" is enough, see [Security](security.md).

```yaml
jeap:
  context:
    git:
      credentials:
        github:
          type: github-app
          app-id: "123456"
          private-key: ${GITHUB_APP_PRIVATE_KEY}
        bitbucket:
          type: bitbucket-token
          api-url: https://bitbucket.example.org
          token: ${BITBUCKET_TOKEN}
    repositories:
      - id: private-service
        uri: https://github.com/example-org/private-service.git
        credentials: github
      - id: legacy-service
        uri: https://bitbucket.example.org/scm/legacy/legacy-service.git
        credentials: bitbucket
```

## Embedding model

The service computes embeddings locally on the CPU with an ONNX sentence-transformer. By default it is
all-MiniLM-L6-v2 **from the classpath** - the artifact `ch.admin.bit.jeap:jeap-embedding-model-all-minilm-l6-v2` of
[jEAP Embedding Models](https://github.com/jeap-admin-ch/jeap-embedding-models) is a dependency - so nothing is
downloaded at runtime and the model version is the dependency's version.

| Property                                   | Default                                     | Description                                                           |
|--------------------------------------------|---------------------------------------------|-----------------------------------------------------------------------|
| `jeap.context.embedding.model-uri`        | `classpath:all-minilm-l6-v2/model.onnx`     | Location of the ONNX model (`classpath:`, `file:`)          |
| `jeap.context.embedding.tokenizer-uri`    | `classpath:all-minilm-l6-v2/tokenizer.json` | Location of `tokenizer.json`                                          |
| `jeap.context.embedding.model-sha256`     | -                                           | If set, the model must have this SHA-256; the startup fails otherwise |
| `jeap.context.embedding.tokenizer-sha256` | -                                           | The same for the tokenizer                                            |
| `jeap.context.embedding.dimensions`       | `384`                                       | Dimensions of the model's vectors; must match the model and the database schema (`vector(384)`) |
| `jeap.context.embedding.max-tokens`       | `256`                                       | Longer inputs are truncated                                           |
| `jeap.context.embedding.threads`          | all processors                              | Threads ONNX Runtime computes one batch with                          |
| `jeap.context.embedding.query-prefix`     | none                                        | Put in front of a search query before it is embedded, for a model trained with one (multilingual-e5: `"query: "`) |
| `jeap.context.embedding.passage-prefix`   | none                                        | Put in front of every indexed chunk before it is embedded (multilingual-e5: `"passage: "`) |
| `jeap.context.embedding.languages`        | `en`                                        | The languages the model understands, as two-letter ISO 639-1 codes; the descriptions of `query_codebase` and `search_documentation` name them. With more than one, the semantic search embeds the query as written, without the typo correction: list only languages the model really understands |
| `jeap.context.embedding.pooling`          | `mean`                                      | How the model makes one vector of its token embeddings, as it was trained: `mean` or `cls` (the first token) |

`classpath:` and `file:` models are read into memory at startup. Another model is unpacked from its artifact into an
image layer of the instance and configured with `file:` URIs
([jEAP Embedding Models: getting started](https://github.com/jeap-admin-ch/jeap-embedding-models/blob/main/docs/getting-started.md)).
The service identifies model and tokenizer bytes by SHA-256.

Any ONNX export of a sentence-transformer fits whose first output is the embedding of each token, as in the exports
of all-MiniLM-L6-v2, multilingual-e5, paraphrase-multilingual-MiniLM and granite-embedding. Its `1_Pooling/config.json` tells the pooling: `pooling_mode_mean_tokens` is `mean`,
`pooling_mode_cls_token` is `cls`. Quote a prefix in YAML, its trailing space is part of it.

**Changing the model.** The startup fails if the model's vectors do not have `dimensions` dimensions, or if
`dimensions` is not that of the database column (`chunk.embedding`): a model of another size needs a schema change
first. The model, its tokenizer, `max-tokens`, `dimensions`, the pooling and the passage prefix make up the
fingerprint each revision is indexed with. After a change, the next run - the nightly one, or
`POST /api/repositories/indexing` - indexes every repository again and embeds every file anew: no file is reused
from a revision embedded by another model. The first run after a change takes as long as building the index from
scratch. Until a repository's new revision is published, its previous one answers queries: its keyword and exact
matches are unaffected, but its vectors come from the old model while queries are embedded with the new one, so its
semantic results are poor until then. Index all repositories right after the switch
([Operations](operations.md#switch-the-embedding-model)). The query prefix changes no stored vector; it takes effect
at once.

**A multilingual model.** all-MiniLM-L6-v2 understands English only: a German question and German content end up
in different places of its vector space. For an index with content or questions in German, use
granite-embedding-107m-multilingual (Apache 2.0 licence). Of the models compared in the
[Design rationale](design-rationale.md#multilingual-search), it is the only one that finds content across languages
and keeps the quality of English questions on English content. It has the same 384 dimensions, so the schema stays
as it is. Its artifact `ch.admin.bit.jeap:jeap-embedding-model-granite-embedding-107m-multilingual` holds the files
of a pinned revision: unpack it into an image layer of the instance
([jEAP Embedding Models: getting started](https://github.com/jeap-admin-ch/jeap-embedding-models/blob/main/docs/getting-started.md))
and configure it:

```yaml
jeap:
  context:
    embedding:
      model-uri: file:/models/granite-embedding-107m-multilingual/model.onnx
      model-sha256: 387e6f91dce3c651cb3dc06661d74fb1d3947f20ed9c3ecf49d2b3b77086b954
      tokenizer-uri: file:/models/granite-embedding-107m-multilingual/tokenizer.json
      tokenizer-sha256: 7fc9e475f2ac473f070052d92b0c46ec2b91d9cd672935feb6fd837a65d33f78
      pooling: cls
      languages: [en, de]
```

The model needs about 850 MB of memory outside the Java heap, against about 290 MB for the default model, and at
startup the heap holds its 428 MB file once. It indexes about 16% fewer chunks per second. English and German are
the languages it was evaluated with. Its model card names ten more, among them French and Italian: list a language
in `languages` only after checking the search in it.

The keyword search does not depend on the model: it matches the words of a query as they are written in the
content, in the content's language - nothing is translated.

**Threads.** By default the model computes with as many threads as the JVM sees processors - in a container its CPU
limit, e.g. the 4 vCPUs of an ECS task. ONNX Runtime itself would take one thread per physical core, which on Fargate
is half the vCPUs and left the other half idle while indexing. The thread count does not change the vectors.

## Search

| Property                                        | Default | Description                                                                                                                                          |
|-------------------------------------------------|---------|------------------------------------------------------------------------------------------------------------------------------------------------------|
| `jeap.context.search.candidates`               | `50`    | Candidates each retrieval path contributes to the fusion                                                                                             |
| `jeap.context.search.default-limit`            | `10`    | Results when the caller asks for no limit                                                                                                            |
| `jeap.context.search.max-limit`                | `50`    | Upper bound of the results a caller may ask for                                                                                                      |
| `jeap.context.search.max-snippet-chars`        | `2000`  | Upper bound of the content returned per result                                                                                                       |
| `jeap.context.search.max-read-lines`           | `2000`  | Upper bound of the lines one `read_file` call returns                                                                                                |
| `jeap.context.search.common-term-percent`      | `10`    | A query term in more than this percentage of all indexed chunks is left out of the keyword search; 1 to 100, 100 keeps every term                    |
| `jeap.context.search.max-lexical-terms`        | `12`    | Upper bound of the terms of one keyword search, the rarest first; at least 1                                                                         |
| `jeap.context.search.typo-tolerance`           | `true`  | Replace a query word no chunk contains with the closest indexed term (`sequentail` with `sequential`); needs `pg_trgm`. With a model of several languages only in the keyword search: the semantic search embeds the query as written |
| `jeap.context.search.typo-max-word-chunks`     | `3`     | A query word in at most this many chunks may be a typo too; its correction is searched together with it. 0 to 20, 0 only for words no chunk contains |
| `jeap.context.search.typo-min-frequency-ratio` | `20`    | A word some chunks contain is corrected only to a term in at least this many times as many chunks; at least 2                                        |

A term is common when the share of the active chunks of all repositories that contain it exceeds
`common-term-percent`: in an index of jEAP repositories, `jeap` is in about 80% of the chunks and `import` in about
15%, and a search for them ranked chunks for how often they repeat the word. If every term of a query is common, the
two rarest are kept. The counts are refreshed in the background 30 seconds after a revision is published and at
startup if they were never counted; until then the keyword search uses at most `max-lexical-terms` terms in the
order of the query. During a run over all repositories, its publishes are counted once, after it has ended. Typo
tolerance corrects plain words of at least five letters within one edit (two for words of nine letters or more); a
word that no chunk contains is replaced, a word in a few chunks keeps them and is searched together with a much more
common correction. See [Architecture](architecture.md#search) for the other rules of search.

## Database

PostgreSQL with the `vector` extension (pgvector 0.8 or later, for iterative index scans), configured with the usual
`spring.datasource.*` properties. Flyway creates the schema and runs `CREATE EXTENSION IF NOT EXISTS vector`, which
needs the privilege to create extensions (on Aurora: `rds_superuser`) unless the extension already exists.

The extension `pg_trgm` is optional: it enables typo tolerance in search. Flyway tries to create it and continues if
the database user may not - `pg_trgm` is a trusted extension, so a superuser or a user with the `CREATE` privilege on
the database can; on a platform that creates the extensions, request it there like `vector`. The service creates the
trigram index over the stored terms itself, at startup and after every count of the terms, as soon as the extension
is there. Without it, the service logs a warning at startup, and at most once a minute when a search could not correct a
word, and searches without typo tolerance; set `jeap.context.search.typo-tolerance=false` where it is not wanted.

## Security and MCP

The REST API and the MCP endpoint are jEAP OAuth2 resource servers. An instance configures at least:

```yaml
jeap:
  security:
    oauth2:
      resourceserver:
        system-name: <system-name>
        authorization-server:
          issuer: <issuer URL of the authorization server>
  mcp:
    security:
      resource-uri: https://<host>/<context-path>/mcp
```

`system-name` is required: authorization uses semantic roles, which are only evaluated when it is set. See
[Security](security.md) for the roles and [MCP](mcp.md) for the endpoint.
