package ch.admin.bit.jeap.context.treesitter;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.treesitter.TSLanguage;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Source code by declaration, parsed with Tree-sitter: a type is a section with its header, every member is a section
 * of its own with the type as path ({@code OrderController > findOrderById}). Top-level functions, interfaces and type
 * aliases of JavaScript and TypeScript alike.
 * <p>
 * A file Tree-sitter parses with errors is chunked generically - the strategy reports it, and it is counted as a
 * fallback. If the native library of Tree-sitter cannot be loaded on this platform, the strategy declares itself
 * unsupported for every file, logs it once, and everything is chunked generically.
 */
public class TreeSitterChunker implements ContentChunker {

    private static final Logger log = LoggerFactory.getLogger(TreeSitterChunker.class);

    /**
     * @param strategy     the strategy id
     * @param languages    the file languages ({@link FileClassifier}) it parses
     * @param language     creates the Tree-sitter language
     * @param containers   node types holding members: their header is a section, their members are sections
     * @param declarations node types that are one section each
     * @param kinds        the symbol kind of a node type, where it differs from the type
     */
    public record Grammar(String strategy, Set<String> languages, Supplier<TSLanguage> language,
                          Set<String> containers, Set<String> declarations, Map<String, String> kinds) {
    }

    private static final Set<String> WRAPPERS = Set.of("export_statement", "enum_body_declarations",
            "ambient_declaration", "decorated_definition");

    private final Grammar grammar;
    private volatile Boolean available;

    public TreeSitterChunker(Grammar grammar) {
        this.grammar = grammar;
    }

    @Override
    public String strategy() {
        return grammar.strategy();
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public boolean supports(FileClassifier.FileClass fileClass) {
        return grammar.languages().contains(fileClass.language()) && available();
    }

    @Override
    public List<Section> sections(String text, List<String> lines) {
        TSParser parser = new TSParser();
        try {
            parser.setLanguage(grammar.language().get());
            TSTree tree = parser.parseString(null, text);
            try {
                TSNode root = tree.getRootNode();
                if (root.hasError()) {
                    throw new IllegalArgumentException("syntax errors");
                }
                List<Section> sections = new ArrayList<>();
                visit(root, null, text.getBytes(StandardCharsets.UTF_8), sections);
                return sections;
            } finally {
                tree.close();
            }
        } finally {
            parser.close();
        }
    }

    private void visit(TSNode parent, String path, byte[] source, List<Section> sections) {
        for (int i = 0; i < parent.getNamedChildCount(); i++) {
            TSNode node = parent.getNamedChild(i);
            String type = node.getType();
            if (WRAPPERS.contains(type)) {
                // export const x = ..., the methods of an enum: the declaration is inside
                int before = sections.size();
                visit(node, path, source, sections);
                if (sections.size() > before && "export_statement".equals(type)) {
                    widenFirst(sections, before, node);
                }
                continue;
            }
            if (grammar.containers().contains(type)) {
                container(node, path, source, sections);
            } else if (grammar.declarations().contains(type)) {
                String name = name(node, source);
                sections.add(new Section(startLine(node), endLine(node), join(path, name), name, kind(type)));
            }
        }
    }

    private void container(TSNode node, String path, byte[] source, List<Section> sections) {
        String name = name(node, source);
        String containerPath = join(path, name);
        TSNode body = node.getChildByFieldName("body");
        int before = sections.size();
        if (body != null && !body.isNull()) {
            visit(body, containerPath, source, sections);
        }
        if (sections.size() == before) {
            sections.add(new Section(startLine(node), endLine(node), containerPath, name, kind(node.getType())));
            return;
        }
        // the header - annotations, signature, up to the first member - is the container's own section
        int firstMember = sections.get(before).startLine();
        if (firstMember > startLine(node)) {
            sections.add(before, new Section(startLine(node), firstMember - 1, containerPath, name,
                    kind(node.getType())));
        }
    }

    /** {@code export} belongs to the declaration it exports: the section starts with it. */
    private static void widenFirst(List<Section> sections, int index, TSNode exportStatement) {
        Section first = sections.get(index);
        int start = startLine(exportStatement);
        if (start < first.startLine()) {
            sections.set(index, new Section(start, first.endLine(), first.headingPath(), first.symbolName(),
                    first.symbolKind()));
        }
    }

    private static String name(TSNode node, byte[] source) {
        TSNode name = node.getChildByFieldName("name");
        if (name == null || name.isNull()) {
            // const orderList = () => ..., private final OrderRepository repository;
            for (int i = 0; i < node.getNamedChildCount(); i++) {
                TSNode child = node.getNamedChild(i);
                if (child.getType().endsWith("declarator")) {
                    name = child.getChildByFieldName("name");
                    break;
                }
            }
        }
        if (name == null || name.isNull()) {
            return node.getType();
        }
        return new String(source, name.getStartByte(), name.getEndByte() - name.getStartByte(), StandardCharsets.UTF_8);
    }

    private String kind(String type) {
        return grammar.kinds().getOrDefault(type, type.replace("_declaration", "").replace("_definition", ""));
    }

    private static String join(String path, String name) {
        return path == null ? name : path + " > " + name;
    }

    private static int startLine(TSNode node) {
        return node.getStartPoint().getRow() + 1;
    }

    private static int endLine(TSNode node) {
        return node.getEndPoint().getRow() + 1;
    }

    private boolean available() {
        Boolean result = available;
        if (result == null) {
            try {
                grammar.language().get();
                result = true;
            } catch (LinkageError | RuntimeException e) {
                log.warn("Tree-sitter grammar {} is not available on this platform, files are chunked generically: {}",
                        grammar.strategy(), e.toString());
                result = false;
            }
            available = result;
        }
        return result;
    }
}
