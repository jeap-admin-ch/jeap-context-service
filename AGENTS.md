# AGENTS.md

This file provides guidance to coding agents when working with code in this repository.

## Project Overview

The jEAP Context Service indexes the source code, documentation and configuration of configured Git repositories,
and of the repositories of configured GitHub organisations and Bitbucket projects, into PostgreSQL with pgvector and
makes them searchable for AI agents over MCP. Downstream projects create their own instances by depending on
`jeap-context-service-instance` and adding configuration - see `docs/configuration.md`.
The design decisions are documented in `docs/architecture.md`.

Built on Java 25, `jeap-spring-boot-parent` (Spring Boot 4), Spring AI 2 (`EmbeddingModel`, MCP annotations) and
`jeap-spring-boot-mcp-starter`.

## Build Commands

```bash
# Build everything, including the Testcontainers integration tests (needs a running Docker daemon)
./mvnw verify

# Build without tests
./mvnw install -Dmaven.test.skip=true

# One integration test class
./mvnw verify -pl jeap-context-web -Dit.test=IndexingIT

# End-to-end test against a real GitHub repository (needs github.com; https_proxy/no_proxy from the environment
# are passed on to the JVM by EnvironmentProxy)
./mvnw verify -pl jeap-context-web -Dit.test=RealRepositorySmokeIT

# Regenerate the third-party license list after a dependency change. The whole reactor has to be built first,
# and -Dlicense.force=true is not optional: without it the plugin answers "All files are up to date, skip goal
# execution" and leaves the list as it was.
./mvnw -Dmaven.test.skip=true install
./mvnw org.codehaus.mojo:license-maven-plugin:aggregate-add-third-party -Dlicense.force=true
```

The build needs Java 25, a Docker daemon and access to github.com: the integration tests run against PostgreSQL with
pgvector in a container (`pgvector/pgvector:pg17`). Use `-Dpgvector.image=<registry>/pgvector/pgvector:pg17` to select a registry mirror. Most use a deterministic stand-in for the
embedding model and local fixture repositories; the real model is tested from the classpath. `RealRepositorySmokeIT`
indexes a public GitHub repository end to end. Behind a proxy, set `https_proxy` (and `no_proxy`) in the environment
as for curl or git - the tests pass it on to the JVM, which does not read these variables itself.

### Running from the IDE

`compose.yaml` starts PostgreSQL with pgvector on port 5432 (database, user and password `indexing`):

```bash
docker compose up -d
```

Then start `ch.admin.bit.jeap.context.web.ContextServiceApplication` from `jeap-context-web` with the datasource
(`spring.datasource.url=jdbc:postgresql://localhost:5432/indexing`, user and password `indexing`), the repositories
and the security of an authorization server (see `docs/configuration.md`). `docs/getting-started.md` shows a complete
local setup with the jEAP OAuth mock server as authorization server. An instance - a project depending on
`jeap-context-service-instance` - carries this configuration for a real deployment.

## Code layout

Ports and adapters, one auto-configuration per module - see `docs/architecture.md`:

- `jeap-context-domain/` - `IndexingProperties` (`jeap.context.*`), `catalog/` (`RepositoryCatalog` - the known
  repositories: configured ones and those discovered from the sources, removal of those gone -, `CatalogBuilder`,
  `RepositoryIds`), `ingest/` (what happens to one file:
  `FilePolicy` with `SkipReason`, `FileClassifier`, the `ContentChunker` plugin point and `ChunkingStrategies`,
  `GenericTextChunker`, `IdentifierTerms`; `ingest/structure/` the dependency-free strategies), `indexing/`
  (`IndexingService` - one run with its limits and reuse -, `IndexingJobs`, `IndexingSchedule`, `RepositoryOverview`),
  `navigation/` (`CodeNavigation`: definitions, references, call graphs by name), `search/`
  (`HybridSearchService`, `SearchQuery` - repository ids and placeholder values in a query -, `LexicalTerms` - the
  keyword terms by their frequency -, `TypoCorrection` - unknown or rare words corrected to a close, common stored
  term -, `TermStatistics` - counting the frequencies after a publish -, `ReciprocalRankFusion` with the per-file
  cap), and
  `port/` with every interface the domain needs. Depends on no adapter and no infrastructure library; Spring AI's
  `EmbeddingModel` is the one framework type used as a port.
- `jeap-context-git/` - `JGitRepositorySnapshots`: shallow, **bare** clone; files are read from the object
  database, size checked before loading; an empty repository is reported as such. Nothing of a repository is written to
  disk as a file. `GitRepositoryDiscovery`: the one adapter of `RepositoryDiscovery`, dispatching by the kind of
  source to `GitHubListing` (a GitHub organisation, as an app, with a token or public) and `BitbucketListing` (a
  Bitbucket project, with a `bitbucket-token` or anonymously). Credentials (`GitCredentials`): `GitHubAppClient` (JWT
  signed with Nimbus JOSE+JWT, PEM key read with BouncyCastle, installation tokens shared by cloning and discovery)
  with `GitHubAppCredentialsProvider` for JGit, plain tokens, and Bitbucket tokens sent as a Bearer header
  (`transportConfig`, only towards their server).
