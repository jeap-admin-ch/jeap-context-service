# MCP

The service is an MCP server (Streamable HTTP, stateless) at `/mcp`, provided by the jEAP MCP starter: OAuth
discovery via `/.well-known/oauth-protected-resource`, execution limits and a stable error contract. All tools are
read-only. In the default OAuth mode they need the role `<system-name>_@contextindex_#read` (see [Security](security.md)).

## Tools

### `query_codebase`

Searches the source code, documentation and configuration of the indexed repositories. Semantic search (embeddings)
and keyword search (PostgreSQL full-text search over content, path and identifier parts such as `order` and
`repository` of `OrderRepository`) each contribute their best 50 candidates, fused by reciprocal rank fusion.

| Parameter      | Required | Description                                                                                |
|----------------|----------|--------------------------------------------------------------------------------------------|
| `query`        | yes      | A question, identifiers, configuration keys or words                                       |
| `repository`   | no       | Only this repository                                                                       |
| `corpus`       | no       | Only repositories in this corpus                                                           |
| `pathPrefix`   | no       | Only files whose path starts with this                                                     |
| `language`     | no       | e.g. `java`, `typescript`, `tsx`, `markdown`, `yaml`, `hcl`, `text`                        |
| `fileType`     | no       | File extension, e.g. `java`, `md`, `yml`, or `dockerfile`                                  |
| `contentKind`  | no       | `source`, `documentation`, `config` or `test`                                              |
| `limit`        | no       | Default 10, at most 50                                                                     |
| `includeTests` | no       | Include test code although the question is not about testing (default `false`)             |

Each result has `repository`, `commitSha`, `filePath`, `startLine`, `endLine` (1-based, inclusive), `language`,
`fileType`, `contentKind`, `parserStrategy`, `headingPath` (where the excerpt is: `OrderController > findOrderById`,
`Deployment > Rolling out`, `spring > datasource`) and `symbolName`, the fused `score`, the `vectorScore` and
`keywordScore` of the paths that found it, and the `content` of the excerpt.

A query naming a compound identifier in any spelling (`KeyReferenceCryptoService`, `key_reference_crypto_service`,
`JAVA_TOOL_OPTIONS`, `jeap-spring-boot-tx`), a file name (`application.yml`) or a path
(`src/main/resources/application.yml`) also ranks the files it names - the class itself comes before the documents
explaining it -, and then the excerpts that mention the identifier as a whole. A class name written as one lower-case
word (`keyreferencecryptoservice`) finds its file when it is the whole query or at least 16 characters long. A word
like `jEAP` or `OAuth2` is not an identifier and is searched as a word.

The id of a repository in the query (`how does jme-crypto-example encrypt objects`) searches that repository once more
and ranks its excerpts higher, without leaving out the others; the id itself is not searched for. A quoted lower-case
value in a sentence (`no client registration with id 'task-service'`) is searched as words, not as a class name.
Keyword search leaves out words that more than a tenth of all excerpts contain and keeps at most 12 terms, the
rarest. The results hold at most two excerpts of one file and each content once, as long as there are other results.

