package ch.admin.bit.jeap.context.search;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.navigation.CodeNavigation;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import ch.admin.bit.jeap.context.domain.port.StoredSymbol;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import ch.admin.bit.jeap.mcp.test.McpTestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static ch.admin.bit.jeap.context.testsupport.Fixtures.INBOX;
import static ch.admin.bit.jeap.context.testsupport.Fixtures.INBOX_SPEC;
import static ch.admin.bit.jeap.context.testsupport.Fixtures.INBOX_TEST;
import static ch.admin.bit.jeap.context.testsupport.Fixtures.INBOX_TEST_SUPPORT;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test code as a content kind of its own: left out of a search unless the question is about testing or it is asked
 * for, counted in a hint when it was left out, and not covered by code navigation.
 */
class TestCodeIT extends IndexingIntegrationTestBase {

    private static final String CONCEPT_QUESTION = "What is the sequential inbox?";
    private static final String TESTING_QUESTION =
            "How do I test that the sequential inbox buffers an event until its predecessor arrived?";

    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexingProperties properties;
    @Autowired
    private HybridSearchService searchService;
    @Autowired
    private CodeNavigation navigation;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void indexFixtures() {
        indexingService.index(properties.repository(Fixtures.TESTS).orElseThrow(), false);
        indexingService.index(properties.repository(Fixtures.APP).orElseThrow(), false);
    }

    @Test
    void testCode_isAContentKindOfItsOwn_butATestSupportLibraryIsNot() {
        Map<String, String> kinds = new HashMap<>();
        jdbc.query("""
                SELECT f.path, f.content_kind FROM indexed_file f
                  JOIN repository_state s ON s.active_revision_id = f.revision_id
                WHERE s.repository_id = ?
                """, rs -> {
            kinds.put(rs.getString(1), rs.getString(2));
        }, Fixtures.TESTS);

        assertThat(kinds).containsEntry(INBOX, "source")
                .containsEntry(INBOX_TEST, "test")
                .containsEntry("src/test/resources/application-test.yml", "test")
                .containsEntry(INBOX_SPEC, "test")
                .containsEntry(INBOX_TEST_SUPPORT, "source")
                .containsEntry("docs/sequential-inbox.md", "documentation");
        assertThat(jdbc.queryForList("""
                SELECT DISTINCT c.content_kind FROM chunk c
                  JOIN repository_state s ON s.active_revision_id = c.revision_id
                WHERE s.repository_id = ? AND c.path = ?
                """, String.class, Fixtures.TESTS, INBOX_TEST)).containsExactly("test");
    }

    @Test
    void aConceptQuestion_returnsNoTest_butTellsWhichTestsMatched() {
        HybridSearchService.Results results = searchService.search(CONCEPT_QUESTION, tests(), false, 10);

        assertThat(results.hits()).isNotEmpty().extracting(SearchHit::contentKind).doesNotContain("test");
        assertThat(results.hits()).extracting(SearchHit::path).contains(INBOX, "docs/sequential-inbox.md");
        assertThat(results.testsLeftOut().chunks()).isGreaterThanOrEqualTo(2);
        assertThat(results.testsLeftOut().files()).extracting(HybridSearchService.TestFile::path)
                .contains(INBOX_TEST, INBOX_SPEC);
    }

    @Test
    void aQuestionAboutTesting_returnsTheTest() {
        // all chunks of the repository fit into the results: how the test ranks depends on the stand-in embedding
        // model and on whether the term frequencies were counted yet - here only whether test code was searched
        HybridSearchService.Results results = searchService.search(TESTING_QUESTION, tests(), false, 20);

        assertThat(results.hits()).extracting(SearchHit::path).contains(INBOX_TEST, INBOX_SPEC, INBOX);
        assertThat(results.testsLeftOut()).isNull();
    }

    @Test
    void queryCodebase_includesTests_whenAskedFor() {
        try (McpTestClient client = client()) {
            JsonNode result = call(client, "query_codebase", Map.of("query", CONCEPT_QUESTION,
                    "repository", Fixtures.TESTS, "includeTests", true));

            assertThat(paths(result)).contains(INBOX_TEST, INBOX);
            assertThat(result.path("testsExcluded").isNull()).isTrue();
        }
    }

    @Test
    void queryCodebase_withContentKindTest_returnsOnlyTests() {
        try (McpTestClient client = client()) {
            JsonNode result = call(client, "query_codebase", Map.of("query", CONCEPT_QUESTION,
                    "repository", Fixtures.TESTS, "contentKind", "test"));

            assertThat(paths(result)).contains(INBOX_TEST, INBOX_SPEC);
            assertThat(result.get("results").valueStream().map(hit -> hit.get("contentKind").asString()))
                    .containsOnly("test");
        }
    }

    @Test
    void queryCodebase_hint_countsTheTestsLeftOut_withinTheOtherFilters() {
        try (McpTestClient client = client()) {
            JsonNode inTests = call(client, "query_codebase", Map.of("query", CONCEPT_QUESTION));
            assertThat(inTests.get("testsExcluded").asInt()).isGreaterThanOrEqualTo(2);
            assertThat(inTests.get("topTestFiles").valueStream()
                    .map(file -> file.get("repository").asString() + ":" + file.get("filePath").asString()))
                    .contains(Fixtures.TESTS + ":" + INBOX_TEST);
            assertThat(paths(inTests)).doesNotContain(INBOX_TEST, INBOX_SPEC);

            // no test of another repository matches
            JsonNode inApp = call(client, "query_codebase", Map.of("query", CONCEPT_QUESTION,
                    "repository", Fixtures.APP));
            assertThat(inApp.get("testsExcluded").asInt()).isZero();
            assertThat(inApp.get("topTestFiles").isEmpty()).isTrue();

            // the language and the path prefix restrict the hint as they restrict the results
            JsonNode typescript = call(client, "query_codebase", Map.of("query", CONCEPT_QUESTION,
                    "repository", Fixtures.TESTS, "language", "typescript"));
            assertThat(typescript.get("topTestFiles").valueStream().map(file -> file.get("filePath").asString()))
                    .containsExactly(INBOX_SPEC);
            JsonNode mainOnly = call(client, "query_codebase", Map.of("query", CONCEPT_QUESTION,
                    "repository", Fixtures.TESTS, "pathPrefix", "src/main/"));
            assertThat(mainOnly.get("testsExcluded").asInt()).isZero();
        }
    }

