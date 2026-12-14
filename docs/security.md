# Security

The admin API under `/api` always requires a bearer token. The MCP endpoint requires OAuth by default.
Set the instance's `jeap.security.oauth2.resourceserver.system-name` to activate semantic roles.

## Roles

| Role                                 | Grants                                                                            |
|--------------------------------------|-----------------------------------------------------------------------------------|
| `<system-name>_@contextrepositories_#read`  | Listing the known repositories with their indexing status, and the sources (REST) |
| `<system-name>_@contextrepositories_#index` | Starting indexing runs and discoveries of the sources (REST)                      |
| `<system-name>_@contextindex_#read`       | All MCP tools: searching and reading the indexed content                          |

A request without a valid token is answered with `401`; a REST request with a token lacking the role with `403`, an
MCP tool call with the error code `FORBIDDEN`.

**Indexing is not an agent's operation.** It is started through the REST API with the `index` role, which belongs to
whoever operates the instance; the MCP endpoint offers retrieval only.

## Access to indexed content

The `contextindex` read role covers every corpus and repository on the instance. The optional corpus
parameter narrows a query. Use separate instances for content intended for different audiences.
An instance that serves public data can set `jeap.mcp.security.anonymous-access=true` to allow
unauthenticated MCP clients. Every visitor can then retrieve excerpts and full indexed files.
Administration continues to require the applicable `contextrepositories` role.

## Repository content is untrusted input

The service clones bare - no work tree is written - and reads files from Git's object database, checking their size
before loading them. It never executes, renders or resolves anything in a repository: files are decoded as UTF-8 text
and split into chunks, nothing more. The structure-aware parsers read, they never evaluate: YAML is read by its
indentation, not deserialised; XML is read with DTDs and external entities disabled; Tree-sitter builds a syntax tree.

## Key and token files are not indexed

Which files are indexed is decided by an include list (see [Configuration](configuration.md#which-files-are-indexed)):
source code, documentation, build descriptors, configuration and contracts. A file type not on the list is not read
at all - private keys and certificates (`.pem`, `.key`, `.crt`), `.env` files, `.npmrc` and other files that tend to
hold tokens stay out of the index, and so out of what every reader can search. An instance that widens the list
widens this too. Configuration files (`*.yml`, `*.properties`) are indexed: they must not contain secrets, as for any
repository whose content is shared.

## A source makes every repository it lists readable

A source indexes every repository its credentials can see, filtered only by the patterns of the source: with a
GitHub App, every private and internal repository of the organisation the app is installed on; with a Bitbucket
token, every repository of the project the token may read. All of them become readable for every holder of
`@contextindex_#read`. Choose the organisations and projects - and the repositories of an app's installation - with that
in mind, and leave out with `exclude-repositories` what must not be searchable.

## Discovery uses the cloning token, read-only

Listing the repositories of a source uses the same credentials as cloning them. A GitHub App's installation token is
requested with `contents: read` only, as for a clone - GitHub adds `metadata: read`, which listing the repositories
of the installation needs -, and one token serves both. A source without credentials lists the public repositories
of the organisation unauthenticated: no token is sent. Pages of a listing are only followed on the host of the API,
so a token never goes to another host. Tokens never appear in a log line, an error, the status of a source or an
API response.

For a **Bitbucket project**, use a **project HTTP access token with the permission "Project read"**, created by an
admin of the project: it can read - list and clone - the repositories of that one project and nothing else, and it is
not tied to a person. A repository HTTP access token ("Repository read") restricts a configured repository the same
way. Avoid personal tokens: they see everything their owner sees, across projects, and stop working when the owner
leaves. The token (`bitbucket-token`) is sent as `Authorization: Bearer` to the REST API and to Git - only to the
server of its `api-url`: cloning a repository of another host with it fails rather than send the token there. A
Bitbucket source without credentials lists and clones what anonymous users may read, and sends no token.

## Repository URIs carry no credentials

The repository list is returned by the API, so a configured URI must not contain credentials - the startup fails if
one does; a discovered repository is cloned from the `clone_url` GitHub lists, which carries none either, or from the
HTTP clone link Bitbucket lists, without the user name Bitbucket puts into it for an authenticated caller.
Credentials for private repositories are configured separately (`jeap.context.git.credentials`), are never logged or
returned, and GitHub App tokens live in memory only. A GitHub App token is requested with the permission
`contents: read` only, so the service holds no token that can write, even with an app that has more permissions.
