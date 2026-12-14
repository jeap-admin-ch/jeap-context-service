package ch.admin.bit.jeap.context.mcp;

import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.navigation.CodeNavigation;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.ReferenceHit;
import ch.admin.bit.jeap.context.domain.port.StoredSymbol;
import ch.admin.bit.jeap.mcp.McpToolException;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Code navigation over MCP: definitions, references and call graphs of Java, JavaScript, TypeScript and TSX. A symbol
 * is given either by a position ({@code filePath}, {@code line}, {@code column}, as project-rag takes it) or by its
 * name. Answers are heuristic - matched by name within the repository - and say so.
 */
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
@PreAuthorize("@contextAnonymousAccess or hasRole('contextindex', 'read')")
public class NavigationTools {

    private static final int DEFAULT_REFERENCES = 50;
    private static final int MAX_REFERENCES = 200;
    private static final int DEFAULT_DEPTH = 2;
    private static final int MAX_DEPTH = 5;

    private final RepositoryCatalog catalog;
    private final CodeNavigation navigation;
    private final IndexRepository index;

    public NavigationTools(RepositoryCatalog catalog, CodeNavigation navigation, IndexRepository index) {
        this.catalog = catalog;
        this.navigation = navigation;
        this.index = index;
    }

    @McpTool(name = "find_definition", description = """
            Finds where a symbol (class, method, function, field, interface, type) is defined, given its position in \
            a file (filePath, line, column - e.g. of a call) or its name. Heuristic: names are matched within the \
            repository without type information, so an ambiguous name returns all candidates. Covers main code \
            only, not test code.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, openWorldHint = false))
    public DefinitionResult findDefinition(
            @McpToolParam(description = "Repository id", required = true) String repository,
            @McpToolParam(description = "File of the position", required = false) String filePath,
            @McpToolParam(description = "Line of the position, 1-based", required = false) Integer line,
            @McpToolParam(description = "Column of the position, 0-based", required = false) Integer column,
            @McpToolParam(description = "Or: the symbol's name, e.g. OrderService or findById", required = false)
            String symbolName) {
        requireKnown(repository);
        CodeNavigation.Definitions definitions = symbolName != null && !symbolName.isBlank()
                ? navigation.definitionsNamed(repository, symbolName)
                : navigation.definitionsAt(repository, requirePath(filePath), requireLine(line), column(column));
        return new DefinitionResult(repository, commitSha(repository), definitions.symbolName(),
                CodeNavigation.PRECISION, definitions.definitions().stream().map(NavigationTools::definition).toList());
    }

    @McpTool(name = "find_references", description = """
            Finds where a symbol is used - calls, instantiations, type references, inheritance, imports - given its \
            position in a file or its name. Heuristic: uses are matched by name within the repository. Covers main \
            code only: for the uses in tests, search with query_codebase and includeTests=true.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, openWorldHint = false))
    public ReferencesResult findReferences(
            @McpToolParam(description = "Repository id", required = true) String repository,
            @McpToolParam(description = "File of the position", required = false) String filePath,
            @McpToolParam(description = "Line of the position, 1-based", required = false) Integer line,
            @McpToolParam(description = "Column of the position, 0-based", required = false) Integer column,
            @McpToolParam(description = "Or: the symbol's name", required = false) String symbolName,
            @McpToolParam(description = "Maximum number of references (default 50, at most 200)", required = false)
            Integer limit) {
        requireKnown(repository);
        String name = symbolName != null && !symbolName.isBlank()
                ? symbolName
                : navigation.nameAt(repository, requirePath(filePath), requireLine(line), column(column))
                .orElseThrow(() -> new McpToolException("SYMBOL_NOT_FOUND",
                        "No symbol at %s:%d:%d.".formatted(filePath, line, column(column))));
        int max = limit == null || limit < 1 ? DEFAULT_REFERENCES : Math.min(limit, MAX_REFERENCES);
        CodeNavigation.References references = navigation.references(repository, name, max);
        return new ReferencesResult(repository, commitSha(repository), name, CodeNavigation.PRECISION,
                references.totalCount(), references.references().stream().map(NavigationTools::reference).toList());
    }

    @McpTool(name = "get_call_graph", description = """
            Shows what calls a method or function (callers) and what it calls (callees), to a depth, given a \
            position in it or its name. Heuristic: calls are matched to definitions by name within the repository. \
            Covers main code only: callers in tests are not shown - search with query_codebase and \
            includeTests=true for them.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, openWorldHint = false))
    public CallGraphResult getCallGraph(
            @McpToolParam(description = "Repository id", required = true) String repository,
            @McpToolParam(description = "File of the position", required = false) String filePath,
            @McpToolParam(description = "Line of the position, 1-based", required = false) Integer line,
            @McpToolParam(description = "Column of the position, 0-based", required = false) Integer column,
            @McpToolParam(description = "Or: the method's or function's name", required = false) String symbolName,
            @McpToolParam(description = "Levels to follow (default 2, at most 5)", required = false) Integer depth,
            @McpToolParam(description = "Include the callers (default true)", required = false) Boolean includeCallers,
            @McpToolParam(description = "Include the callees (default true)", required = false) Boolean includeCallees) {
        requireKnown(repository);
        StoredSymbol root = (symbolName != null && !symbolName.isBlank()
                ? navigation.rootNamed(repository, symbolName)
                : navigation.rootAt(repository, requirePath(filePath), requireLine(line), column(column)))
                .orElseThrow(() -> new McpToolException("SYMBOL_NOT_FOUND",
                        "No definition found for the given position or name."));
        int levels = depth == null || depth < 1 ? DEFAULT_DEPTH : Math.min(depth, MAX_DEPTH);
        CodeNavigation.CallGraph graph = navigation.callGraph(repository, root, levels,
                includeCallers == null || includeCallers, includeCallees == null || includeCallees);
        return new CallGraphResult(repository, commitSha(repository), CodeNavigation.PRECISION, definition(root),
                graph.callers().stream().map(NavigationTools::node).toList(),
                graph.callees().stream().map(NavigationTools::node).toList());
    }

    private void requireKnown(String repository) {
        if (!catalog.isKnown(repository)) {
            throw new McpToolException("REPOSITORY_NOT_FOUND",
                    "Unknown repository '%s'. get_statistics lists the repositories.".formatted(repository));
        }
    }

    private String commitSha(String repository) {
        return index.activeCommitSha(repository).orElseThrow(() -> new McpToolException("REPOSITORY_NOT_INDEXED",
                "The repository '%s' is not indexed yet.".formatted(repository)));
    }

    private static String requirePath(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            throw new McpToolException("INVALID_POSITION", "Give either symbolName, or filePath, line and column.");
        }
        return filePath;
    }

    private static int requireLine(Integer line) {
        if (line == null || line < 1) {
            throw new McpToolException("INVALID_POSITION", "line is 1-based and required with filePath.");
        }
        return line;
    }

    private static int column(Integer column) {
        return column == null || column < 0 ? 0 : column;
    }

    private static Definition definition(StoredSymbol symbol) {
        return new Definition(symbol.path(), symbol.name(), symbol.qualifiedName(), symbol.kind(), symbol.startLine(),
                symbol.endLine(), symbol.nameLine(), symbol.nameColumn(), symbol.signature(), symbol.docComment(),
                symbol.visibility());
    }

    private static Reference reference(ReferenceHit hit) {
        var reference = hit.reference();
        return new Reference(reference.path(), reference.line(), reference.column(), reference.endColumn(),
                reference.kind(), reference.enclosing(), hit.lineText());
    }

    private static Node node(CodeNavigation.CallGraphNode node) {
        StoredSymbol symbol = node.symbol();
        return new Node(symbol.name(), symbol.qualifiedName(), symbol.kind(), symbol.path(), symbol.startLine(),
                symbol.endLine(), node.callLine(), node.children().stream().map(NavigationTools::node).toList());
    }

    /**
     * @param symbolName  the name looked up
     * @param precision   {@code heuristic}: matched by name, not by types
     * @param definitions the candidates, the most likely first
     */
    public record DefinitionResult(String repository, String commitSha, String symbolName, String precision,
                                   List<Definition> definitions) {
    }

    /**
     * @param line       line of the name, 1-based
     * @param column     column of the name, 0-based
     * @param signature  the declaration up to its body
     * @param visibility {@code public}, {@code protected}, {@code private}, {@code package} or {@code export}
     */
    public record Definition(String filePath, String name, String qualifiedName, String kind, int startLine,
                             int endLine, int line, int column, String signature, String docComment,
                             String visibility) {
    }

    /**
     * @param totalCount all references, of which {@code references} are the first
     */
    public record ReferencesResult(String repository, String commitSha, String symbolName, String precision,
                                   int totalCount, List<Reference> references) {
    }

    /**
     * @param kind            {@code call}, {@code instantiation}, {@code type_reference}, {@code inheritance},
     *                        {@code import}
     * @param enclosingSymbol the definition the reference is in
     * @param lineText        the line, trimmed
     */
    public record Reference(String filePath, int line, int column, int endColumn, String kind, String enclosingSymbol,
                            String lineText) {
    }

    public record CallGraphResult(String repository, String commitSha, String precision, Definition root,
                                  List<Node> callers, List<Node> callees) {
    }

    /**
     * @param callLine the line of the call: in the caller for callers, in the calling definition for callees
     * @param children the next level
     */
    public record Node(String name, String qualifiedName, String kind, String filePath, int startLine, int endLine,
                       int callLine, List<Node> children) {
    }
}
