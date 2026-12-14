package ch.admin.bit.jeap.context.domain.navigation;

import ch.admin.bit.jeap.context.domain.port.ReferenceHit;
import ch.admin.bit.jeap.context.domain.port.StoredReference;
import ch.admin.bit.jeap.context.domain.port.StoredSymbol;
import ch.admin.bit.jeap.context.domain.port.SymbolRepository;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Definitions, references and call graphs of the indexed code, within one repository.
 * <p>
 * <b>Heuristic, and said so.</b> Definitions and references come from the syntax tree; a reference is matched to
 * definitions by its name, without types or imports. So an overloaded or common name has several candidates, a call
 * through an interface leads to the interface, and a renamed import is not followed. Every answer carries the
 * precision {@value #PRECISION}, and ambiguous lookups return all candidates instead of guessing one - the same
 * baseline project-rag offers.
 * <p>
 * <b>Main code only.</b> Test code has no symbols ({@code SymbolExtraction.covers}), so no definition, reference or
 * caller is in a test; the uses in tests are found with the search, which includes test code when asked to.
 */
public class CodeNavigation {

    public static final String PRECISION = "heuristic";

    private static final Set<String> CALL_KINDS = Set.of("call", "instantiation");
    private static final int MAX_DEFINITIONS = 20;
    private static final int MAX_CALLERS_PER_NODE = 50;
    private static final int MAX_NODES = 200;

    private final SymbolRepository symbols;

    public CodeNavigation(SymbolRepository symbols) {
        this.symbols = symbols;
    }

    /**
     * @param symbolName  the name looked up
     * @param definitions the candidates, the most likely first; empty if the name is defined nowhere in the repository
     */
    public record Definitions(String symbolName, List<StoredSymbol> definitions) {
    }

    /**
     * @param totalCount all references to the name, of which {@code references} are the first
     */
    public record References(String symbolName, int totalCount, List<ReferenceHit> references) {
    }

    /**
     * @param symbol   the definition
     * @param callLine for a callee, the line of the call in its caller; for a caller, the line of its call
     * @param children the next level, if the depth allows
     */
    public record CallGraphNode(StoredSymbol symbol, int callLine, List<CallGraphNode> children) {
    }

    /**
     * @param root    the definition the graph is about
     * @param callers what calls it
     * @param callees what it calls
     */
    public record CallGraph(StoredSymbol root, List<CallGraphNode> callers, List<CallGraphNode> callees) {
    }

    /** The definitions of the symbol at a position: the definition itself if the position is on its name. */
    public Definitions definitionsAt(String repositoryId, String path, int line, int column) {
        Optional<StoredSymbol> definition = symbols.definitionNamedAt(repositoryId, path, line, column);
        if (definition.isPresent()) {
            return new Definitions(definition.get().name(), List.of(definition.get()));
        }
        return symbols.identifierAt(repositoryId, path, line, column)
                .map(name -> new Definitions(name, symbols.definitionsNamed(repositoryId, name, path, MAX_DEFINITIONS)))
                .orElseGet(() -> new Definitions(null, List.of()));
    }

    public Definitions definitionsNamed(String repositoryId, String name) {
        return new Definitions(name, symbols.definitionsNamed(repositoryId, name, null, MAX_DEFINITIONS));
    }

    /** The name at a position: of a reference there, or of the definition named there. */
    public Optional<String> nameAt(String repositoryId, String path, int line, int column) {
        return symbols.identifierAt(repositoryId, path, line, column);
    }

    public References references(String repositoryId, String name, int limit) {
        return new References(name, symbols.countReferencesNamed(repositoryId, name, Set.of()),
                symbols.referencesNamed(repositoryId, name, Set.of(), limit));
    }

    /** The definition a call graph starts from: the one named at the position, called there, or containing it. */
    public Optional<StoredSymbol> rootAt(String repositoryId, String path, int line, int column) {
        Optional<StoredSymbol> named = symbols.definitionNamedAt(repositoryId, path, line, column);
        if (named.isPresent()) {
            return named;
        }
        Optional<StoredSymbol> called = symbols.identifierAt(repositoryId, path, line, column)
                .flatMap(name -> symbols.definitionsNamed(repositoryId, name, path, 1).stream().findFirst());
        return called.isPresent() ? called : symbols.definitionContaining(repositoryId, path, line);
    }

    public Optional<StoredSymbol> rootNamed(String repositoryId, String name) {
        return symbols.definitionsNamed(repositoryId, name, null, 1).stream().findFirst();
    }

    public CallGraph callGraph(String repositoryId, StoredSymbol root, int depth, boolean withCallers,
                               boolean withCallees) {
        int[] budget = {MAX_NODES};
        List<CallGraphNode> callers = withCallers
                ? callers(repositoryId, root, depth, new HashSet<>(Set.of(key(root))), budget)
                : List.of();
        List<CallGraphNode> callees = withCallees
                ? callees(repositoryId, root, depth, new HashSet<>(Set.of(key(root))), budget)
                : List.of();
        return new CallGraph(root, callers, callees);
    }

    private List<CallGraphNode> callees(String repositoryId, StoredSymbol caller, int depth, Set<String> visited,
                                        int[] budget) {
        Map<String, Integer> calledNames = new LinkedHashMap<>();
        for (StoredReference call : symbols.referencesWithin(repositoryId, caller.path(), caller.qualifiedName(),
                CALL_KINDS)) {
            calledNames.putIfAbsent(call.name(), call.line());
        }
        List<CallGraphNode> nodes = new ArrayList<>();
        for (Map.Entry<String, Integer> called : calledNames.entrySet()) {
            // a definition does not call itself because a callee has its name: invoiceService.total() in total()
            List<StoredSymbol> candidates = symbols.definitionsNamed(repositoryId, called.getKey(), caller.path(), 5);
            Optional<StoredSymbol> callee = candidates.stream()
                    .filter(candidate -> !key(candidate).equals(key(caller)))
                    .findFirst()
                    .or(() -> candidates.stream().findFirst());
            if (callee.isEmpty() || budget[0] <= 0) {
                continue;
            }
            budget[0]--;
            boolean expand = depth > 1 && visited.add(key(callee.get()));
            nodes.add(new CallGraphNode(callee.get(), called.getValue(),
                    expand ? callees(repositoryId, callee.get(), depth - 1, visited, budget) : List.of()));
        }
        return nodes;
    }

    private List<CallGraphNode> callers(String repositoryId, StoredSymbol callee, int depth, Set<String> visited,
                                        int[] budget) {
        Set<String> seen = new LinkedHashSet<>();
        List<CallGraphNode> nodes = new ArrayList<>();
        for (ReferenceHit hit : symbols.referencesNamed(repositoryId, callee.name(), CALL_KINDS,
                MAX_CALLERS_PER_NODE)) {
            StoredReference call = hit.reference();
            if (call.enclosing() == null || !seen.add(call.path() + "#" + call.enclosing()) || budget[0] <= 0) {
                continue;
            }
            Optional<StoredSymbol> caller = symbols.definition(repositoryId, call.path(), call.enclosing());
            if (caller.isEmpty()) {
                continue;
            }
            budget[0]--;
            boolean expand = depth > 1 && visited.add(key(caller.get()));
            nodes.add(new CallGraphNode(caller.get(), call.line(),
                    expand ? callers(repositoryId, caller.get(), depth - 1, visited, budget) : List.of()));
        }
        return nodes;
    }

    private static String key(StoredSymbol symbol) {
        return symbol.path() + "#" + symbol.qualifiedName();
    }
}
