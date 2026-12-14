package ch.admin.bit.jeap.context.mcp;

import ch.admin.bit.jeap.context.web.ContextServiceApplication;
import ch.admin.bit.jeap.security.test.resource.configuration.DisableJeapPermitAllSecurityConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@Import(DisableJeapPermitAllSecurityConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest(classes = ContextServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"jeap.mcp.security.anonymous-access=true",
                "jeap.security.oauth2.resourceserver.authorization-server.jwk-set-uri=http://localhost/test-jwks",
                "jeap.context.indexing.schedule=-"})
class AnonymousMcpIT {
    @Container
    static final PostgreSQLContainer database = new PostgreSQLContainer(
            DockerImageName.parse(System.getProperty("pgvector.image", "pgvector/pgvector:pg17")).asCompatibleSubstituteFor("postgres"));

    @LocalServerPort
    private int port;
    @Autowired
    private MockMvc mvc;

    @DynamicPropertySource
    protected static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", database::getJdbcUrl);
        registry.add("spring.datasource.username", database::getUsername);
        registry.add("spring.datasource.password", database::getPassword);
    }

    @Test
    void canSearchWithoutTokenWhileAdminStillRequiresAuthentication() throws Exception {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build();
        try (var client = McpClient.sync(transport).build()) {
            client.initialize();
            var result = client.callTool(new McpSchema.CallToolRequest("get_statistics", Map.of()));
            assertThat(result.isError()).isFalse();
        }
        mvc.perform(post("/api/repositories/indexing")).andExpect(status().isUnauthorized());
    }
}