    @Test
    void aUsageQuestion_withoutATestingWord_getsTheHint() {
        HybridSearchService.Results results = searchService.search("SequentialInbox receive", tests(), false, 10);

        assertThat(results.hits()).extracting(SearchHit::contentKind).doesNotContain("test");
        assertThat(results.testsLeftOut().files()).extracting(HybridSearchService.TestFile::path)
                .first().isEqualTo(INBOX_TEST);
    }

    @Test
    void searchDocumentation_neverReturnsTestCode() {
        try (McpTestClient client = client()) {
            JsonNode result = call(client, "search_documentation", Map.of("query", TESTING_QUESTION,
                    "repository", Fixtures.TESTS));

            assertThat(result.get("documents").valueStream().map(document -> document.get("filePath").asString()))
                    .containsExactly("docs/sequential-inbox.md");
        }
    }

    @Test
    void testCode_hasNoSymbols_andNoReferences() {
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM symbol y
                  JOIN repository_state s ON s.active_revision_id = y.revision_id
                  JOIN indexed_file f ON f.revision_id = y.revision_id AND f.path = y.path
                WHERE s.repository_id = ? AND f.content_kind = 'test'
                """, Integer.class, Fixtures.TESTS)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM symbol_reference r
                  JOIN repository_state s ON s.active_revision_id = r.revision_id
                  JOIN indexed_file f ON f.revision_id = r.revision_id AND f.path = r.path
                WHERE s.repository_id = ? AND f.content_kind = 'test'
                """, Integer.class, Fixtures.TESTS)).isZero();
        // ... while the code under test and the test-support library have theirs
        assertThat(navigation.definitionsNamed(Fixtures.TESTS, "SequentialInbox").definitions())
                .extracting(StoredSymbol::path).containsExactly(INBOX);
        assertThat(navigation.definitionsNamed(Fixtures.TESTS, "SequentialInboxTest").definitions()).isEmpty();
        assertThat(navigation.definitionsNamed(Fixtures.TESTS, "deliver").definitions())
                .extracting(StoredSymbol::path).containsExactly(INBOX_TEST_SUPPORT);
    }

    @Test
    void findReferences_leavesOutTheUsesInTests() {
        CodeNavigation.References references = navigation.references(Fixtures.TESTS, "SequentialInbox", 50);

        assertThat(references.references()).extracting(hit -> hit.reference().path())
                .contains(INBOX_TEST_SUPPORT).doesNotContain(INBOX_TEST, INBOX_SPEC);
        assertThat(references.totalCount()).isEqualTo(references.references().size());

        try (McpTestClient client = client()) {
            JsonNode result = call(client, "find_references", Map.of("repository", Fixtures.TESTS,
                    "symbolName", "SequentialInbox"));
            assertThat(result.get("references").valueStream().map(hit -> hit.get("filePath").asString()))
                    .contains(INBOX_TEST_SUPPORT).doesNotContain(INBOX_TEST, INBOX_SPEC);
            assertThat(result.get("totalCount").asInt()).isEqualTo(references.totalCount());
        }
    }

    @Test
    void callGraph_hasNoCallersInTests() {
        StoredSymbol receive = navigation.rootNamed(Fixtures.TESTS, "receive").orElseThrow();

        assertThat(receive.path()).isEqualTo(INBOX);
        assertThat(callers(navigation.callGraph(Fixtures.TESTS, receive, 1, true, false)))
                .contains(INBOX_TEST_SUPPORT).doesNotContain(INBOX_TEST);

        try (McpTestClient client = client()) {
            JsonNode graph = call(client, "get_call_graph", Map.of("repository", Fixtures.TESTS,
                    "symbolName", "receive", "depth", 1, "includeCallees", false));
            assertThat(graph.get("callers").valueStream().map(node -> node.get("filePath").asString()))
                    .contains(INBOX_TEST_SUPPORT).doesNotContain(INBOX_TEST);
        }
    }

    private static List<String> callers(CodeNavigation.CallGraph graph) {
        return graph.callers().stream().map(node -> node.symbol().path()).toList();
    }

    private static List<String> paths(JsonNode result) {
        return result.get("results").valueStream().map(hit -> hit.get("filePath").asString()).toList();
    }

    private JsonNode call(McpTestClient client, String tool, Map<String, Object> arguments) {
        McpTestClient.ToolResult result = client.call(tool, arguments);
        assertThat(result.isError()).as(result.text()).isFalse();
        return json.readTree(result.text());
    }

    private McpTestClient client() {
        return McpTestClient.connect("http://localhost:" + PORT, "/mcp", tokens.withRoles(CONTENT_READ));
    }

    private static SearchFilters tests() {
        return new SearchFilters(List.of(Fixtures.TESTS), null, null, null, null);
    }
}
