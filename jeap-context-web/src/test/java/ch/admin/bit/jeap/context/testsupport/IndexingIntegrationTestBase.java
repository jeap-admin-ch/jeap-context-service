package ch.admin.bit.jeap.context.testsupport;

import ch.admin.bit.jeap.context.web.ContextServiceApplication;
import ch.admin.bit.jeap.mcp.test.McpTestSupportConfiguration;
import ch.admin.bit.jeap.mcp.test.McpTestTokens;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;

/**
 * Runs the indexing service against a real PostgreSQL with pgvector, with the production security: the MCP endpoint
 * and the REST API validate really signed tokens ({@link McpTestTokens}). The context, the database, the fixture
 * repositories and the stand-ins for the GitHub API and the Bitbucket server the sources of discovered repositories
 * are listed from ({@link GitHubStub}, {@link BitbucketStub}) are shared by all integration tests.
 */
@SpringBootTest(classes = ContextServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@AutoConfigureMockMvc
@Import({McpTestSupportConfiguration.class, IndexingIntegrationTestBase.TestEmbedding.class})
public abstract class IndexingIntegrationTestBase {

    protected static final String SYSTEM_NAME = "jeapcontext";
    protected static final String CONTENT_READ = SYSTEM_NAME + "_@contextindex_#read";
    protected static final String REPOSITORIES_READ = SYSTEM_NAME + "_@contextrepositories_#read";
    protected static final String REPOSITORIES_INDEX = SYSTEM_NAME + "_@contextrepositories_#index";

    protected static final int PORT = freePort();

    // Started once for the whole test JVM: the Spring context is shared between the test classes.
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(System.getProperty("pgvector.image", "pgvector/pgvector:pg17")).asCompatibleSubstituteFor("postgres"));

    static {
        POSTGRES.start();
    }

    @Autowired
    protected McpTestTokens tokens;

    @DynamicPropertySource
    protected static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("server.port", () -> PORT);
        registry.add("jeap.security.oauth2.resourceserver.authorization-server.jwk-set-uri",
                () -> "http://localhost:" + PORT + "/mcp-test-jwks/jwks.json");
        repository(registry, 0, Fixtures.APP, Fixtures.APP_REPOSITORY.uri());
        repository(registry, 1, Fixtures.DOCS, Fixtures.DOCS_REPOSITORY.uri());
        registry.add("jeap.context.repositories[1].corpus", () -> "handbooks");
        repository(registry, 2, Fixtures.LIFECYCLE, Fixtures.LIFECYCLE_REPOSITORY.uri());
        repository(registry, 3, Fixtures.CODE, Fixtures.CODE_REPOSITORY.uri());
        repository(registry, 4, Fixtures.SEARCH, Fixtures.SEARCH_REPOSITORY.uri());
        repository(registry, 5, Fixtures.PARCELS, Fixtures.PARCELS_REPOSITORY.uri());
        repository(registry, 6, Fixtures.CATALOG, Fixtures.CATALOG_REPOSITORY.uri());
        repository(registry, 7, Fixtures.TESTS, Fixtures.TESTS_REPOSITORY.uri());
        repository(registry, 8, Fixtures.TYPOS, Fixtures.TYPOS_REPOSITORY.uri());
        registry.add("jeap.context.indexing.removal-grace", () -> "24h");
        registry.add("jeap.context.repositories[0].exclude-patterns[0]", () -> "generated/**");
        // file types beyond the default list, so that their chunking and skip reasons are tested too
        registry.add("jeap.context.repositories[0].include-patterns[0]", () -> "**/*.css");
        registry.add("jeap.context.repositories[0].include-patterns[1]", () -> "**/*.txt");
        registry.add("jeap.context.repositories[0].include-patterns[2]", () -> "*.unknownext");
        registry.add("jeap.context.repositories[0].include-patterns[3]", () -> "data/*.dat");
        // a stylesheet full of the product's name, which a question naming the product must not be flooded with
        registry.add("jeap.context.repositories[4].include-patterns[0]", () -> "**/*.css");
        // an organisation discovered through a stand-in for the GitHub API, public, without credentials
        registry.add("jeap.context.sources[0].github-organisation", () -> GitHubStub.ORGANISATION);
        registry.add("jeap.context.sources[0].api-url", GitHubStub::url);
        registry.add("jeap.context.sources[0].exclude-repositories[0]", () -> "*infra*");
        // a Bitbucket project discovered through a stand-in for the REST API of a Bitbucket server, anonymously
        registry.add("jeap.context.sources[1].bitbucket-project", () -> BitbucketStub.PROJECT);
        registry.add("jeap.context.sources[1].api-url", BitbucketStub::url);
    }

    private static void repository(DynamicPropertyRegistry registry, int index, String id, String uri) {
        registry.add("jeap.context.repositories[%d].id".formatted(index), () -> id);
        registry.add("jeap.context.repositories[%d].uri".formatted(index), () -> uri);
        registry.add("jeap.context.repositories[%d].branch".formatted(index), () -> "main");
    }

    /** Connections to another database of the shared PostgreSQL, as the given user. */
    protected static DataSource otherDatabase(String database, String user, String password) {
        return new DriverManagerDataSource("jdbc:postgresql://" + POSTGRES.getHost() + ":"
                + POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + database, user, password);
    }

    /** Connections to another database of the shared PostgreSQL, as its superuser. */
    protected static DataSource otherDatabaseAsSuperuser(String database) {
        return otherDatabase(database, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    protected String bearer(String... roles) {
        return "Bearer " + tokens.withRoles(roles);
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @TestConfiguration
    static class TestEmbedding {
        @Bean
        EmbeddingModel hashingEmbeddingModel() {
            return new HashingEmbeddingModel();
        }
    }
}
