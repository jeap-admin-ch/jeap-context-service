# Changelog

This project follows [Keep a Changelog](https://keepachangelog.com/en/1.0.0/) and
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [3.4.0] - 2026-12-31

### Dependencies
- **ch.admin.bit.jeap:jeap-spring-boot-parent**: 44.6.1 → 44.7.0 (minor)

## [3.3.1] - 2026-12-30

### Dependencies
- **ch.admin.bit.jeap:jeap-spring-boot-parent**: 44.6.0 → 44.6.1 (patch)

## [3.3.0] - 2026-12-30

### Dependencies
- **ch.admin.bit.jeap:jeap-spring-boot-parent**: 44.5.0 → 44.6.0 (minor)

## [3.2.0] - 2026-12-30

### Dependencies
- **ch.admin.bit.jeap:jeap-spring-boot-parent**: 44.2.0 → 44.5.0 (minor)

## [3.1.0] - 2026-12-23

### Dependencies
- **ch.admin.bit.jeap:jeap-spring-boot-parent**: 44.1.0 → 44.2.0 (minor)

## [3.0.0] - 2026-12-22

### Added

- Configurable pooling (`mean`, `cls`), query and passage prefixes and languages of the embedding model.
- granite-embedding-107m-multilingual, the recommended model for German and English content, as the artifact
  `ch.admin.bit.jeap:jeap-embedding-model-granite-embedding-107m-multilingual`.
- The descriptions of `query_codebase` and `search_documentation` name the languages of the model.

### Changed

- **Breaking:** the default model all-MiniLM-L6-v2 comes from `ch.admin.bit.jeap:jeap-embedding-model-all-minilm-l6-v2`:
  instances embed their content again once, see docs/operations.md#upgrade-from-200-to-300.
- The startup fails if the model's dimensions differ from the configuration or the database schema.
- A change of the pooling or the passage prefix re-embeds every file.
- With a multilingual model, the typo correction applies to the keyword search only.

## [2.0.0] - 2026-12-22

### Dependencies
- **ch.admin.bit.jeap:jeap-spring-boot-parent**: 43.4.0 → 44.1.0 (major)

## [1.0.0] - 2026-12-20

### Dependencies
- **ch.admin.bit.jeap:jeap-spring-boot-parent**: 42.2.0 → 43.4.0 (major)
- **com.microsoft.onnxruntime:onnxruntime**: 1.21.1 → 1.32.0 (minor)
- **ai.djl.huggingface:tokenizers**: 0.36.0 → 0.41.0 (minor)
- **com.nimbusds:nimbus-jose-jwt**: 10.9.1 → 10.11.1 (minor)

## [0.2.0] - 2026-12-16

### Changed

- `jeap.context.indexing.removal-grace` now defaults to `15m` (previously `0s`). The grace period starts when
  discovery first finds a repository or source missing. Set `0s` for immediate removal.
- `query_codebase`, `search_documentation` and `get_statistics` return `CORPUS_NOT_FOUND` for an unknown corpus.
  A blank `corpus` leaves results unrestricted.

### Fixed

- Scheduled runs survive worker restarts. A failed scheduled run no longer prevents workers from processing
  queued jobs. Shutting down releases outstanding claims so another replica can take over.
- Workers claim only repositories they know. Jobs submitted through a stale catalog are checked again even
  with scheduled indexing disabled. Removing the last outstanding job completes its batch.
- Replicas take over overdue removals and retry cleanup after discovery failures or busy repositories.
  A repository confirmed present during a partial discovery gets a fresh grace period if it disappears again.
- Replicas refresh source reports and the `jeap.context.discovery.repositories` gauge from PostgreSQL.
  Overlapping pages count each repository once and prefer the entry with a usable clone URL.

## [0.1.0] - 2026-12-14

### Added

- Initial Context Service release with a Spring Boot web application, a reusable service instance and a
  [local PostgreSQL and pgvector setup](docs/getting-started.md).
- Repository configuration and automatic discovery for GitHub organisations and Bitbucket projects.
  Private repositories support GitHub App credentials and access tokens.
- Scheduled and REST-triggered indexing with a shared PostgreSQL queue, recoverable leases, per-repository
  limits and metrics. Failed runs leave the previous revision available.
- Structure-aware chunking, local all-MiniLM-L6-v2 embeddings and incremental reuse of unchanged files.
- Hybrid search across code and documentation with corpus filters, exact identifier matching and optional
  typo correction through PostgreSQL `pg_trgm`.
- [MCP tools](docs/mcp.md) for search, file access, statistics, definitions, references and call graphs.
  Public instances can allow anonymous MCP access. Administration requires OAuth.

### Changed

- For [upgrades from the Indexing Service PoC](docs/operations.md#upgrade-an-indexing-service-poc-instance),
  configuration moves to `jeap.context.*` and the [OAuth roles](docs/security.md) use `contextrepositories`
  and `contextindex`. Stop the old workers before starting the Context Service.
- Discovered repository IDs include a source prefix. The next full run indexes repositories under their new IDs.
  `GET /api/sources` identifies each source by `kind` and `name`, replacing `githubOrganisation`.
- File selection uses [include and exclude patterns](docs/configuration.md). Setting `exclude-patterns`
  replaces the defaults. Changes to file selection or the embedding model can trigger reindexing.
- `query_codebase` excludes tests by default unless the question concerns testing. Code navigation covers
  main code only.

### Dependencies

- jEAP Spring Boot parent 42.2.0 manages the MCP starter and Spring AI versions.
