package ch.admin.bit.jeap.context.mcp;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import ch.admin.bit.jeap.mcp.test.McpTestClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The MCP tools as an MCP client sees them: over the real endpoint, with really signed tokens.
 */
class IndexingToolsIT extends IndexingIntegrationTestBase {

    private static final String ORDER_CONTROLLER = "src/main/java/ch/example/orders/OrderController.java";

    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexingProperties properties;

    @BeforeEach
    void indexFixtures() {
        indexingService.index(properties.repository(Fixtures.APP).orElseThrow(), false);
        indexingService.index(properties.repository(Fixtures.DOCS).orElseThrow(), false);
    }

    @Test
    void listsTheRetrievalAndNavigationTools_only() {
        try (McpTestClient client = client(CONTENT_READ)) {
            assertThat(client.listTools()).extracting(McpSchema.Tool::name)
                    .containsExactlyInAnyOrder("query_codebase", "search_documentation", "read_file", "get_statistics",
                            "find_definition", "find_references", "get_call_graph");
        }
    }

    @Test
    void searchToolDescriptions_nameTheLanguagesOfTheEmbeddingModel() {
        // the stand-in model of the tests declares no languages
        try (McpTestClient client = client(CONTENT_READ)) {
            assertThat(client.listTools())
                    .filteredOn(tool -> List.of("query_codebase", "search_documentation").contains(tool.name()))
                    .hasSize(2)
                    .allSatisfy(tool -> assertThat(tool.description())
                            .doesNotContain("{search-languages}")
                            .contains("Ask in the language of the indexed content for the best results.")
                            .contains("The keyword search matches words as they are written in the content."));
        }
    }

    @Test
    void queryCodebase_returnsLocatedExcerpts() {
        try (McpTestClient client = client(CONTENT_READ)) {
            McpTestClient.ToolResult result = client.call("query_codebase",
                    Map.of("query", "findOrderById", "repository", Fixtures.APP, "limit", 3));

            assertThat(result.isError()).isFalse();
            assertThat(result.text())
                    .contains("\"filePath\":\"" + ORDER_CONTROLLER + "\"")
                    .contains("\"repository\":\"" + Fixtures.APP + "\"")
                    .contains("\"startLine\":")
                    .contains("\"commitSha\":")
                    .contains("findOrderById");
        }
    }

    @Test
    void queryCodebase_withContentKindFilter() {
        try (McpTestClient client = client(CONTENT_READ)) {
            String text = client.call("query_codebase",
                    Map.of("query", "orders", "contentKind", "documentation")).text();

            assertThat(text).contains("docs/deployment.md").contains("README.md").doesNotContain(ORDER_CONTROLLER);
        }
    }

    @Test
    void searchDocumentation_returnsEachDocumentOnce_withTheMatchingSection() {
        try (McpTestClient client = client(CONTENT_READ)) {
            McpTestClient.ToolResult result = client.call("search_documentation",
                    Map.of("query", "rolling out the orders service to ECS"));

            assertThat(result.isError()).isFalse();
            assertThat(result.text())
                    .contains("\"filePath\":\"docs/deployment.md\"")
                    .contains("\"title\":\"Deployment\"")
                    .contains("\"headingPath\":\"Deployment")
                    .doesNotContain("OrderController.java");
            assertThat(result.text().split("\"filePath\":\"docs/deployment.md\"", -1)).hasSize(2);
        }
    }

    @Test
    void readFile_returnsTheRequestedLines() {
        try (McpTestClient client = client(CONTENT_READ)) {
            McpTestClient.ToolResult result = client.call("read_file", Map.of(
                    "repository", Fixtures.APP, "filePath", ORDER_CONTROLLER, "startLine", 19, "endLine", 22));

            assertThat(result.isError()).isFalse();
            assertThat(result.text())
                    .contains("\"startLine\":19").contains("\"endLine\":22").contains("\"totalLines\":23")
                    .contains("@GetMapping").contains("findOrderById")
                    .doesNotContain("package ch.example.orders");
        }
    }

