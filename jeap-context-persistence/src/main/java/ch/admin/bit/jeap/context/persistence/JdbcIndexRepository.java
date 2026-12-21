package ch.admin.bit.jeap.context.persistence;

import ch.admin.bit.jeap.db.tx.RetryOnDatabaseFailover;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;
import ch.admin.bit.jeap.context.domain.port.StoredChunk;
import ch.admin.bit.jeap.context.domain.port.StoredFile;
import ch.admin.bit.jeap.context.domain.port.StoredFileContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * The index in PostgreSQL: the lease on a repository, the revisions and their files and chunks, with plain JDBC.
 */
public class JdbcIndexRepository implements IndexRepository {

    private static final Logger log = LoggerFactory.getLogger(JdbcIndexRepository.class);

    public static final String STATE_INDEXING = "INDEXING";
    public static final String STATE_ACTIVE = "ACTIVE";
    public static final String STATE_FAILED = "FAILED";

    private static final int MAX_ERROR_LENGTH = 2000;
    /** Rows deleted per statement when a repository is removed. */
    static final int REMOVAL_BATCH = 5000;

    /** Terms in fewer chunks than this are not stored by {@link #refreshTermFrequencies()}. */
    static final int MIN_STORED_TERM_CHUNKS = 5;
    private static final String ACTIVE_CHUNKS =
            "FROM chunk c JOIN repository_state s ON s.active_revision_id = c.revision_id";

    /**
     * The file name of a chunk, lower case with its extension ({@code application.yml}), from its path. Computed when a
     * chunk is written rather than as a generated column: adding a generated column rewrites the whole table and
     * rebuilds its vector index, which a large index cannot do within the socket timeout of a startup migration.
     * {@code IdentifierTerms.fileStem} computes the stem the same way in Java.
     */
    static String fileNameOf(String path) {
        return "lower(regexp_replace(" + path + ", '^.*/', ''))";
    }

    /** The stem in canonical form: without directory and last extension, lower case, without the separators _ - . */
    static String fileStemOf(String path) {
        return "regexp_replace(lower(regexp_replace(regexp_replace(" + path + ", '^.*/', ''), '\\.[^.]*$', '')),"
                + " '[._-]', '', 'g')";
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Duration leaseTimeout;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    public JdbcIndexRepository(JdbcTemplate jdbc, TransactionTemplate transaction, Duration leaseTimeout) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.leaseTimeout = leaseTimeout;
    }

    /**
     * Takes the lease on a repository for an indexing run. Fails if another run holds it, unless that run started
     * longer than the lease timeout ago - then it is taken to be dead.
     */
    @Override
    public boolean tryAcquire(String repositoryId, String owner, Duration leaseTimeout) {
        jdbc.update("INSERT INTO repository_state (repository_id) VALUES (?) ON CONFLICT DO NOTHING", repositoryId);
        return jdbc.update("""
                UPDATE repository_state SET run_state = 'RUNNING', run_owner = ?, run_started_at = now()
                WHERE repository_id = ?
                  AND (run_state <> 'RUNNING' OR
                       run_started_at <= now() - (? * interval '1 millisecond'))
                """, owner, repositoryId, leaseTimeout.toMillis()) == 1;
    }

    @Override
    public void whileOwned(String repositoryId, String owner, Runnable action) {
        transaction.executeWithoutResult(tx -> {
            var rows = jdbc.queryForList("SELECT repository_id FROM repository_state "
                    + "WHERE repository_id = ? AND run_owner = ? FOR UPDATE", String.class, repositoryId, owner);
            if (rows.isEmpty()) {
                throw new IllegalStateException("Lost indexing lease for " + repositoryId);
            }
            action.run();
            // Heartbeats skip this locked row. Renew at the end of the action, just before releasing the lock.
            jdbc.update("UPDATE repository_state SET run_started_at = clock_timestamp() "
                    + "WHERE repository_id = ? AND run_owner = ?", repositoryId, owner);
        });
    }

    @Override
    public void release(String repositoryId, String owner) {
        jdbc.update("UPDATE repository_state SET run_state = 'IDLE', run_owner = NULL "
                + "WHERE repository_id = ? AND run_owner = ?", repositoryId, owner);
    }

