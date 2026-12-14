package ch.admin.bit.jeap.context.persistence;

import ch.admin.bit.jeap.db.tx.RetryOnDatabaseFailover;
import ch.admin.bit.jeap.context.domain.port.ReferenceHit;
import ch.admin.bit.jeap.context.domain.port.StoredReference;
import ch.admin.bit.jeap.context.domain.port.StoredSymbol;
import ch.admin.bit.jeap.context.domain.port.SymbolRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Definitions and references in PostgreSQL. Every lookup joins the active revision of the repository.
 */
public class JdbcSymbolRepository implements SymbolRepository {

    private static final String SYMBOL_COLUMNS = """
            y.path, y.name, y.qualified_name, y.kind, y.container, y.start_line, y.start_column, y.end_line,
            y.name_line, y.name_column, y.signature, y.doc_comment, y.visibility""";

    private static final String ACTIVE = "JOIN repository_state s ON s.active_revision_id = %s.revision_id "
            + "AND s.repository_id = ?";

    private static final RowMapper<StoredSymbol> SYMBOL = (rs, row) -> new StoredSymbol(rs.getString(1),
            rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6), rs.getInt(7),
            rs.getInt(8), rs.getInt(9), rs.getInt(10), rs.getString(11), rs.getString(12), rs.getString(13));

    private static final RowMapper<StoredReference> REFERENCE = (rs, row) -> new StoredReference(rs.getString(1),
            rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getString(7));

    private final JdbcTemplate jdbc;

    public JdbcSymbolRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(UUID revisionId, String repositoryId, List<StoredSymbol> symbols,
                       List<StoredReference> references) {
        jdbc.batchUpdate("""
                INSERT INTO symbol (revision_id, repository_id, path, name, qualified_name, kind, container, start_line,
                                    start_column, end_line, name_line, name_column, signature, doc_comment, visibility)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, symbols, 500, (ps, symbol) -> {
            ps.setObject(1, revisionId);
            ps.setString(2, repositoryId);
            ps.setString(3, symbol.path());
            ps.setString(4, symbol.name());
            ps.setString(5, symbol.qualifiedName());
            ps.setString(6, symbol.kind());
            ps.setString(7, symbol.container());
            ps.setInt(8, symbol.startLine());
            ps.setInt(9, symbol.startColumn());
            ps.setInt(10, symbol.endLine());
            ps.setInt(11, symbol.nameLine());
            ps.setInt(12, symbol.nameColumn());
            ps.setString(13, symbol.signature());
            ps.setString(14, symbol.docComment());
            ps.setString(15, symbol.visibility());
        });
        jdbc.batchUpdate("""
                INSERT INTO symbol_reference (revision_id, repository_id, path, name, kind, line, start_column,
                                              end_column, enclosing)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, references, 500, (ps, reference) -> {
            ps.setObject(1, revisionId);
            ps.setString(2, repositoryId);
            ps.setString(3, reference.path());
            ps.setString(4, reference.name());
            ps.setString(5, reference.kind());
            ps.setInt(6, reference.line());
            ps.setInt(7, reference.column());
            ps.setInt(8, reference.endColumn());
            ps.setString(9, reference.enclosing());
        });
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Optional<String> identifierAt(String repositoryId, String path, int line, int column) {
        Optional<String> reference = jdbc.query("SELECT r.name FROM symbol_reference r " + ACTIVE.formatted("r")
                        + " WHERE r.path = ? AND r.line = ? AND ? >= r.start_column AND ? < r.end_column LIMIT 1",
                (rs, row) -> rs.getString(1), repositoryId, path, line, column, column).stream().findFirst();
        return reference.isPresent()
                ? reference
                : definitionNamedAt(repositoryId, path, line, column).map(StoredSymbol::name);
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Optional<StoredSymbol> definitionNamedAt(String repositoryId, String path, int line, int column) {
        return jdbc.query("SELECT " + SYMBOL_COLUMNS + " FROM symbol y " + ACTIVE.formatted("y")
                        + " WHERE y.path = ? AND y.name_line = ? AND ? >= y.name_column"
                        + " AND ? < y.name_column + octet_length(y.name) LIMIT 1",
                SYMBOL, repositoryId, path, line, column, column).stream().findFirst();
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Optional<StoredSymbol> definitionContaining(String repositoryId, String path, int line) {
        return jdbc.query("SELECT " + SYMBOL_COLUMNS + " FROM symbol y " + ACTIVE.formatted("y")
                        + " WHERE y.path = ? AND ? BETWEEN y.start_line AND y.end_line"
                        + " ORDER BY y.end_line - y.start_line, y.start_line DESC LIMIT 1",
                SYMBOL, repositoryId, path, line).stream().findFirst();
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public List<StoredSymbol> definitionsNamed(String repositoryId, String name, String preferredPath, int limit) {
        // the same file first, then types before members, then by path
        return jdbc.query("SELECT " + SYMBOL_COLUMNS + " FROM symbol y " + ACTIVE.formatted("y")
                        + " WHERE y.name = ?"
                        + " ORDER BY (y.path = ?) DESC, (y.kind IN ('class', 'interface', 'record', 'enum')) DESC,"
                        + " y.path, y.start_line LIMIT ?",
                SYMBOL, repositoryId, name, preferredPath == null ? "" : preferredPath, limit);
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Optional<StoredSymbol> definition(String repositoryId, String path, String qualifiedName) {
        return jdbc.query("SELECT " + SYMBOL_COLUMNS + " FROM symbol y " + ACTIVE.formatted("y")
                        + " WHERE y.path = ? AND y.qualified_name = ? ORDER BY y.start_line LIMIT 1",
                SYMBOL, repositoryId, path, qualifiedName).stream().findFirst();
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public List<ReferenceHit> referencesNamed(String repositoryId, String name, Collection<String> kinds, int limit) {
        List<Object> args = new ArrayList<>(List.of(repositoryId, name));
        String kindFilter = kindFilter(kinds, args);
        args.add(limit);
        return jdbc.query("""
                SELECT r.path, r.name, r.kind, r.line, r.start_column, r.end_column, r.enclosing,
                       split_part(f.content, E'\\n', r.line)
                FROM symbol_reference r
                """ + ACTIVE.formatted("r") + """
                  JOIN indexed_file f ON f.revision_id = r.revision_id AND f.path = r.path
                WHERE r.name = ?""" + kindFilter + " ORDER BY r.path, r.line, r.start_column LIMIT ?",
                (rs, row) -> new ReferenceHit(REFERENCE.mapRow(rs, row), trim(rs.getString(8))), args.toArray());
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public int countReferencesNamed(String repositoryId, String name, Collection<String> kinds) {
        List<Object> args = new ArrayList<>(List.of(repositoryId, name));
        String kindFilter = kindFilter(kinds, args);
        Integer count = jdbc.queryForObject("SELECT count(*) FROM symbol_reference r " + ACTIVE.formatted("r")
                + " WHERE r.name = ?" + kindFilter, Integer.class, args.toArray());
        return count == null ? 0 : count;
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public List<StoredReference> referencesWithin(String repositoryId, String path, String enclosing,
                                                  Collection<String> kinds) {
        List<Object> args = new ArrayList<>(List.of(repositoryId, path, enclosing));
        String kindFilter = kindFilter(kinds, args);
        return jdbc.query("SELECT r.path, r.name, r.kind, r.line, r.start_column, r.end_column, r.enclosing"
                        + " FROM symbol_reference r " + ACTIVE.formatted("r")
                        + " WHERE r.path = ? AND r.enclosing = ?" + kindFilter + " ORDER BY r.line, r.start_column",
                REFERENCE, args.toArray());
    }

    private static String kindFilter(Collection<String> kinds, List<Object> args) {
        if (kinds.isEmpty()) {
            return "";
        }
        args.add(kinds.toArray(String[]::new));
        return " AND r.kind = ANY (?)";
    }

    private static String trim(String line) {
        if (line == null) {
            return null;
        }
        String trimmed = line.strip();
        return trimmed.length() > 300 ? trimmed.substring(0, 300) : trimmed;
    }
}
