# Architecture

The Context Service is built as **ports and adapters**, like the jEAP doc service: the domain in the centre holds
the model and the logic of indexing and search and declares the *ports* it needs as interfaces; the adapters
around it implement them or drive the domain.

```mermaid
flowchart LR
    Operator[Operator] -->|REST /api| Web
    Agent[Agent / MCP client] -->|MCP /mcp| Mcp
    subgraph Adapters
        Web[jeap-context-web<br/>driving adapter]
        Mcp[jeap-context-mcp<br/>driving adapter]
        Git[jeap-context-git<br/>driven adapter]
        Persistence[jeap-context-persistence<br/>driven adapter]
        Embedding[jeap-context-embedding<br/>driven adapter]
        TreeSitter[jeap-context-treesitter<br/>chunking plugin]
        Metrics[jeap-context-metrics<br/>driven adapter]
    end
    Web --> Domain[jeap-context-domain<br/>model, services, ports]
    Mcp --> Domain
    Domain -.->|RepositorySnapshots, RepositoryDiscovery| Git
    Domain -.->|IndexRepository, ChunkRetrieval, SymbolRepository, CatalogStore| Persistence
    Domain -.->|EmbeddingModel| Embedding
    Domain -.->|IndexingMetrics| Metrics
    TreeSitter -.->|ContentChunker, SymbolExtractor| Domain
    Git --> Remote[(Git remote)]
    Git --> GitHub[(GitHub API,<br/>Bitbucket REST API)]
    Persistence --> Db[(PostgreSQL + pgvector)]
```

## Modules

| Module                           | Role            | Contents                                                                                                                                                  |
|----------------------------------|-----------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------|
| `jeap-context-domain`           | domain          | Configuration, the repository catalog, file policy and chunking, the indexing run and jobs, hybrid search, the ports                                      |
| `jeap-context-git`              | driven adapter  | `RepositorySnapshots` with JGit: shallow, bare clones read from the object database; `RepositoryDiscovery` over the GitHub API and the Bitbucket REST API |
| `jeap-context-persistence`      | driven adapter  | `IndexRepository`, `ChunkRetrieval` and `CatalogStore` with JDBC on PostgreSQL/pgvector, Flyway migrations                                                |
| `jeap-context-embedding`        | driven adapter  | Spring AI `EmbeddingModel` on ONNX Runtime (all-MiniLM-L6-v2 by default)                                                                                  |
| `jeap-context-metrics`          | driven adapter  | `IndexingMetrics` with Micrometer                                                                                                                         |
| `jeap-context-mcp`              | driving adapter | The MCP tools, on the jEAP MCP starter, and the MCP server defaults                                                                                       |
| `jeap-context-web`              | driving adapter | The Spring Boot application: REST API and its security; assembles all modules                                                                             |
| `jeap-context-service-instance` | packaging       | POM-only module a project depends on to create its own instance                                                                                           |

## Rules

- **The domain depends on no adapter, no driver and no infrastructure library.** What it needs from outside is an
  interface in `ch.admin.bit.jeap.context.domain.port`. The one framework type it uses as a port is Spring AI's
  `EmbeddingModel` - the abstraction the plan chose for the model.
- **A value a port hands back is nested inside the port** (`RepositorySnapshots.Snapshot`, `Entry`): every public
  top-level interface in the port package is a port, and `IndexingServiceWiringIT` checks that each has exactly one
  adapter in the assembled application.
- An adapter depends on the domain, never on another adapter.
- **A chunking strategy is a plugin, not a port.** `ContentChunker` is in the domain; there is one per strategy. The
  dependency-free ones (Markdown, YAML, JSON, XML, CSS, Dockerfile, HCL) are in the domain, Tree-sitter - a native
  library - in its own module. `ChunkingStrategies` injects every bean of the type, chooses by file, and falls back
  to generic chunking when a strategy fails. A further language is a further bean. `SymbolExtractor` is the same kind
  of plugin for code navigation: definitions and references, stored per revision and resolved by name when they are
  looked up (`CodeNavigation`), so that a change in one file never leaves a stale resolution in another.