    @Override
    public int abandonRuns(String ownerPrefix, String error) {
        return jdbc.update("""
                UPDATE repository_state
                SET run_state = 'IDLE', run_owner = NULL, last_run_outcome = 'FAILED', last_run_at = now(),
                    last_error = ?
                WHERE run_state = 'RUNNING' AND starts_with(run_owner, ?)
                """, truncate(error), ownerPrefix);
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public boolean isRunning(String repositoryId, Duration leaseTimeout) {
        return Boolean.TRUE.equals(jdbc.query("SELECT " + activeRun("") + """
                FROM repository_state WHERE repository_id = ?
                """, rs -> rs.next() && rs.getBoolean(1), leaseTimeout.toMillis(), repositoryId));
    }

    @Override
    public void recordRun(String repositoryId, String outcome, String error) {
        jdbc.update("UPDATE repository_state SET last_run_outcome = ?, last_run_at = now(), last_error = ? "
                + "WHERE repository_id = ?", outcome, truncate(error), repositoryId);
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Optional<String> activeCommitSha(String repositoryId) {
        return jdbc.query("""
                SELECT r.commit_sha FROM repository_state s JOIN index_revision r ON r.id = s.active_revision_id
                WHERE s.repository_id = ?
                """, (rs, row) -> rs.getString(1), repositoryId).stream().findFirst();
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Optional<ActiveRevision> activeRevision(String repositoryId) {
        return jdbc.query("""
                SELECT r.commit_sha, r.selection, r.term_version
                FROM repository_state s JOIN index_revision r ON r.id = s.active_revision_id
                WHERE s.repository_id = ?
                """, (rs, row) -> new ActiveRevision(rs.getString(1), rs.getString(2), rs.getInt(3)), repositoryId)
                .stream().findFirst();
    }

    @Override
    public UUID createRevision(String repositoryId, String branch, String commitSha, String chunking, String selection,
                               int termVersion) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO index_revision (id, repository_id, branch, commit_sha, state, started_at, chunking,
                                            selection, term_version)
                VALUES (?, ?, ?, ?, ?, now(), ?, ?, ?)
                """, id, repositoryId, branch, commitSha, STATE_INDEXING, chunking, selection, termVersion);
        return id;
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Map<String, String> activeBlobs(String repositoryId, String chunking) {
        Map<String, String> blobs = new HashMap<>();
        jdbc.query("""
                SELECT f.path, f.blob_id
                FROM repository_state s
                  JOIN index_revision r ON r.id = s.active_revision_id
                  JOIN indexed_file f ON f.revision_id = r.id
                WHERE s.repository_id = ? AND r.chunking = ?
                """, rs -> {
            blobs.put(rs.getString(1), rs.getString(2));
        }, repositoryId, chunking);
        return blobs;
    }

    /**
     * Copies in SQL, from table to table: nothing of a file passes through the service. The content kind of a file and
     * its chunks is taken from the given paths ({@code unnest} of two parallel arrays, joined by path), not from the
     * rows copied - so a change of the classification costs no more than the copy itself. Definitions and references
     * are copied for the paths in {@code withSymbols} only.
     */
    @Override
    public int copyFromActive(String repositoryId, UUID revisionId, Map<String, String> contentKinds,
                              Collection<String> withSymbols) {
        Object pathArray = contentKinds.keySet().toArray(String[]::new);
        Object kindArray = contentKinds.values().toArray(String[]::new);
        Object symbolPathArray = withSymbols.toArray(String[]::new);
        return transaction.execute(status -> {
            jdbc.update("""
                    INSERT INTO indexed_file (revision_id, path, blob_id, language, file_type, content_kind, size_bytes,
                                              line_count, content, parser_strategy, parser_fallback)
                    SELECT ?, f.path, f.blob_id, f.language, f.file_type, k.content_kind, f.size_bytes, f.line_count,
                           f.content, f.parser_strategy, f.parser_fallback
                    FROM repository_state s
                      JOIN indexed_file f ON f.revision_id = s.active_revision_id
                      JOIN unnest(?::text[], ?::text[]) AS k(path, content_kind) ON k.path = f.path
                    WHERE s.repository_id = ?
                    """, revisionId, pathArray, kindArray, repositoryId);
            jdbc.update("""
                    INSERT INTO symbol (revision_id, repository_id, path, name, qualified_name, kind, container,
                                        start_line, start_column, end_line, name_line, name_column, signature,
                                        doc_comment, visibility)
                    SELECT ?, y.repository_id, y.path, y.name, y.qualified_name, y.kind, y.container, y.start_line,
                           y.start_column, y.end_line, y.name_line, y.name_column, y.signature, y.doc_comment,
                           y.visibility
                    FROM repository_state s JOIN symbol y ON y.revision_id = s.active_revision_id
                    WHERE s.repository_id = ? AND y.path = ANY (?)
                    """, revisionId, repositoryId, symbolPathArray);
            jdbc.update("""
                    INSERT INTO symbol_reference (revision_id, repository_id, path, name, kind, line, start_column,
                                                  end_column, enclosing)
                    SELECT ?, r.repository_id, r.path, r.name, r.kind, r.line, r.start_column, r.end_column,
                           r.enclosing
                    FROM repository_state s JOIN symbol_reference r ON r.revision_id = s.active_revision_id
                    WHERE s.repository_id = ? AND r.path = ANY (?)
                    """, revisionId, repositoryId, symbolPathArray);
            return jdbc.update("""
                    INSERT INTO chunk (id, revision_id, repository_id, path, chunk_index, start_line, end_line, language,
                                       file_type, content_kind, parser_strategy, content, content_hash,
                                       identifier_terms, embedding, heading_path, symbol_name, symbol_kind,
                                       file_name, file_stem)
                    SELECT gen_random_uuid(), ?, c.repository_id, c.path, c.chunk_index, c.start_line, c.end_line,
                           c.language, c.file_type, k.content_kind, c.parser_strategy, c.content, c.content_hash,
                           c.identifier_terms, c.embedding, c.heading_path, c.symbol_name, c.symbol_kind,
                           %s, %s
                    FROM repository_state s
                      JOIN chunk c ON c.revision_id = s.active_revision_id
                      JOIN unnest(?::text[], ?::text[]) AS k(path, content_kind) ON k.path = c.path
                    WHERE s.repository_id = ?
                    """.formatted(fileNameOf("c.path"), fileStemOf("c.path")), revisionId, pathArray, kindArray,
                    repositoryId);
        });
    }

    @Override
    public int recomputeIdentifierTerms(UUID revisionId, Collection<String> paths,
                                        UnaryOperator<String> termsOfContent) {
        return transaction.execute(status -> {
            List<Object[]> updates = new ArrayList<>();
            jdbc.query("SELECT id, content FROM chunk WHERE revision_id = ? AND path = ANY (?)", rs -> {
                updates.add(new Object[]{termsOfContent.apply(rs.getString(2)), rs.getObject(1, UUID.class)});
            }, revisionId, paths.toArray(String[]::new));
            // the search vector is generated from the terms, so it follows them
            jdbc.batchUpdate("UPDATE chunk SET identifier_terms = ? WHERE id = ?", updates);
            return updates.size();
        });
    }

    @Override
    public void insertFile(UUID revisionId, StoredFile file) {
        jdbc.update("""
                INSERT INTO indexed_file (revision_id, path, blob_id, language, file_type, content_kind,
                                          size_bytes, line_count, content, parser_strategy, parser_fallback)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, revisionId, file.path(), file.blobId(), file.language(), file.fileType(), file.contentKind(),
                file.sizeBytes(), file.lineCount(), file.content(), file.parserStrategy(), file.parserFallback());
    }

    @Override
    public void insertChunks(UUID revisionId, String repositoryId, List<StoredChunk> chunks) {
        jdbc.batchUpdate("""
                INSERT INTO chunk (id, revision_id, repository_id, path, chunk_index, start_line, end_line, language,
                                   file_type, content_kind, parser_strategy, content, content_hash, identifier_terms,
                                   embedding, heading_path, symbol_name, symbol_kind, file_name, file_stem)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::vector, ?, ?, ?, %s, %s)
                """.formatted(fileNameOf("?"), fileStemOf("?")), chunks, chunks.size(), (ps, chunk) -> {
            ps.setObject(1, chunk.id());
            ps.setObject(2, revisionId);
            ps.setString(3, repositoryId);
            ps.setString(4, chunk.path());
            ps.setInt(5, chunk.chunkIndex());
            ps.setInt(6, chunk.startLine());
            ps.setInt(7, chunk.endLine());
            ps.setString(8, chunk.language());
            ps.setString(9, chunk.fileType());
            ps.setString(10, chunk.contentKind());
            ps.setString(11, chunk.parserStrategy());
            ps.setString(12, chunk.content());
            ps.setString(13, chunk.contentHash());
            ps.setString(14, chunk.identifierTerms());
            ps.setString(15, Vectors.toLiteral(chunk.embedding()));
            ps.setString(16, chunk.headingPath());
            ps.setString(17, chunk.symbolName());
            ps.setString(18, chunk.symbolKind());
            ps.setString(19, chunk.path());
            ps.setString(20, chunk.path());
        });
    }

    /**
     * Makes a completely written revision the one queries see, and removes every other revision of the repository
     * with its files and chunks. One transaction: a query sees either the old or the new revision, never a mix.
     */
    @Override
    public void publish(String repositoryId, UUID revisionId, int fileCount, int chunkCount, int reusedFiles,
                        Map<String, Integer> skipped) {
        transaction.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE indexing_batch b SET published = true FROM repository_state s
                    WHERE s.repository_id = ? AND s.batch_id = b.id AND NOT b.published
                    """, repositoryId);
            jdbc.update("""
                    UPDATE index_revision SET state = ?, finished_at = now(), file_count = ?, chunk_count = ?,
                                              skipped = ?::jsonb, reused_files = ?,
                                              strategies = (SELECT coalesce(jsonb_object_agg(parser_strategy, files), '{}')
                                                            FROM (SELECT parser_strategy, count(*) AS files
                                                                  FROM indexed_file WHERE revision_id = ?
                                                                  GROUP BY parser_strategy) s),
                                              parser_fallbacks = (SELECT count(*) FROM indexed_file
                                                                  WHERE revision_id = ? AND parser_fallback),
                                              symbol_count = (SELECT count(*) FROM symbol WHERE revision_id = ?),
                                              reference_count = (SELECT count(*) FROM symbol_reference
                                                                 WHERE revision_id = ?)
                    WHERE id = ?
                    """, STATE_ACTIVE, fileCount, chunkCount, json(skipped), reusedFiles, revisionId, revisionId,
                    revisionId, revisionId, revisionId);
            jdbc.update("UPDATE repository_state SET active_revision_id = ? WHERE repository_id = ?",
                    revisionId, repositoryId);
            jdbc.update("DELETE FROM index_revision WHERE repository_id = ? AND id <> ?", repositoryId, revisionId);
        });
    }

    /**
     * Counts the documents of every term over the chunks of the active revisions with {@code ts_stat}, which walks
     * their search vectors once, and then brings the stored counts up to date in the same transaction: a search sees
     * either the old or the new counts, never none or a part of them - the stored terms are also the vocabulary of
     * typo tolerance. Terms in fewer than {@value #MIN_STORED_TERM_CHUNKS} chunks are not stored - they are rare by
     * any measure, and most of the vocabulary.
     * <p>
     * The lock it takes is one searches do not wait for ({@code SHARE ROW EXCLUSIVE}; readers take
     * {@code ACCESS SHARE}), but concurrent refreshes from several instances do. It changes only the rows whose count
     * changed, adds the new terms and deletes the vanished ones, in one statement, instead of rewriting every row: the
     * table and its trigram index do not grow by a full copy with every count, which would slow down the lookups of
     * typo tolerance until the next vacuum. The trigram index itself is never dropped or rebuilt here.
     */
    @Override
    public void refreshTermFrequencies() {
        transaction.executeWithoutResult(status -> {
            jdbc.execute("LOCK TABLE term_frequency IN SHARE ROW EXCLUSIVE MODE");
            Integer chunks = jdbc.queryForObject("SELECT count(*) " + ACTIVE_CHUNKS, Integer.class);
            // the DELETE and the INSERT touch disjoint terms; both see the same snapshot of the stored counts
            jdbc.update("""
                    WITH counted AS MATERIALIZED (SELECT word AS term, ndoc AS chunks FROM ts_stat(?) WHERE ndoc >= ?),
                         vanished AS (DELETE FROM term_frequency f
                                      WHERE NOT EXISTS (SELECT 1 FROM counted n WHERE n.term = f.term))
                    INSERT INTO term_frequency (term, chunks) SELECT term, chunks FROM counted
                    ON CONFLICT (term) DO UPDATE SET chunks = excluded.chunks
                    WHERE term_frequency.chunks <> excluded.chunks
                    """, "SELECT c.search_vector " + ACTIVE_CHUNKS, MIN_STORED_TERM_CHUNKS);
            jdbc.update("""
                    INSERT INTO term_frequency_basis (id, chunks, refreshed_at) VALUES (true, ?, now())
                    ON CONFLICT (id) DO UPDATE SET chunks = excluded.chunks, refreshed_at = excluded.refreshed_at
                    """, chunks);
        });
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public boolean hasTermFrequencies() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM term_frequency_basis)",
                Boolean.class));
    }

    /** The type modifier of {@code chunk.embedding}: for pgvector's {@code vector(n)} its dimensions, else -1. */
    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public OptionalInt embeddingDimensions() {
        Integer modifier = jdbc.queryForObject("""
                SELECT atttypmod FROM pg_attribute
                WHERE attrelid = 'chunk'::regclass AND attname = 'embedding' AND NOT attisdropped
                """, Integer.class);
        return modifier == null || modifier < 1 ? OptionalInt.empty() : OptionalInt.of(modifier);
    }

    /**
     * Creates the trigram index of the stored terms if {@code pg_trgm} is there and the index is not. Holds the same
     * lock as {@link #refreshTermFrequencies()}, so that several instances do not create it at the same time; searches
     * keep reading the terms meanwhile. The terms are a few hundred thousand short words at most: built in about a
     * second. An error - such as a missing privilege - is logged, not thrown: search then runs without typo tolerance.
     */
    @Override
    public boolean indexTermsForSimilarity() {
        try {
            return Boolean.TRUE.equals(transaction.execute(status -> {
                if (!TrigramSimilarity.offered(jdbc)) {
                    return false;
                }
                if (!TrigramSimilarity.usable(jdbc)) {
                    jdbc.execute("LOCK TABLE term_frequency IN SHARE ROW EXCLUSIVE MODE");
                    jdbc.execute(TrigramSimilarity.CREATE_INDEX);
                    log.info("Created the trigram index of the stored terms for typo tolerance");
                }
                return true;
            }));
        } catch (DataAccessException e) {
            log.warn("The trigram index of the stored terms could not be created: search runs without typo tolerance",
                    e);
            return false;
        }
    }

    /**
     * Records a failed run and removes what it wrote. The previously active revision stays as it is; earlier failed
     * revisions are removed, so that only the latest failure is reported.
     */
    @Override
    public void fail(String repositoryId, UUID revisionId, String error, int fileCount, int chunkCount,
                     Map<String, Integer> skipped) {
        transaction.executeWithoutResult(status -> {
            jdbc.update("DELETE FROM chunk WHERE revision_id = ?", revisionId);
            jdbc.update("DELETE FROM symbol WHERE revision_id = ?", revisionId);
            jdbc.update("DELETE FROM symbol_reference WHERE revision_id = ?", revisionId);
            jdbc.update("DELETE FROM indexed_file WHERE revision_id = ?", revisionId);
            jdbc.update("""
                    UPDATE index_revision SET state = ?, finished_at = now(), file_count = ?, chunk_count = ?,
                                              skipped = ?::jsonb, error = ?
                    WHERE id = ?
                    """, STATE_FAILED, fileCount, chunkCount, json(skipped), truncate(error), revisionId);
            jdbc.update("""
                    DELETE FROM index_revision
                    WHERE repository_id = ? AND id <> ?
                      AND id IS DISTINCT FROM (SELECT active_revision_id FROM repository_state WHERE repository_id = ?)
                    """, repositoryId, revisionId, repositoryId);
        });
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Set<String> indexedRepositoryIds() {
        return new TreeSet<>(jdbc.queryForList("""
                SELECT repository_id FROM repository_state
                UNION
                SELECT DISTINCT repository_id FROM index_revision
                """, String.class));
    }

    /**
     * Removes a repository under its lease: first unpublishes it in one statement - queries join the active revision,
     * so they no longer see it -, then deletes the rows of each of its revisions table by table, at most
     * {@value #REMOVAL_BATCH} at a time, each batch in a transaction of its own (auto-commit), and the revisions and
     * the status last. The batches use the indexes on {@code revision_id}; nothing scans a whole table. A removal
     * that stops halfway leaves the repository unpublished with part of its rows, and the next removal - the
     * repository is still unknown - deletes the rest. Deleting the status ends the batch whose last open request it
     * was - a request deferred because no replica knows the repository -; the batches without requests go with it.
     */
    @Override
    public Removal remove(String repositoryId, Instant missingSince, Duration leaseTimeout) {
        String owner = "removal/" + UUID.randomUUID();
        List<UUID> revisions = transaction.execute(status -> {
            var mark = jdbc.queryForList("""
                    SELECT repository_id FROM missing_repository
                    WHERE repository_id = ? AND missing_since = ? FOR UPDATE
                    """, String.class, repositoryId, Timestamp.from(missingSince));
            if (mark.isEmpty() || !tryAcquire(repositoryId, owner, leaseTimeout)) {
                return null;
            }
            jdbc.update("UPDATE repository_state SET active_revision_id = NULL WHERE repository_id = ?", repositoryId);
            return jdbc.queryForList("SELECT id FROM index_revision WHERE repository_id = ?", UUID.class, repositoryId);
        });
        if (revisions == null) {
            return Removal.NOT_REMOVED;
        }
        long rows = 0;
        for (UUID revision : revisions) {
            rows += deleteInBatches(
                    "DELETE FROM chunk WHERE id IN (SELECT id FROM chunk WHERE revision_id = ? LIMIT ?)", revision);
            // the tables without a key of their own, by the physical row id
            for (String table : List.of("symbol_reference", "symbol", "indexed_file")) {
                rows += deleteInBatches(("DELETE FROM %1$s WHERE ctid = ANY "
                        + "(ARRAY(SELECT ctid FROM %1$s WHERE revision_id = ? LIMIT ?))").formatted(table), revision);
            }
            jdbc.update("DELETE FROM index_revision WHERE id = ?", revision);
        }
        List<IndexingQueue.CompletedBatch> ended = transaction.execute(status -> {
            jdbc.update("DELETE FROM missing_repository WHERE repository_id = ? AND missing_since = ?",
                    repositoryId, Timestamp.from(missingSince));
            List<UUID> batch = jdbc.queryForList("""
                    SELECT batch_id FROM repository_state WHERE repository_id = ? AND run_owner = ? AND batch_id IS NOT NULL
                    """, UUID.class, repositoryId, owner);
            jdbc.update("DELETE FROM repository_state WHERE repository_id = ? AND run_owner = ?", repositoryId, owner);

            // the lock the last acknowledgement in IndexingQueue.finish takes too: exactly one sees the batch end
            batch.forEach(id -> jdbc.queryForList("SELECT id FROM indexing_batch WHERE id = ? FOR UPDATE", UUID.class, id));
            return jdbc.query("""
                    DELETE FROM indexing_batch b WHERE NOT EXISTS (SELECT 1 FROM repository_state s WHERE s.batch_id = b.id)
                    RETURNING trigger_name,
                        coalesce((extract(epoch FROM (clock_timestamp() - started_at)) * 1000)::bigint, 0), published
                    """, (rs, i) -> new IndexingQueue.CompletedBatch(rs.getString(1), Duration.ofMillis(rs.getLong(2)),
                    rs.getBoolean(3)));
        });
        log.info("Removed the index of repository {}: {} revisions, {} rows", repositoryId, revisions.size(), rows);
        return new Removal(true, ended);
    }

    private long deleteInBatches(String delete, UUID revision) {
        long deleted = 0;
        int batch;
        do {
            batch = jdbc.update(delete, revision, REMOVAL_BATCH);
            deleted += batch;
        } while (batch > 0);
        return deleted;
    }

    /** The indexing status of the given repositories, keyed by repository id; repositories never indexed are absent. */
    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Map<String, RepositoryStatus> status(Collection<String> repositoryIds) {
        Map<String, RepositoryStatus> result = new LinkedHashMap<>();
        if (repositoryIds.isEmpty()) {
            return result;
        }
        jdbc.query("""
                SELECT s.repository_id,
                       CASE WHEN %s THEN 'RUNNING' ELSE 'IDLE' END,
                       s.run_started_at, s.last_run_outcome, s.last_run_at, s.last_error,
                       r.id, r.branch, r.commit_sha, r.finished_at, r.file_count, r.chunk_count, r.skipped,
                       r.reused_files, r.strategies, r.parser_fallbacks, r.symbol_count, r.reference_count
                FROM repository_state s LEFT JOIN index_revision r ON r.id = s.active_revision_id
                WHERE s.repository_id = ANY (?)
                """.formatted(activeRun("s.")), rs -> {
            UUID revision = rs.getObject(7, UUID.class);
            RepositoryStatus.ActiveRevision active = revision == null ? null : new RepositoryStatus.ActiveRevision(
                    revision, rs.getString(8), rs.getString(9), instant(rs.getTimestamp(10)), rs.getInt(11),
                    rs.getInt(12), counts(rs.getString(13)), rs.getInt(14), counts(rs.getString(15)), rs.getInt(16), rs.getInt(17), rs.getInt(18));
            result.put(rs.getString(1), new RepositoryStatus(rs.getString(1), rs.getString(2),
                    instant(rs.getTimestamp(3)), rs.getString(4), instant(rs.getTimestamp(5)), rs.getString(6), active));
        }, leaseTimeout.toMillis(), repositoryIds.toArray(String[]::new));
        return result;
    }

    private static String activeRun(String qualifier) {
        return qualifier + "run_state = 'RUNNING' AND " + qualifier
                + "run_started_at > now() - (? * interval '1 millisecond')\n";
    }

    /** Files per language in a revision. */
    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Map<String, Integer> languages(UUID revisionId) {
        Map<String, Integer> languages = new LinkedHashMap<>();
        jdbc.query("SELECT language, count(*) FROM indexed_file WHERE revision_id = ? GROUP BY language "
                        + "ORDER BY count(*) DESC, language",
                rs -> {
                    languages.put(rs.getString(1), rs.getInt(2));
                }, revisionId);
        return languages;
    }

    /** A file of the active revision of a repository. */
    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Optional<StoredFileContent> activeFile(String repositoryId, String path) {
        RowMapper<StoredFileContent> mapper = (rs, row) -> new StoredFileContent(repositoryId,
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getInt(6), rs.getString(7));
        return jdbc.query("""
                SELECT r.commit_sha, f.path, f.language, f.file_type, f.content_kind, f.line_count, f.content
                FROM repository_state s
                  JOIN index_revision r ON r.id = s.active_revision_id
                  JOIN indexed_file f ON f.revision_id = s.active_revision_id
                WHERE s.repository_id = ? AND f.path = ?
                """, mapper, repositoryId, path).stream().findFirst();
    }

    private String json(Map<String, Integer> skipped) {
        return jsonMapper.writeValueAsString(skipped);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Integer> counts(String json) {
        return json == null ? Map.of() : jsonMapper.readValue(json, LinkedHashMap.class);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String truncate(String error) {
        return error == null || error.length() <= MAX_ERROR_LENGTH ? error : error.substring(0, MAX_ERROR_LENGTH);
    }
}
