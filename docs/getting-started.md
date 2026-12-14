# Getting started

This page shows how to run an instance of the jEAP Context Service on your machine, index one public repository
with it and search that repository the way an agent does. For the bigger picture see [Architecture](architecture.md).

Build the service from its repository root with `./mvnw install` to install the development version.
You need Java 25, Maven, Docker, `curl`, `jq` and access to github.com.

The REST API and the MCP endpoint accept bearer tokens only, so the instance comes with a local authorization server:
the [jEAP OAuth mock server](https://github.com/jeap-admin-ch/jeap-oauth-mock-server), which issues tokens with the
roles you configure. You create two small Maven projects side by side, `context-auth` and `context-service`, in a
directory of your choice.

## 1. Create the authorization server

`context-auth/pom.xml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>ch.admin.bit.jeap</groupId>
        <artifactId>jeap-oauth-mock-server-instance</artifactId>
        <version>11.15.2</version>
        <relativePath/>
    </parent>

    <groupId>org.example</groupId>
    <artifactId>context-auth</artifactId>
    <version>0.0.1-SNAPSHOT</version>

    <properties>
        <!-- the jEAP parent records the Git commit of a build; this project has none yet -->
        <maven.gitcommitid.skip>true</maven.gitcommitid.skip>
    </properties>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <configuration>
                    <mainClass>ch.admin.bit.jeap.oauth.mock.server.ServerApplication</mainClass>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

`context-auth/src/main/resources/application.yml` - one client that holds all three roles of the service:

```yaml
server:
  port: 8180

oauth-mock-data:
  clients:
    - client-id: indexing-tutorial
      client-secret: "{noop}secret"
      context: SYS
      audience: [ "context-service" ]
      userroles:
        - "tutorial_@contextrepositories_#read"
        - "tutorial_@contextrepositories_#index"
        - "tutorial_@contextindex_#read"
```

`tutorial` is the system name the service is given in step 4, and `context-service` its application name. The roles
are described in [Security](security.md).

## 2. Start the authorization server

```bash
cd context-auth
mvn spring-boot:run
```

It is ready when it logs `Started ServerApplication`, and issues tokens with the issuer `http://localhost:8180`.
Leave it running.

## 3. Create the indexing service instance

An instance is a project that depends on `jeap-context-service-instance` and adds its configuration; the application
class comes with the service.

`context-service/pom.xml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>ch.admin.bit.jeap</groupId>
        <artifactId>jeap-spring-boot-parent</artifactId>
        <version>42.2.0</version>
        <relativePath/>
    </parent>

    <groupId>org.example</groupId>
    <artifactId>context-service</artifactId>
    <version>0.0.1-SNAPSHOT</version>

    <properties>
        <java.version>25</java.version>
        <maven.compiler.release>25</maven.compiler.release>
        <!-- the jEAP parent records the Git commit of a build; this project has none yet -->
        <maven.gitcommitid.skip>true</maven.gitcommitid.skip>
    </properties>

    <dependencies>
        <dependency>
            <groupId>ch.admin.bit.jeap</groupId>
            <artifactId>jeap-context-service-instance</artifactId>
            <version>0.1.0-SNAPSHOT</version>
            <type>pom</type>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <configuration>
                    <mainClass>ch.admin.bit.jeap.context.web.ContextServiceApplication</mainClass>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

`context-service/compose.yaml` - PostgreSQL with the pgvector extension:

```yaml
services:
  db:
    image: pgvector/pgvector:pg17
    environment:
      POSTGRES_DB: indexing
      POSTGRES_USER: indexing
      POSTGRES_PASSWORD: indexing
    ports:
      - "5432:5432"
```

## 4. Configure the instance

`context-service/src/main/resources/application.yml`:

```yaml
spring:
  application:
    name: context-service
  datasource:
    url: jdbc:postgresql://localhost:5432/indexing
    username: indexing
    password: indexing

jeap:
  security:
    oauth2:
      resourceserver:
        system-name: tutorial
        authorization-server:
          issuer: http://localhost:8180
  mcp:
    security:
      resource-uri: http://localhost:8080/mcp
  context:
    repositories:
      - id: jeap-crypto
        uri: https://github.com/jeap-admin-ch/jeap-crypto.git
```

The service accepts the tokens of the authorization server from step 2, publishes the address of its MCP endpoint to
MCP clients, and knows one repository, [jeap-crypto](https://github.com/jeap-admin-ch/jeap-crypto), by the id
`jeap-crypto`. Flyway creates the schema on the first start.

## 5. Start the service

In a second terminal:

```bash
cd context-service
docker compose up -d
mvn spring-boot:run
```

It is ready when it logs `Started ContextServiceApplication`. Behind a proxy, give it to the JVM, which does not read
`https_proxy`: prefix `mvn` with `JAVA_TOOL_OPTIONS="-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>"`.

## 6. Get a token

In a third terminal:

```bash
TOKEN=$(curl -s -d grant_type=client_credentials -d client_id=indexing-tutorial -d client_secret=secret \
  http://localhost:8180/oauth2/token | jq -r .access_token)
```

The token is valid for an hour; get a new one the same way when the service answers `401`.

## 7. Index the repository

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/repositories/jeap-crypto/indexing
```

```json
{"repositoryId":"jeap-crypto","submission":"ACCEPTED"}
```

The request answers `202` at once; the run goes on in the background. When it has ended, the service logs
`Indexed repository jeap-crypto at <commit>: ... files ..., ... chunks ...` - about half a minute for this repository,
most of it spent computing the embeddings on the CPU.

## 8. Check its status

```bash
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/repositories/jeap-crypto \
  | jq '{id, outcome: .status.lastRunOutcome, commit: .status.active.commitSha, files: .status.active.files, chunks: .status.active.chunks}'
```

```json
{
  "id": "jeap-crypto",
  "outcome": "INDEXED",
  "commit": "3f49664e91e4664ed86ee81250e940a6c9cad579",
  "files": 169,
  "chunks": 792
}
```

The commit and the counts are those of the repository's default branch at the time you index it.

## 9. Search it through MCP

Call the MCP tool `query_codebase` as an agent does:

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "query_codebase", "arguments": {"query": "How do I encrypt data with a key reference?", "limit": 3}}}' \
  http://localhost:8080/mcp | jq '.result.content[0].text | fromjson | .results[] | {filePath, startLine, endLine, headingPath}'
```

```json
{
  "filePath": "docs/crypto-api.md",
  "startLine": 55,
  "endLine": 73,
  "headingPath": "Crypto APIs > `KeyReferenceCryptoService` — choose key by KMS reference"
}
...
```

You now have a running instance that has indexed a repository and answers searches over MCP: the excerpts come from
the documentation and code of jeap-crypto, with the file, the lines and the section they were found in.

## Related

- [Connect an agent](connect-an-agent-how-to.md) - use the instance from Claude Code or another MCP client
- [Operations](operations.md) - indexing, discovery, status and failures of a running instance
- [Configuration](configuration.md) - repositories, sources, credentials, schedule and limits
- [MCP](mcp.md) - the tools, their parameters and results
- [Security](security.md) - the roles and what they grant
- [Architecture](architecture.md) - how indexing and search work
