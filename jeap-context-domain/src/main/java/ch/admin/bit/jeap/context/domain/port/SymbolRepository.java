package ch.admin.bit.jeap.context.domain.port;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The definitions and references of the indexed code, per revision like the chunks. Lookups read the active revision
 * of a repository. There are none of test code: navigation covers main code only.
 */
public interface SymbolRepository {

    void insert(UUID revisionId, String repositoryId, List<StoredSymbol> symbols, List<StoredReference> references);

    /** The identifier at a position: a reference there, or the name of a definition. */
    Optional<String> identifierAt(String repositoryId, String path, int line, int column);

    /** The definition whose name is at a position, if any. */
    Optional<StoredSymbol> definitionNamedAt(String repositoryId, String path, int line, int column);

    /** The innermost definition containing a line. */
    Optional<StoredSymbol> definitionContaining(String repositoryId, String path, int line);

    /** The definitions with a simple name, those in {@code preferredPath} first. */
    List<StoredSymbol> definitionsNamed(String repositoryId, String name, String preferredPath, int limit);

    /** The definition with a qualified name in a file. */
    Optional<StoredSymbol> definition(String repositoryId, String path, String qualifiedName);

    /** References to a name, of the given kinds (all if empty), in file and line order. */
    List<ReferenceHit> referencesNamed(String repositoryId, String name, Collection<String> kinds, int limit);

    int countReferencesNamed(String repositoryId, String name, Collection<String> kinds);

    /** References of the given kinds inside a definition - the calls it makes. */
    List<StoredReference> referencesWithin(String repositoryId, String path, String enclosing,
                                           Collection<String> kinds);
}
