package ch.admin.bit.jeap.context.domain.port;

/**
 * A use of a name in a file. Which definition it refers to is decided when it is looked up, by name - the index
 * stores what the code says, not a resolution that a change in another file could make stale.
 *
 * @param path      the file
 * @param name      the identifier used
 * @param kind      {@code call}, {@code instantiation}, {@code type_reference}, {@code inheritance}, {@code import}
 * @param line      1-based
 * @param column    0-based start of the identifier
 * @param endColumn 0-based end of the identifier, exclusive
 * @param enclosing the qualified name of the definition the use is in, if any - the caller of a call
 */
public record StoredReference(String path, String name, String kind, int line, int column, int endColumn,
                              String enclosing) {
}
