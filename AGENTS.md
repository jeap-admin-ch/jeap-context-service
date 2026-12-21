# AGENTS.md

Guidance for coding agents working on this repository. To *use* the service, read [README.md](README.md) and
[docs/](docs/) instead.

The jEAP Context Service indexes the source code, documentation and configuration of Git repositories (configured
ones, and those of configured GitHub organizations and Bitbucket projects) into PostgreSQL with pgvector, and makes
them searchable for AI agents over MCP. Downstream projects build an instance on `jeap-context-service-instance`
([docs/configuration.md](docs/configuration.md)). [docs/architecture.md](docs/architecture.md) has the modules, the
architecture rules and the design decisions.

## Build and test

```bash
./mvnw verify    # full build with all tests
```

- The build needs Docker and access to github.com. The ITs run against PostgreSQL with pgvector in Testcontainers
  (`pgvector/pgvector:pg17`; `-Dpgvector.image=<registry>/pgvector/pgvector:pg17` selects a registry mirror), and
  `RealRepositorySmokeIT` indexes a public GitHub repository end to end.
- Behind a proxy, set `https_proxy` (and `no_proxy`) in the environment as for curl or git. `EnvironmentProxy`
  passes them on to the JVM, which does not read these variables itself.
- `BitbucketSmokeTest` runs against a real Bitbucket server only with `-Dbitbucket.smoke=true` (see its Javadoc).
- `EmbeddingEvaluationIT` runs only with `-Dembedding.evaluation=true`
  (`./mvnw verify -pl jeap-context-web -Dit.test=EmbeddingEvaluationIT -Dembedding.evaluation=true`). It downloads
  the candidate models once into `~/.cache/jeap-context-service/models` and writes
  `target/embedding-evaluation/report.md`.
- To run the application from the IDE, `compose.yaml` starts PostgreSQL with pgvector, and
  [docs/getting-started.md](docs/getting-started.md) shows a complete local setup.

## Architecture rules

Ports and adapters, one auto-configuration per module. The full rules are in "Rules" in
[docs/architecture.md](docs/architecture.md). The ones most easily broken:

- **The domain depends on no adapter and no infrastructure library.** Spring AI's `EmbeddingModel` is the one
  framework type it uses as a port. An adapter never depends on another adapter.
- **Every port has exactly one adapter.** A new public interface in `...domain.port` is a port, and
  `IndexingServiceWiringIT` fails until an adapter module provides it. A value a port hands back is nested inside
  it.
- **Chunking strategies are plugins, not ports** (`ContentChunker` beans, chosen by `ChunkingStrategies`).

## Rules for the code

- **Queries see only published revisions.** Every read joins `repository_state.active_revision_id`. A run writes a
  new revision, and `IndexRepository.publish` switches to it and removes all others in one transaction. Do not
  write into the active revision.
- **A chunking strategy must cover every line.** It returns sections; `ChunkingStrategies` merges, splits and fills
  the gaps. If a strategy's output for the same file changes, raise its `version()`. Otherwise files are reused from
  revisions chunked the old way.
- **Test code is a content kind of its own** (`FileClassifier`). Search leaves it out by default through the shared
  restriction (`SearchFilters.excludeTests`), and code navigation does not cover it (`SymbolExtraction.covers`). If
  the classification of a path changes, raise `FileClassifier.VERSION`. If which files have symbols changes, raise
  `SymbolExtraction.SCOPE_VERSION`. Reused files then get their new content kind or lose their symbols on the next
  run, without being embedded again.
- **All retrieval paths use the same restrictions** (`PgvectorChunkRetrieval.restriction`). A new filter goes there,
  never into one path only: a filter applied to one path leaks results through the other.
- **Embeddings and lexical data live in one table** (`chunk`) and are written in one transaction. This is
  deliberately not Spring AI's `PgVectorStore` ([docs/architecture.md](docs/architecture.md)).
- **Only known repositories exist** for the API and the tools: configured or discovered, as `RepositoryCatalog`
  knows them. Never read `IndexingProperties.repositories()` for that. A repository id from a caller is checked
  against the catalog before it reaches a query.
- **A failed discovery never shrinks the catalog and never deletes.** A source that cannot be listed completely keeps
  its last listing, and nothing is removed after a discovery in which a source failed. A repository's index is
  deleted at runtime, in batches, never in a migration.
- **Security.** The REST API declares semantic roles with `@PreAuthorize("hasRole('<resource>', '<operation>')")`.
  Every MCP tool needs an explicit `@PreAuthorize`, or the starter fails the startup. Document a new role in
  [docs/security.md](docs/security.md).
- **MCP results are bounded by the tools themselves.** The starter rejects a result above its size limit instead of
  truncating it.
- **Configuration.** Use `@ConfigurationProperties("prefix")`, never `ignoreUnknownFields = false`. Check the values
  that matter explicitly, so that a configuration error fails the startup instead of the first request.
- **API objects.** A type crossing the REST API boundary is named after what it represents, with a `Dto` suffix.
- **Jackson 3 only.** Use the `tools.jackson` group and packages, never `com.fasterxml.jackson`.

## Tests

- Unit tests are `*Test`. All ITs (`*IT`) live in `jeap-context-web`. Except `RealRepositorySmokeIT`,
  `AnonymousMcpIT` and `EmbeddingEvaluationIT` (its own context and database, to switch the embedding model), they
  extend `IndexingIntegrationTestBase`: one shared context, pgvector container and set of
  fixture repositories (`Fixtures`, real Git repositories cloned over `file://`), the deterministic
  `HashingEmbeddingModel`, and really signed tokens from the MCP starter's test support.
- A test that changes a fixture repository uses its own (see `IndexLifecycleIT`).
- The sources are discovered from stand-ins for the GitHub API and a Bitbucket server (`GitHubStub`,
  `BitbucketStub`, repositories in `DiscoveryFixtures`). A test that changes their answer restores it (see
  `RepositoryDiscoveryIT`, `BitbucketDiscoveryIT`).
- Measure a change to the embedding model, its inputs or the ranking with `EmbeddingEvaluationIT`, on the bilingual
  set in `jeap-context-web/src/test/resources/embedding-evaluation/`. Its content is fictional and, apart from the
  German strings of a few tests, the only German in the repository (its `README.md` says why).