- **Each module contributes one auto-configuration** (`META-INF/spring/...AutoConfiguration.imports`); the
  application class only scans the web module. An instance provides its configuration and gets the wiring.
- The embedding model's auto-configuration steps back when the application defines its own `EmbeddingModel` - the
  tests use a deterministic stand-in.

## How indexing works

1. Repositories are configured one by one (`jeap.context.repositories`), or discovered from GitHub organisations
   and Bitbucket projects (`jeap.context.sources`) at startup and before every run over all repositories - see
   [Repository catalog](#repository-catalog).
2. An operator starts indexing through the REST API: `POST /api/repositories/{id}/indexing` (one) or
   `POST /api/repositories/indexing` (all), role `@contextrepositories_#index`; the schedule does the same every night. The
   request answers `202` at once (see [Operations](operations.md)). PostgreSQL stores one queue entry per repository. Each replica claims work with `FOR UPDATE SKIP LOCKED`, renews its lease and checks ownership at publication. A batch records its completion across replicas.
3. A run clones the configured branch shallow and bare, reads every file within the limits, splits text into chunks
   at line boundaries, embeds them and writes files and chunks into a new revision. Only when everything is written
   is the revision published; the previous one is removed in the same transaction. A failed run leaves the previous
   revision as it was. A commit that is already indexed is not indexed again (unless `force=true`).
4. `GET /api/repositories` and `GET /api/repositories/{id}` report the status; agents search and read through the
   [MCP tools](mcp.md).

Indexing is an operator's action and retrieval an agent's: the MCP endpoint offers no tool that changes the index,
and the REST API needs roles of its own (see [Security](security.md)).

## Repository catalog

Which repositories exist is decided by the **catalog** (`RepositoryCatalog`), not by the configuration directly:
the repositories listed in `jeap.context.repositories`, and those discovered from the sources in
`jeap.context.sources` - GitHub organisations and Bitbucket projects. Every list of repositories (the run over all, the status, the
statistics, the repository ids a query names) and every check of a repository id from a caller goes through it: a
repository it does not know is neither indexed, nor listed, nor searched, even while its index is still in the
database.

```mermaid
flowchart LR
    Config[jeap.context.repositories] --> Catalog
    Sources[jeap.context.sources] --> Discovery
    Discovery[RepositoryDiscovery<br/>GitHub API, Bitbucket REST API] -->|listing| Catalog[RepositoryCatalog]
    Catalog -->|listing| Store[(discovery_source<br/>discovered_repository)]
    Store -->|at startup| Catalog
    Catalog --> Jobs[IndexingJobs, RepositoryOverview,<br/>HybridSearchService, tools, API]
    Catalog -->|missing for removal-grace| Removal[IndexRepository.remove]
```

**Discovery.** `RepositoryDiscovery` (adapter `GitRepositoryDiscovery`) lists all repositories of a source, or
fails: a page that could not be read, a page link to another host, fewer repositories than GitHub reported, a
Bitbucket page that does not lead to the next one fail the whole listing - a repository must never be taken for gone
because a page was missing. The port has one adapter for both kinds of source, which checks at startup that each
source's credentials exist and fit it, and dispatches by kind to two package-private listings sharing its HTTP client:

- `GitHubListing`, for a GitHub organisation: as a GitHub App the repositories of the app's installation on the
  organisation (`GET /orgs/{org}/installation`, then `GET /installation/repositories`), with a token as the token's
  owner, without credentials the public repositories (`GET /orgs/{org}/repos`). The app's JWT, the installation
  lookup and the token cache are shared with cloning (`GitHubAppClient`), so listing and cloning use the same
  installation token.
- `BitbucketListing`, for a project of a Bitbucket server: `GET /rest/api/latest/projects/{key}/repos`, page by page
  following `nextPageStart`, with a `bitbucket-token` as `Authorization: Bearer` or anonymously. A repository's name is
  its slug, its clone URI the `http` clone link (without the user name Bitbucket puts into it for an authenticated
  caller); no default branch, so it is cloned at the remote's `HEAD`. The same token reaches Git as an additional HTTP
  header (`GitCredentials.transportConfig`, a JGit `TransportConfigCallback` on the fetch and on listing the remote's
  refs), only towards the server it is configured for.

The adapter reports what the source holds (`RepositoryDiscovery.Found`): the repositories that can be cloned, and
those that cannot - not Git, not `AVAILABLE`, no clone link over HTTP -, which the catalog reports as skipped without
storing them. Filtering is the domain's business.

The catalog (`CatalogBuilder`) merges the listings with the static list: configured repositories first with their
ids, then each source in the order of the configuration, its repositories by name. A listed repository is left out if
it is archived or a fork (unless the source includes them), if its name does not pass the source's glob patterns, or
if its id - the source's prefix (its `id-prefix`, or its name as a slug) and the name as a lower-case slug
(`RepositoryIds`) - is taken: by a configured repository, by an earlier source with the same prefix, or by an earlier
name of the same source. Since the id carries the source, ids collide across sources only where their prefixes are
the same. Sorting by name makes the winner of a collision independent of the order the API lists in. A discovered repository becomes an
`IndexingProperties.Repository` like a configured one - its clone URL from the API, the default branch, the source's
credentials and file patterns -, so the indexing run does not know where a repository came from.

Discovery runs in the background at startup (`ApplicationReadyEvent`), before every run over all repositories, and on
demand, one discovery at a time. Each successful discovery replaces the source listing in a single transaction.
PostgreSQL stores the listing timestamp in `discovery_source`, the cloneable repositories in `discovered_repository`
and the names and reasons for skipped clones in `unavailable_repository`. A restart can recover the listing while the
source is unavailable and apply changed repository filters to the stored entries.
Each replica loads the stored listings at startup and refreshes them from PostgreSQL every minute, including while
its indexing workers are idle. A
failed listing keeps the last one; if another instance has stored a newer one since, that one is taken over. A
listing without any repository, of a source whose last listing - stored or held - had some, counts as failed: a
revoked token or a removed installation answers with an empty list, not with an error, and must not empty the source.

**Removal.** After a discovery in which every source was listed, the indexed repositories the catalog does not know
(`IndexRepository.indexedRepositoryIds` minus the catalog) are recorded in `missing_repository` with the time they
were first missed (`CatalogStore.markMissing`, by the clock of the database), and those missing for longer than
`jeap.context.indexing.removal-grace` are removed; a repository known again is forgotten there. While a repository
waits for the end of its grace period, the catalog schedules a discovery for then. The grace period also covers
replicas with different configurations during a rolling deployment. Each worker restricts its PostgreSQL claim to
repository IDs in its local catalog. If the catalog changes between claiming and reading the configuration, the worker
returns the job to the queue. A repository's removal deletes its queue entry and ends the batch it was the last of (`IndexRepository.Removal`), and `IndexingJobs`
records the batch's metrics and counts the term frequencies again.

Every minute, each replica refreshes its catalog and checks for overdue removals and stored state for unknown
repositories without an absence mark. A stale replica can submit or finish a job after another replica has finished
discovery. A full discovery checks whether the repository is still missing before starting its grace period.
This check runs even when scheduled indexing is disabled.

If a source fails, discovery clears absence marks only for explicitly configured repositories and repositories
confirmed by successful sources. It creates no new marks and deletes no indexes. After a blocked removal or failed discovery at startup
or during cleanup, the catalog retries after one minute and doubles the delay on each failure up to one hour.

`IndexRepository.remove` takes the repository's lease - a
repository being indexed is removed after its run -, unpublishes its active revision in one statement, so queries no
longer see it, then deletes its chunks, references, symbols and files revision by revision in batches of 5000 rows,
each batch committed on its own, and its revisions and status last. No long transaction, no table lock, nothing in a
migration; a removal that stops halfway is completed by the next one, since the repository is still unknown.

**Empty repositories.** A repository without any commit cannot be fetched: the remote has no `HEAD` and no branch.
When a fetch fails, `JGitRepositorySnapshots` lists the remote's refs; if there are none, it reports an empty
repository (`RepositorySnapshots.EmptyRepositoryException`), and the run ends with the outcome `EMPTY` - no revision,
no failure, the lease released.

## Search

A query runs three retrieval paths over the chunks of the active revisions, all restricted by the same filters
(`PgvectorChunkRetrieval.restriction`), and fuses their result lists by reciprocal rank fusion:

- **Semantic**: the query's embedding against the chunks' (cosine distance, HNSW index).
- **Lexical**: PostgreSQL full-text search over the path, the heading path, the content and the *identifier terms* of
  a chunk. The terms are computed in Java (`IdentifierTerms`), because PostgreSQL's parser was made for prose: every
  run of letters and digits, the parts of camelCase and letter/digit compounds, and the **canonical form** of every
  compound - its parts in lower case without separators. `KeyReferenceCryptoService`,
  `key_reference_crypto_service` and `key-reference-crypto-service` all give `keyreferencecryptoservice`,
  `JAVA_TOOL_OPTIONS` gives `javatooloptions`, and a dotted name gives that of the whole and of each segment
  (`jeap.datasource.aws.failover-retry.enabled` also `failoverretry`). The query is split the same way.
  The query's terms are weighed by how common they are (`LexicalTerms`): a term that more than
  `jeap.context.search.common-term-percent` (10) of all active chunks contain is left out - `jeap` in an index of jEAP
  repositories is in 78% of them and ranked chunks for repeating it -, and if every term is that common, the two
  rarest are kept. At most `jeap.context.search.max-lexical-terms` (12) terms are searched for, the rarest first,
  numbers after words: the terms of a pasted stack trace matched 93% of the chunks and took seconds. The counts
  come from the table `term_frequency` (see below); before they were first counted, only the upper bound applies.
  Before the terms are weighed, a misspelled word is corrected (see *Typo tolerance* below).
- **Named files**, counted twice: the files the query names. A compound of at least two parts of at least two
  characters each is an identifier - `jEAP`, `OAuth2` or `S3` are words - and matches files whose name without
  extension has the same canonical form (`chunk.file_stem`), then those whose name starts with it and that contain it
  (`...Test`, `...Config`); a token with a known extension matches the file name (`chunk.file_name`,
  `application.yml`); a path (`src/main/resources/application.yml`) matches the end of a file's path at a directory
  boundary. The segments of a dotted name (`sequentialinbox` of `jeap.messaging.sequential-inbox.config-location`)
  match a file's name for equality only: as the start of a name, a segment matched every class of its library. A word
  without a case, digit or separator boundary (`keyreferencecryptoservice`) is no identifier, but it may still be a
  file's name written as one word: if it is the whole query, or has at least 16 characters, it matches
  `chunk.file_stem` for equality only. Both columns are filled from the path when a chunk is written and are indexed,
  so only the files named are read - never a substring of every path, which made a product name in every package path
  (`.../jeap/...`) rank whole repositories and read nearly every chunk.
- **Mentions**, at the end of the same list: the chunks that contain an identifier of the query as a whole - its
  canonical form is one of their terms (GIN index on `search_vector`) -, best text rank first. They find
  `SPRING_PROFILES_ACTIVE` in a README whose keyword rank is drowned by chunks repeating `spring`, `profiles` and
  `active`. The list keeps its limit, so mentions only fill what the named files leave. An identifier that more than
  100 chunks within the filters contain (`IllegalStateException`) has no mentions: it says nothing about what is
  looked for (`ChunkRetrieval.MAX_MENTION_CHUNKS`, counted with a capped count). When the query is a name or a few
  keywords and names no file that exists, mentions count twice like named files; beside a named file, and in a
  sentence of six words or more, they count a quarter as much (0.5) - else the documents mentioning a class would get
  nearly the boost of the class itself and outrank it again, and an identifier incidental to a question would decide
  its answer.

Two kinds of compounds are not taken for the names they look like (`SearchQuery`):

- A **repository id** of at least two words (`jme-crypto-example`) in the query says where to look, not what. It is
  neither an identifier, nor a file-stem word, nor a term - every README listing the repositories contains it -, but
  the semantic and lexical searches run once more, restricted to that repository, as two more lists of the fusion.
  Its chunks rise; other repositories stay in the results. A one-word id like `jeap` is an ordinary word.
- A **placeholder value** in a sentence - a quoted lower-case kebab or snake case value, as `'task-service'` in
  `There is no client registration with id 'task-service' configured.` - comes from someone's configuration, not from
  the code: it is a term of the lexical search only, so it no longer ranks `TaskService.java` first.

Of the fused list, the first results hold at most two chunks of one file, and one chunk of each content: a file
matching many times no longer fills the list, and the same README in two repositories is listed once. What this
leaves out moves down, behind the other results, and fills the list only if there are not enough others.

**Term frequencies.** The table `term_frequency` holds, for every term in at least five chunks, how many chunks of
the active revisions contain it, and `term_frequency_basis` how many active chunks there were. `TermStatistics` counts
them with `ts_stat` over `chunk.search_vector` (`IndexRepository.refreshTermFrequencies`) 30 seconds after a
revision is published - in the background, collecting the publishes in between - and at startup if they were never
counted. During a run over all repositories (nightly, or `POST /api/repositories/indexing`) its publishes are counted
once, 30 seconds after the final worker acknowledges the batch. Its runs are those it queued itself: a repository it skipped because it was
queued already belongs to the submission that queued it. A search reads the counts of its terms by primary key.
Counting reads every active chunk once: on Aurora with about 250,000 chunks it takes about 13 seconds, which is why
it is not done per publish of a run over all.

The count replaces the stored counts in one transaction, and in one statement it updates only the rows whose count
changed, adds the new terms and deletes the vanished ones - a full rewrite would grow the table and its trigram index
by a copy with every count until the next vacuum. Its lock (`SHARE ROW EXCLUSIVE`) makes concurrent counts of several
instances wait for each other, but not searches: a search during a count sees the previous counts and vocabulary
completely, never none or a part of them, and does not wait (`TypoToleranceIT`).

**Typo tolerance.** A word of the query that no active chunk contains (`sequentail`, `housekeping`) is replaced with
the stored term it was most likely meant to be (`TypoCorrection`), before the terms are weighed - a word no chunk
contains would otherwise count as the rarest term and be kept, matching nothing. A word that only a few chunks contain
(at most `typo-max-word-chunks`, default 3) may be a typo too - the same typo made once in some file would otherwise
switch the correction off. It is corrected only to a term that at least `typo-min-frequency-ratio` (default 20) times
as many chunks contain, and the correction is *added*: the keyword search looks for both (it matches any of its
terms), so the chunks with the word as written are still found. A rare specialist term without a much more common
neighbour within the edit distance stays as it is. Only plain words are corrected: letters only, at least five
characters, at most four per query; a number, a version or an error code that is not indexed is a real miss. The
database counts how many chunks contain each such word (on the chunks' full-text index, up to one more than the
limit, because `term_frequency` leaves out terms in fewer than five chunks) and proposes, for the words rare enough,
the ten stored terms most similar by trigrams (`pg_trgm`, `%` on a GIN index over `term_frequency.term`) of about the
word's length. Trigrams only find the candidates: a swap of two letters in a short word costs more than half of them
(`sequentail` and `sequential` have a similarity of 0.47). What decides is the edit distance, a swap of two
neighbouring letters counting as one edit - at most one edit for a word of up to eight characters, two for a longer
one; of the candidates within it the closest wins, then the most common. A replacement takes the word's place in the
lexical search and, with a model of one language, in the text the semantic search embeds; a model of several
languages (`jeap.context.embedding.languages`) embeds the query as written, since such a word is more likely one of
another language than a typo. An addition goes into the lexical search only, and the embedded text keeps the word as
written. The named files and mentions are looked up as the query was written: that list counts twice, and a guess
must not decide it. Corrections are logged at `DEBUG` (`TypoCorrection`).

`pg_trgm` is optional. The schema migration tries to create it and goes on if it cannot; the trigram index is
created at runtime, at startup and after every count of the terms, once the extension is there
(`IndexRepository.indexTermsForSimilarity`) - so an extension installed later is used without a migration; that the
index is missing is asked again every 10 seconds, that it is there every minute. Without it the service runs and
search works without typo tolerance. That is logged at startup, and a search that would have corrected a word logs a
warning at most once a minute while the extension or the index is missing or the lookup fails, so that a search
silently running without typo tolerance is seen (`jeap.context.search.typo-tolerance=false` where `pg_trgm` is not
wanted). The correction costs one query, and only for a query with a rare word; on a synthetic vocabulary of 290,000
terms it took
about 20 ms per word, and the index made a count of the terms about 1.7 seconds longer (3.0 instead of 1.3 seconds).
`jeap.context.search.typo-tolerance=false` switches it off.

The term extraction has a version (`IdentifierTerms.VERSION`), recorded per revision. When it changes, the next run
indexes every repository again; unchanged files are copied with their embeddings and only their terms are
recomputed. Likewise, a revision records a fingerprint of the file selection, limits, chunking and classification it
was indexed with, so a changed configuration takes effect on the next run, without a new commit.

### Test code

Every file has a **content kind**, derived from its path when it is indexed (`FileClassifier`): `source`,
`documentation`, `config` - or `test`, which comes first:

- every file below a directory named `test`, `tests`, `__tests__` or `e2e` - Maven's and Gradle's `src/test/`
  included, with its resources -, unless that directory is below `src/main/`;
- `*.spec.*` and `*.test.*` files of JavaScript and TypeScript (`ts`, `tsx`, `js`, `jsx`), wherever they are.

The main code of a test-support library (`jeap-messaging-infrastructure-kafka-test/src/main/java/.../test/...`,
`*-it/src/main/...`) stays source: it is the API developers use in their tests.

On an index of 89 jEAP repositories, test code was 44% of all chunks. Of 48 questions, only one had a test as its best
answer, yet tests took 27 of their 240 best-five places - `What is a process template` found a repository test second
and fourth. So
**search leaves test code out** by default - in every result list, through the shared restriction - and takes it in
only in three cases:

1. **The query is about testing** (`SearchQuery.aboutTesting`): one of its words, or a word of a camelCase name in it,
   is one of `test`, `tests`, `tested`, `testing`, `unittest`, `unittests`, `testen`, `teste`, `testet`, `getestet`,
   `junit`, `mockito`, `mock`, `mocks`, `mocked`, `mocking`, `testcontainers`, `wiremock`, `assertj`, `jest`,
   `jasmine`, `karma`, `vitest`, `cypress`, `playwright`, `e2e`, `assert`, `asserts`, `assertion`, `assertions`,
   `fixture`, `fixtures` (in any case), or is `IT` in upper case - a word of its own or the end of a name. So
   `@SpringBootTest`, `OrderServiceTest`, `SequentialInboxIT`, `MockMvc` and `WireMock` count, `latest`,
   `attestation` and `it` do not. A repository id in the query does not count.
2. **The caller asks for it**: `query_codebase` with `includeTests=true`.
3. **The caller asks for a content kind**: it alone decides - `contentKind=test` searches only test code,
   `documentation` never contains any.

When test code was left out, the search also counts what it would have offered (`HybridSearchService.TestsLeftOut`):
the keyword search and the exact match run once more, restricted to test code within the same filters, and their
fusion gives at most 20 test chunks and the files of the best three. No vector search and no embedding: the hint
costs two queries on the full-text and file-name indexes - on the fixtures of the integration tests 2.6 ms on
average, about half the keyword search's 4.3 ms; `jeap.context.search{phase="tests_hint"}` measures it.

`search_documentation` never returns test code.

**Code navigation covers main code only** (`SymbolExtraction.covers`): the definitions and references of test code are
neither extracted nor copied from the previous revision, so `find_definition`, `find_references` and `get_call_graph`
know no test code. The reasons are size and relevance. On an index of jEAP repositories (1.76 GB, about 147,000
chunks) the navigation tables were 42% of the database - `symbol_reference` alone 635 MB with 1.2 million rows, its
path index larger than the vector index - and about 61% of the references came from test code: every test calls the
code under test many times. Navigation answers questions about the code itself; the uses in tests are found with the
search, which has all test code and takes it in when asked to (`includeTests=true`). The test files keep their
chunks; only their symbols are gone, and `symbol_count` and `reference_count` of a revision count main code.

The classification has a version (`FileClassifier.VERSION`), part of the fingerprint of a run. When it changes, the
next run indexes every repository again, and the unchanged files are copied with the content kind of the new
classification: the copy takes the content kind of each file from the run, not from the row it copies - no embedding,
no extra write, and no migration of the `chunk` table. Which files have symbols has a version of its own
(`SymbolExtraction.SCOPE_VERSION`), in the same fingerprint and handled the same way: the next run copies the
unchanged files and their symbols only where navigation covers them, and publishing the new revision deletes the old
one with all its rows - without embedding anything and without a migration of the large `symbol_reference` table. It
is deliberately not part of the reuse fingerprint (`SymbolExtraction.fingerprint`), which would embed every file again.

## Why one table for vectors and lexical data

The `chunk` table holds the embedding (`vector(384)`, HNSW index) and the text-search columns of a chunk in one row,
written in one transaction, and both retrieval paths query it with SQL. Spring AI's `PgVectorStore` was considered
and not used: a second table with a second copy of every chunk, about 3 KB per chunk, for portability to other
vector stores that is not needed yet. pgvector is used directly. A second backend would be a further adapter of
`ChunkRetrieval` and `IndexRepository`.

## Diagrams and design decisions

The [design rationale](design-rationale.md) records the retrieval and storage decisions and the search cases behind them.

| View | Diagram | Editable source |
| --- | --- | --- |
| Components | [SVG](diagrams/jeap-context-service-architecture.svg) | [Draw.io](diagrams/jeap-context-service-architecture.drawio) |
| Indexing | [SVG](diagrams/jeap-context-service-indexing-flow.svg) | [Draw.io](diagrams/jeap-context-service-indexing-flow.drawio) |
| Query | [SVG](diagrams/jeap-context-service-query-flow.svg) | [Draw.io](diagrams/jeap-context-service-query-flow.drawio) |

PostgreSQL holds the revision pointer, source text, lexical index, embeddings and job state. Keeping these together
lets a tool read a consistent snapshot under repeatable-read isolation while a worker publishes a new revision.
The next tool call can observe the new commit. Search results carry the commit and source location. A client
can pass the returned text to its model.

The service computes embeddings before inserting them. Its pgvector retrieval also joins active revisions and
combines ranked candidates with PostgreSQL full-text and identifier searches. Precomputed-vector support in a
generic vector-store API would address only the insertion step. The JDBC adapter keeps revision publication,
filtering and retrieval in the same database.