**Test code is left out** unless the question is about testing (see [Architecture](architecture.md#test-code) for
the words that make it one: `test`, `testing`, `JUnit`, `Mockito`, `mock`, `assert`, `fixture`, `IT`, a name like
`OrderServiceTest` or `@SpringBootTest`, ...), `includeTests` is `true`, or `contentKind` asks for a content kind -
`test` returns only test code. The tool description tells agents to set `includeTests=true` for usage examples of a
class or API and when writing or fixing tests.

When test code was left out, the result says what it would have offered:

| Field           | Description                                                                                                       |
|-----------------|-------------------------------------------------------------------------------------------------------------------|
| `testsExcluded` | Test excerpts that match the query by its words or the names in it, within the same filters - counted up to 20    |
| `topTestFiles`  | The files of the best of them, at most 3, each with `repository` and `filePath`                                   |

Both are `null` when test code was searched. They come from the keyword search and the exact match over test code
only - two more queries on the full-text and file-name indexes, no vector search and no embedding: on the fixtures of
the integration tests they took 2.6 ms on average, against 4.3 ms for the keyword search and 5.6 ms for the vector
search of the same queries. The metric `jeap.context.search{phase="tests_hint"}` measures them.

```json
{"query": "What is the sequential inbox?", "results": [...], "testsExcluded": 3,
 "topTestFiles": [{"repository": "jeap-messaging", "filePath": "src/test/java/.../SequentialInboxIT.java"}]}
```

**Languages.** The descriptions of `query_codebase` and `search_documentation` name the languages the semantic search
understands - those of the instance's embedding model (`jeap.context.embedding.languages`, see
[Configuration](configuration.md#embedding-model)). With the default model that is English only, and the description
asks for questions in English. With a multilingual model a question in any of its languages finds content in any of
them, but content in the language of the question ranks first, so the description suggests asking again in another
language when the answer may be written in it. The keyword search matches the words of the query as they are written in the content: a German word finds
German content only, an English word English content - nothing is translated.

### `search_documentation`

Searches only documentation (Markdown, AsciiDoc, text, files below `docs/`) and returns each matching document once:
`repository`, `filePath`, `title` (its first heading), the `headingPath` of the best matching section, its lines,
`score` and an `excerpt`. Parameters `query` (required), `repository`, `corpus`, `limit` (default 5, at most 20). Files below
a test directory are test code, not documentation, and never returned.

### `read_file`

Reads an indexed file of the indexed commit, or a range of its lines.

| Parameter    | Required | Description                                 |
|--------------|----------|---------------------------------------------|
| `repository` | yes      | Repository id                               |
| `filePath`   | yes      | Path within the repository                  |
| `startLine`  | no       | First line, 1-based (default 1)             |
| `endLine`    | no       | Last line, inclusive (default: end of file) |

The result carries `startLine`, `endLine`, `totalLines` and `truncated`: at most 2000 lines are returned per call.

### `get_statistics`

Lists the known repositories with their source - `configured`, or `github:<organisation>` or `bitbucket:<project key>`
for a repository discovered from a source -, their indexed branch and commit, when they were indexed, file and chunk counts, files per language
and per chunking strategy, parser fallbacks and skipped files per reason. Each entry identifies its corpus. Optional filters are `repository` and `corpus`.

### `find_definition`, `find_references`, `get_call_graph`

Code navigation for Java, JavaScript, TypeScript and TSX. The symbol is given either by a position - `filePath`,
`line` (1-based), `column` (0-based), e.g. of a call - or by `symbolName`; `repository` is required.

| Tool              | Further parameters                                                 | Result                                                                               |
|-------------------|--------------------------------------------------------------------|--------------------------------------------------------------------------------------|
| `find_definition` | -                                                                  | `definitions`: file, qualified name, kind, lines, signature, doc comment, visibility |
| `find_references` | `limit` (default 50, at most 200)                                  | `totalCount`, `references`: file, line, column, kind, `enclosingSymbol`, `lineText`  |
| `get_call_graph`  | `depth` (default 2, at most 5), `includeCallers`, `includeCallees` | `root`, `callers` and `callees` as trees, each node with its `callLine`              |

Navigation **covers main code only**: test code has no definitions and no references, so no test is a definition, a
reference or a caller, also not in `totalCount`. The uses of a class or method in tests are found with `query_codebase`
and `includeTests=true` (see [why](architecture.md)).

Every answer carries `"precision": "heuristic"`. Definitions and references come from the syntax tree (Tree-sitter);
a reference is matched to definitions **by its name within the repository**, without type information. So an
overloaded or common name has several candidates (all are returned, the same file and types first), a call through
an interface leads to the interface, and a renamed import is not followed. Reference kinds are `call`,
`instantiation`, `type_reference`, `inheritance` and `import`; reads and writes of variables are not recorded.

## Errors

Besides the starter's codes (`FORBIDDEN`, `TIMEOUT`, `RESULT_TOO_LARGE`, ...): `REPOSITORY_NOT_FOUND`,
`CORPUS_NOT_FOUND` (a corpus no known repository is in; the message lists the known ones; an empty `corpus` is no restriction), `FILE_NOT_FOUND`,
`INVALID_QUERY`, `INVALID_CONTENT_KIND`, `INVALID_POSITION`, `SYMBOL_NOT_FOUND`, `REPOSITORY_NOT_INDEXED`.

## Example

```json
{"jsonrpc": "2.0", "id": 1, "method": "tools/call",
 "params": {"name": "query_codebase",
            "arguments": {"query": "Where is the database URL configured?", "contentKind": "config", "limit": 5}}}
```