- `jeap-context-treesitter/` - `TreeSitterChunker`, `TreeSitterSymbolExtractor` and their rules for Java,
  JavaScript, TypeScript and TSX.
- `jeap-context-persistence/` - `JdbcIndexRepository` (lease, revisions, files, status, term frequencies, batched
  removal of a repository), `JdbcCatalogStore` (listings of the sources, missing repositories) and
  `PgvectorChunkRetrieval` (semantic, lexical and exact-identifier SQL with one shared restriction builder). Schema
  in `db/migration` (Flyway).
- `jeap-context-embedding/` - `OnnxEmbeddingModel`, a Spring AI `EmbeddingModel` on ONNX Runtime (no PyTorch),
  loading all-MiniLM-L6-v2 from the classpath (LangChain4j's model jar, used as a resource only); steps back if the
  application defines its own `EmbeddingModel` (the integration tests do).
- `jeap-context-metrics/` - `MicrometerIndexingMetrics`; the meters are listed in `docs/observability.md`.
- `jeap-context-mcp/` - `IndexingTools`, `NavigationTools` and the MCP server defaults.
- `jeap-context-web/` - `ContextServiceApplication`, `IndexingWebSecurityConfiguration`, the REST API under
  `web/api`, and all integration tests.
- `jeap-context-service-instance/` - POM-only module for downstream instances.

## Conventions

- **Queries see only published revisions.** Every read joins `repository_state.active_revision_id`. A run writes a
  new revision and `IndexStore.publish` switches to it and deletes all others in one transaction. Do not write
  into the active revision.
- **A chunking strategy must cover every line.** It returns sections; `ChunkingStrategies` merges, splits and fills
  the gaps. If a strategy's output for the same file changes, raise its `version()` - otherwise files are reused
  from revisions chunked the old way.
- **Test code is a content kind of its own** (`FileClassifier`), left out of search by default through the shared
  restriction (`SearchFilters.excludeTests`) and not covered by code navigation: its symbols are neither extracted
  nor copied (`SymbolExtraction.covers`). If the classification of a path changes, raise `FileClassifier.VERSION`;
  if which files have symbols changes, raise `SymbolExtraction.SCOPE_VERSION` - reused files then get their new
  content kind or lose their symbols on the next run, without being embedded again.
- **Every port has exactly one adapter.** A new public interface in `...domain.port` is a port, and
  `IndexingServiceWiringIT` fails until an adapter module provides it; a value a port hands back is nested inside it.
- **All retrieval paths use the same restrictions** (`PgvectorChunkRetrieval.restriction`). A new filter goes there, never
  into one path only - a filter applied to one path leaks results through the other.
- **Embeddings and lexical data live in one table** (`chunk`) and are written in one transaction - deliberately not
  Spring AI's `PgVectorStore`, see `docs/architecture.md`.
- **Only known repositories exist** for the API and the tools - configured or discovered, as `RepositoryCatalog`
  knows them; never read `IndexingProperties.repositories()` for that. A repository id from a caller is checked
  against the catalog before it reaches a query.
- **A failed discovery never shrinks the catalog and never deletes**: a source that cannot be listed completely keeps
  its last listing, and nothing is removed after a discovery in which a source failed. Deleting a repository's index
  happens at runtime, in batches, never in a migration.
- **Security**: the REST API declares semantic roles with `@PreAuthorize("hasRole('<resource>', '<operation>')")`;
  every MCP tool needs an explicit `@PreAuthorize` (the starter fails the startup otherwise). Document a new role
  in `docs/security.md`.
- **MCP results are bounded by the tools themselves**: the starter rejects results above its size limit instead of
  truncating them.
- **Configuration**: `@ConfigurationProperties("prefix")`, never `ignoreUnknownFields = false`. Check the values
  that matter explicitly, so that a configuration error fails the startup instead of the first request.
- **API objects**: a type crossing the REST API boundary is named after what it represents with a `Dto` suffix.
- **Tests**: unit tests (`*Test`) and integration tests (`*IT`) on `IndexingIntegrationTestBase`: one shared
  context, pgvector container and set of fixture repositories (`Fixtures`, real Git repositories cloned via
  `file://`), the deterministic `HashingEmbeddingModel`, and really signed tokens from the MCP starter's test support.
  A test that changes a fixture repository uses its own (see `IndexLifecycleIT`). The test sources are discovered from
  stand-ins for the GitHub API and a Bitbucket server (`GitHubStub`, `BitbucketStub`, repositories in
  `DiscoveryFixtures`); a test that changes their answer restores it (see `RepositoryDiscoveryIT`,
  `BitbucketDiscoveryIT`). `BitbucketSmokeTest` runs against a real Bitbucket server only with
  `-Dbitbucket.smoke=true`.
- **Where Jackson is needed it is Jackson 3**: the `tools.jackson` group and packages, never `com.fasterxml.jackson`.
