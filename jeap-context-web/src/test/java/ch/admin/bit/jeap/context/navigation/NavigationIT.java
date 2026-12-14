package ch.admin.bit.jeap.context.navigation;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.navigation.CodeNavigation;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.StoredSymbol;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import ch.admin.bit.jeap.mcp.test.McpTestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Code navigation over the billing fixture, whose definitions, references and calls are known.
 */
class NavigationIT extends IndexingIntegrationTestBase {

    private static final String SERVICE = "src/main/java/ch/example/billing/InvoiceService.java";
    private static final String REPOSITORY = "src/main/java/ch/example/billing/InvoiceRepository.java";
    private static final String CONTROLLER = "src/main/java/ch/example/billing/InvoiceController.java";

    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexingProperties properties;
    @Autowired
    private CodeNavigation navigation;
    @Autowired
    private IndexRepository index;

    @BeforeEach
    void indexFixture() {
        indexingService.index(properties.repository(Fixtures.CODE).orElseThrow(), false);
    }

    @Test
    void definitionOfACall_isTheDeclaration() {
        // line 13: Invoice invoice = repository.findById(invoiceId);
        CodeNavigation.Definitions definitions = navigation.definitionsAt(Fixtures.CODE, SERVICE, 13,
                column(SERVICE, 13, "findById"));

        assertThat(definitions.symbolName()).isEqualTo("findById");
        assertThat(definitions.definitions()).extracting(StoredSymbol::path, StoredSymbol::qualifiedName,
                StoredSymbol::nameLine).containsExactly(tuple(REPOSITORY, "InvoiceRepository.findById", 4));
    }

    @Test
    void definitionAtItsOwnName_isItself_andCarriesSignatureAndDocumentation() {
        StoredSymbol load = navigation.definitionsAt(Fixtures.CODE, SERVICE, 12, column(SERVICE, 12, "load"))
                .definitions().getFirst();

        assertThat(load.qualifiedName()).isEqualTo("InvoiceService.load");
        assertThat(load.signature()).isEqualTo("public Invoice load(String invoiceId)");
        assertThat(load.docComment()).isEqualTo("Loads an invoice, or an empty one.");
        assertThat(load.visibility()).isEqualTo("public");
        assertThat(load.startLine()).isEqualTo(12);
        assertThat(load.endLine()).isEqualTo(15);
    }

    @Test
    void definitionByName_typesBeforeMembers() {
        assertThat(navigation.definitionsNamed(Fixtures.CODE, "Invoice").definitions())
                .extracting(StoredSymbol::kind).first().isEqualTo("record");
        assertThat(navigation.definitionsNamed(Fixtures.CODE, "total").definitions())
                .extracting(StoredSymbol::qualifiedName)
                .containsExactlyInAnyOrder("InvoiceService.total", "InvoiceController.total");
    }

    @Test
    void references_withKindCallerAndLine() {
        CodeNavigation.References references = navigation.references(Fixtures.CODE, "InvoiceRepository", 50);

        assertThat(references.totalCount()).isEqualTo(2);
        assertThat(references.references()).allSatisfy(hit -> {
            assertThat(hit.reference().path()).isEqualTo(SERVICE);
            assertThat(hit.reference().kind()).isEqualTo("type_reference");
            assertThat(hit.lineText()).contains("InvoiceRepository");
        });
        assertThat(navigation.references(Fixtures.CODE, "load", 50).references())
                .extracting(hit -> hit.reference().kind(), hit -> hit.reference().enclosing(),
                        hit -> hit.reference().line())
                .containsExactly(tuple("call", "InvoiceService.total", 18));
    }

    @Test
    void callGraph_callersAndCallees_toTheGivenDepth() {
        StoredSymbol load = navigation.rootNamed(Fixtures.CODE, "load").orElseThrow();

        CodeNavigation.CallGraph graph = navigation.callGraph(Fixtures.CODE, load, 2, true, true);

        assertThat(graph.callees()).extracting(node -> node.symbol().qualifiedName(), CodeNavigation.CallGraphNode::callLine)
                .containsExactly(tuple("InvoiceRepository.findById", 13), tuple("Invoice.empty", 14));
        assertThat(graph.callers()).extracting(node -> node.symbol().qualifiedName())
                .containsExactly("InvoiceService.total");
        // depth 2: who calls total
        assertThat(graph.callers().getFirst().children()).extracting(node -> node.symbol().qualifiedName())
                .containsExactly("InvoiceController.total");
    }

