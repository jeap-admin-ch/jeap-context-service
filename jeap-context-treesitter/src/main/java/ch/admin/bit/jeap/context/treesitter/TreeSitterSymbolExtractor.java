package ch.admin.bit.jeap.context.treesitter;

import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtractor;
import ch.admin.bit.jeap.context.domain.port.StoredReference;
import ch.admin.bit.jeap.context.domain.port.StoredSymbol;
import org.treesitter.TSLanguage;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Definitions and references of source code from the Tree-sitter syntax tree.
 * <p>
 * Definitions are the declarations of a {@link Rules} set, with their enclosing definitions as qualified name.
 * References are the names a call, an instantiation, a type, an inheritance clause, an import or a JSX element uses,
 * each with the definition it is in - which is what makes a caller of a call. Reads and writes of variables are not
 * recorded: matched by name only, they would be noise.
 */
public class TreeSitterSymbolExtractor implements SymbolExtractor {

    private static final int MAX_SIGNATURE = 200;
    private static final int MAX_DOC_COMMENT = 1000;

    /**
     * @param definitions node types that are definitions, with their kind
     * @param references  node types that are references: the kind, and the field holding the name ({@code null}: the
     *                    node itself, {@code *}: every identifier below it)
     * @param typeNames   node types that name a type wherever they are not consumed by a reference rule
     */
    public record Rules(String strategy, Set<String> languages, Supplier<TSLanguage> language,
                        Map<String, String> definitions, Map<String, ReferenceRule> references, Set<String> typeNames) {
    }

    public record ReferenceRule(String kind, String nameField) {
    }

    private final Rules rules;

    public TreeSitterSymbolExtractor(Rules rules) {
        this.rules = rules;
    }