    @Test
    void readFile_unknownFile_isReported() {
        try (McpTestClient client = client(CONTENT_READ)) {
            McpTestClient.ToolResult result = client.call("read_file",
                    Map.of("repository", Fixtures.APP, "filePath", "package-lock.json"));

            assertThat(result.isError()).isTrue();
            assertThat(result.errorCode()).isEqualTo("FILE_NOT_FOUND");
        }
    }

    @Test
    void unknownRepository_isReported() {
        try (McpTestClient client = client(CONTENT_READ)) {
            McpTestClient.ToolResult result = client.call("query_codebase",
                    Map.of("query", "orders", "repository", "not-configured"));

            assertThat(result.isError()).isTrue();
            assertThat(result.errorCode()).isEqualTo("REPOSITORY_NOT_FOUND");
        }
    }

    @Test
    void getStatistics_listsTheConfiguredRepositories() {
        try (McpTestClient client = client(CONTENT_READ)) {
            String text = client.call("get_statistics").text();

            assertThat(text).contains("\"repository\":\"" + Fixtures.APP + "\"")
                    .contains("\"repository\":\"" + Fixtures.DOCS + "\"")
                    .contains("\"repository\":\"" + Fixtures.LIFECYCLE + "\"")
                    .contains("\"oversize\":1")
                    .contains("\"treesitter-java\":1")
                    .contains("\"parserFallbacks\":1");
        }
    }

    @Test
    void corpusRestrictsAllSearchPathsAndStatistics() {
        try (McpTestClient client = client(CONTENT_READ)) {
            assertThat(client.call("get_statistics", Map.of("corpus", "handbooks")).text())
                    .contains(Fixtures.DOCS, "handbooks").doesNotContain(Fixtures.APP);
            for (String tool : List.of("query_codebase", "search_documentation")) {
                assertThat(client.call(tool, Map.of("query", "order", "corpus", "handbooks")).text())
                        .contains(Fixtures.DOCS).doesNotContain(ORDER_CONTROLLER);
                assertThat(client.call(tool, Map.of("query", "order", "corpus", "handbooks",
                        "repository", Fixtures.APP)).text()).doesNotContain(Fixtures.APP, ORDER_CONTROLLER);
            }
        }
    }

    @Test
    void anUnknownCorpus_isAnError() {
        try (McpTestClient client = client(CONTENT_READ)) {
            assertThat(client.call("get_statistics", Map.of("corpus", "handbook")).errorCode())
                    .isEqualTo("CORPUS_NOT_FOUND");
            for (String tool : List.of("query_codebase", "search_documentation")) {
                assertThat(client.call(tool, Map.of("query", "order", "corpus", "handbook")).errorCode())
                        .isEqualTo("CORPUS_NOT_FOUND");
            }
        }
    }

    @Test
    void aBlankCorpus_isNoRestriction() {
        try (McpTestClient client = client(CONTENT_READ)) {
            assertThat(client.call("get_statistics", Map.of("corpus", " ")).text())
                    .isEqualTo(client.call("get_statistics").text());
            for (String tool : List.of("query_codebase", "search_documentation")) {
                assertThat(client.call(tool, Map.of("query", "order", "corpus", "")).text())
                        .isEqualTo(client.call(tool, Map.of("query", "order")).text());
            }
        }
    }

    @Test
    void withoutTheContentRole_everyToolIsForbidden() {
        try (McpTestClient client = client(REPOSITORIES_READ)) {
            assertThat(client.call("query_codebase", Map.of("query", "orders")).errorCode()).isEqualTo("FORBIDDEN");
            assertThat(client.call("read_file", Map.of("repository", Fixtures.APP, "filePath", "Dockerfile"))
                    .errorCode()).isEqualTo("FORBIDDEN");
            assertThat(client.call("get_statistics").errorCode()).isEqualTo("FORBIDDEN");
        }
    }

    private McpTestClient client(String... roles) {
        return McpTestClient.connect("http://localhost:" + PORT, "/mcp", tokens.withRoles(roles));
    }
}