    @Test
    void callee_withTheCallersName_isNotTheCallerItself() {
        StoredSymbol controllerTotal = navigation.rootAt(Fixtures.CODE, CONTROLLER, 12, 0).orElseThrow();

        CodeNavigation.CallGraph graph = navigation.callGraph(Fixtures.CODE, controllerTotal, 1, false, true);

        assertThat(controllerTotal.qualifiedName()).isEqualTo("InvoiceController.total");
        assertThat(graph.callees()).extracting(node -> node.symbol().qualifiedName())
                .containsExactly("InvoiceService.total");
    }

    @Test
    void typescript_acrossFiles() {
        assertThat(navigation.definitionsNamed(Fixtures.CODE, "formatAmount").definitions())
                .extracting(StoredSymbol::path).containsExactly("web/src/invoice.ts");
        assertThat(navigation.references(Fixtures.CODE, "formatAmount", 50).references())
                .extracting(hit -> hit.reference().kind(), hit -> hit.reference().enclosing())
                .containsExactly(tuple("import", null), tuple("call", "InvoiceView"));
    }

    @Test
    void statusCountsSymbolsAndReferences() {
        var active = index.status(List.of(Fixtures.CODE)).get(Fixtures.CODE).activeRevision();

        assertThat(active.symbolCount()).isGreaterThanOrEqualTo(12);
        assertThat(active.referenceCount()).isGreaterThanOrEqualTo(10);
    }

    @Test
    void mcpTools_answerWithPrecisionAndLocations() {
        try (McpTestClient client = McpTestClient.connect("http://localhost:" + PORT, "/mcp",
                tokens.withRoles(CONTENT_READ))) {
            String definition = client.call("find_definition", Map.of("repository", Fixtures.CODE,
                    "filePath", SERVICE, "line", 13, "column", column(SERVICE, 13, "findById"))).text();
            assertThat(definition).contains("\"precision\":\"heuristic\"")
                    .contains("\"filePath\":\"" + REPOSITORY + "\"")
                    .contains("\"qualifiedName\":\"InvoiceRepository.findById\"");

            String references = client.call("find_references", Map.of("repository", Fixtures.CODE,
                    "symbolName", "InvoiceService")).text();
            assertThat(references).contains("\"totalCount\":").contains("\"enclosingSymbol\":\"InvoiceController")
                    .contains("\"lineText\":");

            String graph = client.call("get_call_graph", Map.of("repository", Fixtures.CODE,
                    "symbolName", "load", "depth", 2)).text();
            assertThat(graph).contains("\"qualifiedName\":\"InvoiceService.total\"")
                    .contains("\"qualifiedName\":\"InvoiceController.total\"")
                    .contains("\"qualifiedName\":\"Invoice.empty\"");

            McpTestClient.ToolResult missing = client.call("find_references", Map.of("repository", Fixtures.CODE,
                    "filePath", SERVICE, "line", 2, "column", 0));
            assertThat(missing.errorCode()).isEqualTo("SYMBOL_NOT_FOUND");
            assertThat(client.call("find_definition", Map.of("repository", Fixtures.CODE)).errorCode())
                    .isEqualTo("INVALID_POSITION");
        }
    }

    private static int column(String path, int line, String identifier) {
        String content = switch (path) {
            case SERVICE -> serviceLine(line);
            default -> throw new IllegalArgumentException(path);
        };
        return content.indexOf(identifier);
    }

    private static String serviceLine(int line) {
        return switch (line) {
            case 12 -> "    public Invoice load(String invoiceId) {";
            case 13 -> "        Invoice invoice = repository.findById(invoiceId);";
            default -> throw new IllegalArgumentException("line " + line);
        };
    }
}
