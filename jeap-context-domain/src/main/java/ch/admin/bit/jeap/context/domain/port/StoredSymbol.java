package ch.admin.bit.jeap.context.domain.port;

/**
 * A definition found in a file: a type, method, constructor, field, function, interface or type alias.
 *
 * @param path          the file
 * @param name          the simple name
 * @param qualifiedName the name with its enclosing definitions, joined with {@code .} ({@code OrderController.findById})
 * @param kind          {@code class}, {@code method}, {@code function}, ...
 * @param container     the qualified name of the enclosing definition, if any
 * @param startLine     first line of the definition, 1-based
 * @param startColumn   column of the definition's first character, 0-based (UTF-8 bytes, as Tree-sitter counts)
 * @param endLine       last line, inclusive
 * @param nameLine      line of the name
 * @param nameColumn    column of the name, 0-based
 * @param signature     the declaration's first line, up to its body
 * @param docComment    the documentation comment before it, if any
 * @param visibility    {@code public}, {@code protected}, {@code private}, {@code package} or {@code export}, if known
 */
public record StoredSymbol(String path, String name, String qualifiedName, String kind, String container,
                           int startLine, int startColumn, int endLine, int nameLine, int nameColumn,
                           String signature, String docComment, String visibility) {
}
