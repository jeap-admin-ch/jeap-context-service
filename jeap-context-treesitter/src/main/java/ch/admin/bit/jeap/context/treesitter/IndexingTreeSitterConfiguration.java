package ch.admin.bit.jeap.context.treesitter;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtractor;
import ch.admin.bit.jeap.context.treesitter.TreeSitterSymbolExtractor.ReferenceRule;
import ch.admin.bit.jeap.context.treesitter.TreeSitterSymbolExtractor.Rules;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.treesitter.TreeSitterJava;
import org.treesitter.TreeSitterJavascript;
import org.treesitter.TreeSitterTsx;
import org.treesitter.TreeSitterTypescript;

import java.util.Map;
import java.util.Set;

/**
 * The Tree-sitter chunking strategies and symbol extractors for Java, JavaScript, TypeScript and TSX.
 */
@AutoConfiguration
public class IndexingTreeSitterConfiguration {

    private static final Set<String> SCRIPT_CONTAINERS = Set.of("class_declaration", "abstract_class_declaration",
            "internal_module", "module");
    private static final Set<String> SCRIPT_DECLARATIONS = Set.of("function_declaration",
            "generator_function_declaration", "lexical_declaration", "variable_declaration", "method_definition",
            "public_field_definition", "field_definition", "method_signature", "abstract_method_signature",
            "interface_declaration", "type_alias_declaration", "enum_declaration");
    private static final Map<String, String> SCRIPT_KINDS = Map.of(
            "lexical_declaration", "variable", "variable_declaration", "variable",
            "public_field_definition", "field", "method_definition", "method", "method_signature", "method",
            "abstract_method_signature", "method", "type_alias_declaration", "type", "internal_module", "namespace");

    @Bean
    ContentChunker treeSitterJavaChunker() {
        return new TreeSitterChunker(new TreeSitterChunker.Grammar("treesitter-java", Set.of("java"),
                TreeSitterJava::new,
                Set.of("class_declaration", "interface_declaration", "enum_declaration", "record_declaration",
                        "annotation_type_declaration"),
                Set.of("method_declaration", "constructor_declaration", "compact_constructor_declaration",
                        "field_declaration", "constant_declaration", "annotation_type_element_declaration"),
                Map.of("annotation_type_declaration", "annotation", "compact_constructor_declaration", "constructor",
                        "constant_declaration", "field", "annotation_type_element_declaration", "element")));
    }

    @Bean
    ContentChunker treeSitterJavascriptChunker() {
        return new TreeSitterChunker(new TreeSitterChunker.Grammar("treesitter-javascript", Set.of("javascript"),
                TreeSitterJavascript::new, SCRIPT_CONTAINERS, SCRIPT_DECLARATIONS, SCRIPT_KINDS));
    }

    @Bean
    ContentChunker treeSitterTypescriptChunker() {
        return new TreeSitterChunker(new TreeSitterChunker.Grammar("treesitter-typescript", Set.of("typescript"),
                TreeSitterTypescript::new, SCRIPT_CONTAINERS, SCRIPT_DECLARATIONS, SCRIPT_KINDS));
    }

    @Bean
    ContentChunker treeSitterTsxChunker() {
        return new TreeSitterChunker(new TreeSitterChunker.Grammar("treesitter-tsx", Set.of("tsx"),
                TreeSitterTsx::new, SCRIPT_CONTAINERS, SCRIPT_DECLARATIONS, SCRIPT_KINDS));
    }

    private static final Map<String, String> SCRIPT_DEFINITIONS = Map.ofEntries(
            Map.entry("function_declaration", "function"), Map.entry("generator_function_declaration", "function"),
            Map.entry("class_declaration", "class"), Map.entry("abstract_class_declaration", "class"),
            Map.entry("method_definition", "method"), Map.entry("method_signature", "method"),
            Map.entry("abstract_method_signature", "method"), Map.entry("interface_declaration", "interface"),
            Map.entry("type_alias_declaration", "type"), Map.entry("enum_declaration", "enum"),
            Map.entry("variable_declarator", "variable"), Map.entry("public_field_definition", "field"));
    private static final Map<String, ReferenceRule> SCRIPT_REFERENCES = Map.of(
            "call_expression", new ReferenceRule("call", "function"),
            "new_expression", new ReferenceRule("instantiation", "constructor"),
            "extends_clause", new ReferenceRule("inheritance", "*"),
            "implements_clause", new ReferenceRule("inheritance", "*"),
            "extends_type_clause", new ReferenceRule("inheritance", "*"),
            "import_specifier", new ReferenceRule("import", "name"),
            "jsx_opening_element", new ReferenceRule("instantiation", "name"),
            "jsx_self_closing_element", new ReferenceRule("instantiation", "name"));

    @Bean
    SymbolExtractor treeSitterJavaSymbols() {
        return new TreeSitterSymbolExtractor(new Rules("symbols-java", Set.of("java"), TreeSitterJava::new,
                Map.ofEntries(
                        Map.entry("class_declaration", "class"), Map.entry("interface_declaration", "interface"),
                        Map.entry("enum_declaration", "enum"), Map.entry("record_declaration", "record"),
                        Map.entry("annotation_type_declaration", "annotation"),
                        Map.entry("method_declaration", "method"), Map.entry("constructor_declaration", "constructor"),
                        Map.entry("compact_constructor_declaration", "constructor"),
                        Map.entry("field_declaration", "field"), Map.entry("enum_constant", "constant")),
                Map.of(
                        "method_invocation", new ReferenceRule("call", "name"),
                        "object_creation_expression", new ReferenceRule("instantiation", "type"),
                        "method_reference", new ReferenceRule("call", null),
                        "superclass", new ReferenceRule("inheritance", "*"),
                        "super_interfaces", new ReferenceRule("inheritance", "*"),
                        "extends_interfaces", new ReferenceRule("inheritance", "*"),
                        "import_declaration", new ReferenceRule("import", null),
                        "marker_annotation", new ReferenceRule("type_reference", "name"),
                        "annotation", new ReferenceRule("type_reference", "name")),
                Set.of("type_identifier")));
    }

    @Bean
    SymbolExtractor treeSitterScriptSymbols() {
        return new TreeSitterSymbolExtractor(new Rules("symbols-javascript", Set.of("javascript"),
                TreeSitterJavascript::new, SCRIPT_DEFINITIONS, SCRIPT_REFERENCES, Set.of()));
    }

    @Bean
    SymbolExtractor treeSitterTypescriptSymbols() {
        return new TreeSitterSymbolExtractor(new Rules("symbols-typescript", Set.of("typescript"),
                TreeSitterTypescript::new, SCRIPT_DEFINITIONS, SCRIPT_REFERENCES, Set.of("type_identifier")));
    }

    @Bean
    SymbolExtractor treeSitterTsxSymbols() {
        return new TreeSitterSymbolExtractor(new Rules("symbols-tsx", Set.of("tsx"),
                TreeSitterTsx::new, SCRIPT_DEFINITIONS, SCRIPT_REFERENCES, Set.of("type_identifier")));
    }
}
