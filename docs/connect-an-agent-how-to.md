# Connect an agent

This page shows how to connect an MCP client - Claude Code or another coding agent - to the MCP endpoint of an
instance, so that it can search and read the indexed repositories. It assumes a running instance, see
[Getting started](getting-started.md). The examples use the endpoint
`https://indexing.example.org/jeap-context-service/mcp`.

## How a client finds its token

The endpoint is `<base URL>/mcp` (Streamable HTTP, stateless). This guide uses its default OAuth configuration. Public instances can enable anonymous MCP as described in [Security](security.md). Every tool needs the
role `<system-name>_@contextindex_#read` (see [Security](security.md)); the endpoint offers searching and reading, never
indexing. A request without a token is answered with `401` and a challenge pointing at the protected resource metadata
([RFC 9728](https://www.rfc-editor.org/rfc/rfc9728)):

```text
WWW-Authenticate: Bearer resource_metadata="https://indexing.example.org/jeap-context-service/.well-known/oauth-protected-resource"
```

```json
{"resource": "https://indexing.example.org/jeap-context-service/mcp",
 "authorization_servers": ["https://auth.example.org/realms/example"],
 "bearer_methods_supported": ["header"], "tls_client_certificate_bound_access_tokens": true}
```

An MCP client that supports MCP authorization follows it, signs the user in at the authorization server and sends the
token it gets. So the operator configures the instance and the authorization server once, and each user only adds
the endpoint to their client.

## 1. Prepare the instance (operator)

Set the external URL of the endpoint, exactly as clients call it, and the authorization server whose tokens the
instance accepts (see [Configuration](configuration.md#security-and-mcp)):

```yaml
jeap:
  security:
    oauth2:
      resourceserver:
        system-name: example
        authorization-server:
          issuer: https://auth.example.org/realms/example
  mcp:
    security:
      resource-uri: https://indexing.example.org/jeap-context-service/mcp
```

`resource-uri` is published as `resource`, the issuer as the authorization server; the startup fails without
`resource-uri`. A token must be issued by that issuer, and if it carries an audience (`aud`), the audience must be the
resource id of the instance - `jeap.security.oauth2.resourceserver.resource-id`, by default `spring.application.name`.

## 2. Register a client for the agents (operator)

At the authorization server, register a client that agents sign in with:

- grant type authorization code with PKCE (`S256`), as MCP clients use it; a public client without a secret is
  enough;
- the redirect URI of the agent's local callback, with a fixed port - for Claude Code
  `http://localhost:<port>/callback`;
- the role `<system-name>_@contextindex_#read` for the users who may search, in the claim `userroles` of their tokens.

If the authorization server supports dynamic client registration, MCP clients can register themselves and this step
reduces to granting the role. Otherwise give the users the client id and the callback port.

On a development stage with the [jEAP OAuth mock server](https://github.com/jeap-admin-ch/jeap-oauth-mock-server),
such a client and a user to sign in as look like this:

```yaml
oauth-mock-data:
  clients:
    - client-id: indexing-agent
      context: USER
      registered-redirect-uri:
        - "http://localhost:33418/callback"
      userroles:
        - "example_@contextindex_#read"
  users:
    - id: developer
      given-name: Developer
      family-name: Agent
      userroles:
        - "example_@contextindex_#read"
```

## 3. Add the endpoint to the client (user)

### Claude Code

```bash
claude mcp add --transport http --client-id indexing-agent --callback-port 33418 \
  indexing https://indexing.example.org/jeap-context-service/mcp
```

Then run `/mcp` in Claude Code, select `indexing` and authenticate: the browser opens the sign-in page of the
authorization server, and Claude Code stores the token. Without dynamic client registration `--client-id` and
`--callback-port` are required, the port being the one of the registered redirect URI; with it, leave both out. A
client registered with a secret also needs `--client-secret`, which asks for it. `--scope user` makes the server
available in all your projects, `--scope project` writes it to the project's `.mcp.json` for the team.

### Other MCP clients

Add a remote MCP server with the Streamable HTTP transport and the endpoint's URL. A client that supports MCP
authorization finds the authorization server as described above; give it the client id and redirect URI if it
cannot register itself. A client without MCP authorization needs a token in the `Authorization` header, see
[Scripts and clients without a sign-in](#scripts-and-clients-without-a-sign-in).

## 4. Check the connection

Ask the agent to call `get_statistics` of the `indexing` server. It lists the known repositories with their source,
indexed commit and file and chunk counts. `/mcp` in Claude Code shows the server as connected, with the tools
`query_codebase`, `search_documentation`, `read_file`, `get_statistics`, `find_definition`, `find_references` and
`get_call_graph` (see [MCP](mcp.md)).

## Scripts and clients without a sign-in

For a script, a pipeline or a client that cannot sign a user in, register a confidential client with the client
credentials grant that holds `<system-name>_@contextindex_#read` itself (with the jEAP OAuth mock server: `context: SYS`, a
`client-secret` and the role in `userroles`), and send its token:

```bash
TOKEN=$(curl -s -d grant_type=client_credentials -d client_id=<client-id> -d client_secret=<secret> \
  https://auth.example.org/realms/example/protocol/openid-connect/token | jq -r .access_token)

curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "get_statistics", "arguments": {}}}' \
  https://indexing.example.org/jeap-context-service/mcp
```

The token endpoint is the one the authorization server's metadata names. Claude Code can use such a client through a
`headersHelper`, a command that prints the headers as JSON; it runs it when it connects, and again after a `401` or
`403`:

```json
{
  "mcpServers": {
    "indexing": {
      "type": "http",
      "url": "https://indexing.example.org/jeap-context-service/mcp",
      "headersHelper": "~/bin/indexing-token.sh"
    }
  }
}
```

`~/bin/indexing-token.sh` gets a token as above and prints `{"Authorization": "Bearer <token>"}`. Whoever holds the
secret holds the role: prefer the sign-in of step 3 where the users have accounts.

## When it does not work

| Symptom                                                         | Cause                                                                                                                         | Remedy                                                                                                                    |
|-----------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------|
| Every request answers `401`, also with a token                  | The token is not accepted: another issuer, an audience other than the resource id, an invalid signature, or it has expired    | The `error_description` of the `WWW-Authenticate` header names the reason; compare `iss` and `aud` with the configuration |
| The client never offers to sign in, or goes to the wrong server | The protected resource metadata names another `resource` or authorization server than the client expects                      | Set `resource-uri` to the URL the clients call and the issuer to the authorization server they use                        |
| Tool calls end with the error code `FORBIDDEN`                  | The token lacks `<system-name>_@contextindex_#read`, or its system name differs from the instance's `system-name`                  | Grant the role for this system name at the authorization server, then sign in again                                       |
| It worked, then every call answers `401`                        | The access token expired. Claude Code renews it with a refresh token if the authorization server issued one, and retries once | Authenticate again with `/mcp`; a `headersHelper` is run again automatically                                              |
| The sign-in ends with an invalid redirect URI                   | The callback port of the client differs from the registered redirect URI                                                      | Use the port of the registered redirect URI (`--callback-port`)                                                           |

## Related

- [MCP](mcp.md) - the tools, their parameters, results and error codes
- [Security](security.md) - the roles and what they grant
- [Configuration](configuration.md#security-and-mcp) - the security properties of an instance
- [Getting started](getting-started.md) - a local instance with a local authorization server
- [Operations](operations.md) - indexing the repositories the agents search
