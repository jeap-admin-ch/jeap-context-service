# jEAP Context Service

The jEAP Context Service indexes the source code, documentation and configuration of configured Git repositories
and makes them searchable for AI agents over MCP.

- The service indexes UTF-8 files selected by the configured include and exclude patterns. Java, TypeScript,
  Markdown, YAML and Terraform have structure-aware chunkers. Skipped files are counted by reason.
- **Hybrid search**: semantic search with a local embedding model (CPU, no hosted AI service) and keyword search
  that understands identifiers, fused by reciprocal rank fusion, in PostgreSQL with pgvector.
- **Code navigation**: definitions, references and call graphs of Java, JavaScript and TypeScript - heuristic, by
  name within a repository, and labelled as such.
- **Consistent and incremental**: a repository is reindexed into a new revision that becomes visible only when
  complete; unchanged files are taken over without parsing or embedding them again.
- The admin API requires OAuth. MCP readers use a distinct read role. Instances serving public content can enable anonymous MCP access.
- Repositories can be grouped into corpora for search, statistics and indexing metrics. PostgreSQL distributes scheduled and manual indexing jobs across replicas.

## Documentation

| Topic                                               | Contents                                                                                        |
|-----------------------------------------------------|-------------------------------------------------------------------------------------------------|
| [Getting started](docs/getting-started.md)          | Tutorial: run an instance locally, index a repository and search it over MCP                    |
| [Connect an agent](docs/connect-an-agent-how-to.md) | Connecting Claude Code or another MCP client to an instance                                     |
| [Operations](docs/operations.md)                    | Starting indexing and discovery, reading the status, adding and removing repositories, failures |
| [Architecture](docs/architecture.md)                | How indexing and search work, the modules, ports and adapters and the rules they follow         |
| [Design rationale](docs/design-rationale.md) | Search evaluation, model and storage decisions from the architecture study |
| [Configuration](docs/configuration.md)              | The configuration properties of an instance                                                     |
| [MCP](docs/mcp.md)                                  | The MCP tools, their parameters and results                                                     |
| [Security](docs/security.md)                        | The semantic roles and how repository content is handled                                        |
| [Observability](docs/observability.md)              | The meters of indexing and search, and what to alarm on                                         |

## Building it

```bash
./mvnw verify
```

Java 25, a Docker daemon and access to github.com are required. See [AGENTS.md](AGENTS.md) for the code layout,
further build commands, the test setup and running the service from the IDE.

## Changes

This library is versioned using [Semantic Versioning](http://semver.org/) and all changes are documented in
[CHANGELOG.md](./CHANGELOG.md) following the format defined in [Keep a Changelog](http://keepachangelog.com/).

## Note

This repository is part of the open source distribution of jEAP. See [github.com/jeap-admin-ch/jeap](https://github.com/jeap-admin-ch/jeap)
for more information.

## License

This repository is Open Source Software licensed under the [Apache License 2.0](./LICENSE).