    @Override
    public String strategy() {
        return rules.strategy();
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean supports(FileClassifier.FileClass fileClass) {
        return rules.languages().contains(fileClass.language());
    }

    @Override
    public Extraction extract(String path, String text) {
        TSParser parser = new TSParser();
        try {
            parser.setLanguage(rules.language().get());
            TSTree tree = parser.parseString(null, text);
            try {
                Walk walk = new Walk(path, text.getBytes(StandardCharsets.UTF_8));
                walk.visit(tree.getRootNode());
                return new Extraction(walk.symbols, walk.references);
            } finally {
                tree.close();
            }
        } finally {
            parser.close();
        }
    }

    private final class Walk {

        private final String path;
        private final byte[] source;
        private final List<StoredSymbol> symbols = new ArrayList<>();
        private final List<StoredReference> references = new ArrayList<>();
        private final Deque<String> enclosing = new ArrayDeque<>();
        /** Start bytes of names already recorded - as a definition's name or by a reference rule. */
        private final Set<Integer> consumed = new HashSet<>();

        private Walk(String path, byte[] source) {
            this.path = path;
            this.source = source;
        }

        private void visit(TSNode node) {
            String type = node.getType();
            boolean defined = false;
            String kind = rules.definitions().get(type);
            if (kind != null) {
                defined = define(node, type, kind);
            }
            ReferenceRule rule = rules.references().get(type);
            if (rule != null) {
                refer(node, rule);
            } else if (rules.typeNames().contains(type) && !consumed.contains(node.getStartByte())) {
                add(node, "type_reference");
            }
            for (int i = 0; i < node.getNamedChildCount(); i++) {
                visit(node.getNamedChild(i));
            }
            if (defined) {
                enclosing.pop();
            }
        }

        /** Records a definition and makes it the enclosing one of what is below it. */
        private boolean define(TSNode node, String type, String kind) {
            TSNode name = nameNode(node);
            if (name == null) {
                return false;
            }
            String simpleName = text(name);
            if ("variable_declarator".equals(type)) {
                // const OrderList = () => ... is a function; other variables are definitions only at the top level
                TSNode value = node.getChildByFieldName("value");
                boolean function = value != null && !value.isNull()
                        && Set.of("arrow_function", "function_expression", "function").contains(value.getType());
                if (!function && !enclosing.isEmpty()) {
                    return false;
                }
                kind = function ? "function" : "variable";
            }
            String container = enclosing.peek();
            String qualified = container == null ? simpleName : container + "." + simpleName;
            consumed.add(name.getStartByte());
            TSNode declaration = "variable_declarator".equals(type) || "field_declaration".equals(type)
                    ? statement(node) : node;
            symbols.add(new StoredSymbol(path, simpleName, qualified, kind, container,
                    declaration.getStartPoint().getRow() + 1, declaration.getStartPoint().getColumn(),
                    declaration.getEndPoint().getRow() + 1,
                    name.getStartPoint().getRow() + 1, name.getStartPoint().getColumn(),
                    signature(declaration), docComment(declaration), visibility(declaration)));
            enclosing.push(qualified);
            return true;
        }

        private void refer(TSNode node, ReferenceRule rule) {
            if ("*".equals(rule.nameField())) {
                identifiersBelow(node, rule.kind());
                return;
            }
            TSNode name = rule.nameField() == null ? node : node.getChildByFieldName(rule.nameField());
            if (name == null || name.isNull()) {
                return;
            }
            name = lastIdentifier(name);
            if (name != null && !consumed.contains(name.getStartByte())) {
                add(name, rule.kind());
            }
        }

        private void identifiersBelow(TSNode node, String kind) {
            if (node.getNamedChildCount() == 0) {
                if (isIdentifier(node.getType()) && !consumed.contains(node.getStartByte())) {
                    add(node, kind);
                }
                return;
            }
            for (int i = 0; i < node.getNamedChildCount(); i++) {
                TSNode child = node.getNamedChild(i);
                // List<String> in an extends clause: the type arguments are no inheritance
                if (!child.getType().equals("type_arguments")) {
                    identifiersBelow(child, kind);
                }
            }
        }

        private void add(TSNode name, String kind) {
            consumed.add(name.getStartByte());
            int line = name.getStartPoint().getRow() + 1;
            references.add(new StoredReference(path, text(name), kind, line, name.getStartPoint().getColumn(),
                    name.getEndPoint().getRow() + 1 == line ? name.getEndPoint().getColumn()
                            : name.getStartPoint().getColumn() + text(name).length(),
                    enclosing.peek()));
        }

        /** {@code a.b.C}, {@code List<Order>}, {@code this.repository.findById}: the identifier that names it. */
        private TSNode lastIdentifier(TSNode node) {
            if (isIdentifier(node.getType())) {
                return node;
            }
            TSNode named = null;
            for (String field : List.of("name", "property", "type")) {
                TSNode child = node.getChildByFieldName(field);
                if (child != null && !child.isNull()) {
                    named = child;
                    break;
                }
            }
            if (named == null) {
                for (int i = node.getNamedChildCount() - 1; i >= 0 && named == null; i--) {
                    TSNode child = node.getNamedChild(i);
                    if (!child.getType().equals("type_arguments") && !child.getType().equals("arguments")) {
                        named = child;
                    }
                }
            }
            return named == null ? null : lastIdentifier(named);
        }

        private TSNode nameNode(TSNode node) {
            TSNode name = node.getChildByFieldName("name");
            if (name == null || name.isNull()) {
                if ("field_declaration".equals(node.getType())) {
                    TSNode declarator = node.getChildByFieldName("declarator");
                    name = declarator == null || declarator.isNull() ? null : declarator.getChildByFieldName("name");
                } else {
                    return null;
                }
            }
            return name == null || name.isNull() ? null : lastIdentifier(name);
        }

        /** For a declarator: the declaration statement it is part of ({@code export const x = ...}). */
        private TSNode statement(TSNode node) {
            TSNode current = node;
            while (current.getParent() != null && !current.getParent().isNull()
                    && Set.of("lexical_declaration", "variable_declaration", "export_statement", "field_declaration")
                    .contains(current.getParent().getType())) {
                current = current.getParent();
            }
            return current;
        }

        private String signature(TSNode node) {
            TSNode body = node.getChildByFieldName("body");
            int end = body != null && !body.isNull() ? body.getStartByte() : node.getEndByte();
            String signature = new String(source, node.getStartByte(), Math.max(0, end - node.getStartByte()),
                    StandardCharsets.UTF_8).strip().replaceAll("\\s+", " ");
            return signature.length() > MAX_SIGNATURE ? signature.substring(0, MAX_SIGNATURE) : signature;
        }

        private String docComment(TSNode node) {
            TSNode previous = node.getPrevNamedSibling();
            if (previous == null || previous.isNull() || !previous.getType().contains("comment")) {
                return null;
            }
            String comment = text(previous);
            if (!comment.startsWith("/**")) {
                return null;
            }
            String cleaned = comment.replaceAll("^/\\*\\*|\\*/$", "").replaceAll("(?m)^\\s*\\* ?", "").strip();
            return cleaned.length() > MAX_DOC_COMMENT ? cleaned.substring(0, MAX_DOC_COMMENT) : cleaned;
        }

        private String visibility(TSNode node) {
            if ("export_statement".equals(node.getType()) || (node.getParent() != null && !node.getParent().isNull()
                    && "export_statement".equals(node.getParent().getType()))) {
                return "export";
            }
            for (int i = 0; i < node.getNamedChildCount(); i++) {
                TSNode child = node.getNamedChild(i);
                if (child.getType().equals("modifiers") || child.getType().equals("accessibility_modifier")) {
                    String modifiers = text(child);
                    for (String visibility : List.of("public", "protected", "private")) {
                        if (modifiers.matches("(?s).*\\b" + visibility + "\\b.*")) {
                            return visibility;
                        }
                    }
                }
            }
            return rules.strategy().equals("symbols-java") ? "package" : null;
        }

        private String text(TSNode node) {
            return new String(source, node.getStartByte(), node.getEndByte() - node.getStartByte(),
                    StandardCharsets.UTF_8);
        }

        private boolean isIdentifier(String type) {
            return type.endsWith("identifier") && !type.equals("scoped_identifier")
                    && !type.equals("scoped_type_identifier") && !type.equals("nested_identifier");
        }
    }
}
