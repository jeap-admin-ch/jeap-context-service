package ch.admin.bit.jeap.context.persistence;

import ch.admin.bit.jeap.db.tx.RetryOnDatabaseFailover;
import ch.admin.bit.jeap.context.domain.ingest.ContentKind;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.NamedFiles;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.SimilarTerm;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.SimilarTerms;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The retrieval paths over the chunks of the active revisions: semantic (pgvector, cosine distance on the HNSW
 * index), lexical (PostgreSQL full-text search over content, path and identifier terms) and the files a query names
 * (by file name, the canonical form of the name, and path) followed by the chunks mentioning its identifiers.
 * <p>
 * All paths build their restrictions with the same method, so a filter can never apply to one path and not another,
 * and all read only the active revision of each repository. Leaving out test code is one of these restrictions: a
 * search that leaves it out gets no test chunk from any path.
 * <p>
 * Every read runs in a transaction of its own and is repeated once when the database connection was replaced under
 * it ({@link RetryOnDatabaseFailover}): on Aurora the first query on a connection that went stale fails that way, and a
 * read is always safe to repeat.
 */
public class PgvectorChunkRetrieval implements ChunkRetrieval {

    private static final String COLUMNS = """
            c.id, c.repository_id, r.commit_sha, c.path, c.start_line, c.end_line, c.language, c.file_type,
            c.content_kind, c.parser_strategy, c.heading_path, c.symbol_name, c.content""";

    /** The tiers of the exact list, in their order: the files named by path, by name, by the start of their name. */
    private static final int TIER_PATH = 0;
    private static final int TIER_NAME = 1;
    private static final int TIER_PREFIX = 2;
    /** Chunks of any file that mention an identifier of the query. */
    private static final int TIER_MENTION = 3;

    /** The trigram similarity from which the database proposes a term as a candidate for an unknown word. */
    static final double CANDIDATE_SIMILARITY = 0.3;
    /** How long that trigram similarity is usable is taken as known. */
    static final Duration TRIGRAM_RECHECK = Duration.ofMinutes(1);
    /** How long that trigram similarity is not usable is taken as known. */
    static final Duration TRIGRAM_RECHECK_UNAVAILABLE = Duration.ofSeconds(10);

    private final JdbcTemplate jdbc;
    private volatile TrigramCheck trigramCheck;

    public PgvectorChunkRetrieval(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public List<SearchHit> semantic(float[] queryVector, SearchFilters filters, int limit) {
        Restriction restriction = restriction(filters);
        List<Object> args = new ArrayList<>();
        args.add(Vectors.toLiteral(queryVector));
        args.addAll(restriction.args());
        args.add(Vectors.toLiteral(queryVector));
        args.add(limit);
        String sql = "SELECT " + COLUMNS + ", 1 - (c.embedding <=> ?::vector) AS score " + restriction.from()
                + " ORDER BY c.embedding <=> ?::vector LIMIT ?";
        // With filters, a plain HNSW scan stops after ef_search candidates and may return fewer rows than asked
        // for. The iterative scan (pgvector 0.8) continues until the limit is reached; relaxed order is re-sorted
        // by the fusion anyway.
        // SET LOCAL applies to the transaction of this method only.
        jdbc.execute("SET LOCAL hnsw.ef_search = 100");
        jdbc.execute("SET LOCAL hnsw.iterative_scan = relaxed_order");
        return jdbc.query(sql, HIT, args.toArray());
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public List<SearchHit> lexical(Set<String> terms, SearchFilters filters, int limit) {
        if (terms.isEmpty()) {
            return List.of();
        }
        terms.forEach(PgvectorChunkRetrieval::requireTerm);
        // any term may match
        String tsQuery = String.join(" | ", terms);
        Restriction restriction = restriction(filters);
        List<Object> args = new ArrayList<>();
        args.add(tsQuery);
        args.addAll(restriction.args());
        args.add(limit);
        String sql = "SELECT " + COLUMNS + ", ts_rank_cd(c.search_vector, q) AS score "
                + restriction.from().replace("FROM chunk c", "FROM to_tsquery('simple', ?) q, chunk c")
                + " AND c.search_vector @@ q ORDER BY score DESC, c.id LIMIT ?";
        return jdbc.query(sql, HIT, args.toArray());
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public ExactMatches exactIdentifiers(NamedFiles named, SearchFilters filters, int limit) {
        if (named.isEmpty()) {
            return ExactMatches.NONE;
        }
        List<String> identifiers = named.identifiers().stream().sorted().toList();
        List<String> stems = Stream.of(named.identifiers(), named.segments(), named.fileStemWords())
                .flatMap(Set::stream).distinct().sorted().toList();
        List<String> fileNames = named.fileNames().stream().sorted().toList();
        List<String> pathSuffixes = named.pathSuffixes().stream().sorted().toList();
        stems.forEach(PgvectorChunkRetrieval::requireTerm);
        fileNames.forEach(PgvectorChunkRetrieval::requireFileName);
        pathSuffixes.forEach(PgvectorChunkRetrieval::requirePath);
        Restriction restriction = restriction(filters);
        // Every condition is on an indexed column (file_name, file_stem, search_vector): only the files named and the
        // chunks containing an identifier are read, never a substring of every path. What the query names is bound
        // as a parameter, and LIKE patterns are escaped.
        List<Condition> paths = new ArrayList<>();
        for (String suffix : pathSuffixes) {
            paths.add(new Condition("(c.file_name = ? AND (lower(c.path) = ? OR lower(c.path) LIKE ? ESCAPE '\\'))",
                    suffix.substring(suffix.lastIndexOf('/') + 1), suffix, "%/" + escapeLike(suffix)));
        }
        // a file named after an identifier, a segment or a file-stem word: its chunks that contain it, and its first
        List<Condition> names = new ArrayList<>();
        if (!stems.isEmpty()) {
            names.add(new Condition("(c.file_stem = ANY (?) AND (c.chunk_index = 0 OR c.search_vector @@ q))",
                    (Object) stems.toArray(String[]::new)));
        }
        if (!fileNames.isEmpty()) {
            names.add(new Condition("c.file_name = ANY (?)", (Object) fileNames.toArray(String[]::new)));
        }
        // ...Test, ...IT, ...Config: their chunks that contain the identifier itself. Only for whole identifiers: a
        // segment of a dotted key (sequentialinbox) starts the name of every class of its library
        List<Condition> prefixes = new ArrayList<>();
        for (String identifier : identifiers) {
            prefixes.add(new Condition(
                    "(c.file_stem LIKE ? ESCAPE '\\' AND c.search_vector @@ to_tsquery('simple', ?))",
                    escapeLike(identifier) + "%", identifier));
        }
        // any chunk containing an identifier as a whole: its canonical form is a term of the chunk (GIN index) - unless
        // so many chunks contain it that it says nothing (IllegalStateException)
        List<String> mentionable = mentionable(identifiers, restriction);
        Condition mention = mentionable.isEmpty() ? new Condition("false")
                : new Condition("c.search_vector @@ to_tsquery('simple', ?)", String.join(" | ", mentionable));
        Condition pathMatch = Condition.anyOf(paths);
        Condition nameMatch = Condition.anyOf(names);
        Condition prefixMatch = Condition.anyOf(prefixes);

        List<Object> args = new ArrayList<>();
        String from = restriction.from();
        String score = "0";
        args.addAll(pathMatch.args());
        args.addAll(nameMatch.args());
        args.addAll(prefixMatch.args());
        if (!stems.isEmpty()) {
            args.add(String.join(" | ", stems));
            from = from.replace("FROM chunk c", "FROM to_tsquery('simple', ?) q, chunk c");
            score = "ts_rank_cd(c.search_vector, q)";
        }
        args.addAll(restriction.args());
        args.addAll(pathMatch.args());
        args.addAll(nameMatch.args());
        args.addAll(prefixMatch.args());
        args.addAll(mention.args());
        args.add(limit);
        String sql = "SELECT " + COLUMNS + ", " + score + " AS score, CASE WHEN " + pathMatch.sql() + " THEN "
                + TIER_PATH + " WHEN " + nameMatch.sql() + " THEN " + TIER_NAME + " WHEN " + prefixMatch.sql()
                + " THEN " + TIER_PREFIX + " ELSE " + TIER_MENTION + " END AS tier " + from
                + " AND (" + pathMatch.sql() + " OR " + nameMatch.sql() + " OR " + prefixMatch.sql() + " OR "
                + mention.sql() + ")"
                + " ORDER BY tier, score DESC, c.chunk_index, c.path, c.id LIMIT ?";
        List<SearchHit> namedFiles = new ArrayList<>();
        List<SearchHit> mentioning = new ArrayList<>();
        jdbc.query(sql, rs -> {
            SearchHit hit = HIT.mapRow(rs, rs.getRow());
            (rs.getInt("tier") == TIER_MENTION ? mentioning : namedFiles).add(hit);
        }, args.toArray());
        return new ExactMatches(namedFiles, mentioning);
    }

    /**
     * The identifiers that at most {@link #MAX_MENTION_CHUNKS} chunks within the restriction contain. Counted up to one
     * more than that, so a common identifier costs no more than a rare one.
     */
    private List<String> mentionable(List<String> identifiers, Restriction restriction) {
        if (identifiers.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>();
        args.add(identifiers.toArray(String[]::new));
        args.addAll(restriction.args());
        args.add(MAX_MENTION_CHUNKS + 1);
        args.add(MAX_MENTION_CHUNKS);
        return jdbc.queryForList("SELECT t.term FROM unnest(?::text[]) AS t(term)"
                + " WHERE (SELECT count(*) FROM (SELECT 1 " + restriction.from()
                + " AND c.search_vector @@ to_tsquery('simple', t.term) LIMIT ?) m) <= ? ORDER BY t.term",
                String.class, args.toArray());
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public TermFrequencies termFrequencies(Set<String> terms) {
        Map<String, Integer> frequencies = new HashMap<>();
        int[] chunks = {0};
        jdbc.query("""
                SELECT b.chunks AS total, f.term, f.chunks
                FROM term_frequency_basis b
                  LEFT JOIN term_frequency f ON f.term = ANY (?)
                """, rs -> {
            chunks[0] = rs.getInt(1);
            if (rs.getString(2) != null) {
                frequencies.put(rs.getString(2), rs.getInt(3));
            }
        }, (Object) terms.toArray(String[]::new));
        return chunks[0] == 0 ? TermFrequencies.UNKNOWN : new TermFrequencies(chunks[0], frequencies);
    }

    /**
     * Candidates by trigram similarity ({@code %} on the GIN index of the stored terms), for the words at most
     * {@code maxWordChunks} active chunks contain - counted on the chunks' full-text index, up to one more than that,
     * because the stored terms leave out the rare ones. Only terms of about the word's length are proposed: typo
     * tolerance accepts at most two edits.
     */
    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public SimilarTerms similarTerms(Set<String> words, int maxWordChunks, int perWord) {
        if (!trigramSimilarityUsable()) {
            return SimilarTerms.UNAVAILABLE;
        }
        if (words.isEmpty()) {
            return new SimilarTerms(true, Map.of());
        }
        words.forEach(PgvectorChunkRetrieval::requireWord);
        // SET LOCAL applies to the transaction of this method only
        jdbc.execute("SET LOCAL pg_trgm.similarity_threshold = " + CANDIDATE_SIMILARITY);
        Map<String, List<SimilarTerm>> candidates = new HashMap<>();
        Map<String, Integer> wordChunks = new HashMap<>();
        jdbc.query("""
                WITH word AS MATERIALIZED (
                    SELECT w.word,
                           (SELECT count(*)
                            FROM (SELECT 1 FROM chunk c JOIN repository_state s ON s.active_revision_id = c.revision_id
                                  WHERE c.search_vector @@ to_tsquery('simple', w.word)
                                  LIMIT ?) m) AS chunks
                    FROM unnest(?::text[]) AS w(word))
                SELECT w.word, w.chunks, t.term, t.chunks, t.sim
                FROM word w
                  CROSS JOIN LATERAL (
                    SELECT f.term, f.chunks, similarity(f.term, w.word) AS sim
                    FROM term_frequency f
                    WHERE f.term % w.word
                      AND length(f.term) BETWEEN length(w.word) - 2 AND length(w.word) + 2
                    ORDER BY sim DESC, f.chunks DESC, f.term
                    LIMIT ?) t
                WHERE w.chunks <= ?
                ORDER BY w.word, t.sim DESC, t.chunks DESC, t.term
                """, rs -> {
            wordChunks.put(rs.getString(1), rs.getInt(2));
            candidates.computeIfAbsent(rs.getString(1), word -> new ArrayList<>())
                    .add(new SimilarTerm(rs.getString(3), rs.getInt(4), rs.getDouble(5)));
        }, maxWordChunks + 1, words.toArray(String[]::new), perWord, maxWordChunks);
        return new SimilarTerms(true, candidates, wordChunks);
    }

    /**
     * Whether {@code pg_trgm} and the trigram index of the terms are there. A yes is taken as known for
     * {@link #TRIGRAM_RECHECK}, a no for {@link #TRIGRAM_RECHECK_UNAVAILABLE} only: the index appears after the first
     * count of the terms, or once the extension was installed, without a restart - and a search should not run
     * without typo tolerance for long after it did.
     */
    private boolean trigramSimilarityUsable() {
        TrigramCheck check = trigramCheck;
        long now = System.nanoTime();
        if (check == null || now - check.at() > (check.usable() ? TRIGRAM_RECHECK : TRIGRAM_RECHECK_UNAVAILABLE)
                .toNanos()) {
            check = new TrigramCheck(TrigramSimilarity.usable(jdbc), now);
            trigramCheck = check;
        }
        return check.usable();
    }

    private record TrigramCheck(boolean usable, long at) {
    }

    /** A part of a WHERE clause with its parameters. */
    private record Condition(String sql, List<Object> args) {

        private Condition(String sql, Object... args) {
            this(sql, List.of(args));
        }

        private static Condition anyOf(List<Condition> conditions) {
            if (conditions.isEmpty()) {
                return new Condition("false");
            }
            return new Condition("(" + String.join(" OR ", conditions.stream().map(Condition::sql).toList()) + ")",
                    conditions.stream().flatMap(condition -> condition.args().stream()).toList());
        }
    }

    private static void requireTerm(String term) {
        if (!term.matches("[\\p{L}\\p{N}]+")) {
            // a term is a tsquery operand: anything but letters and digits could change the query
            throw new IllegalArgumentException("Not a search term: " + term);
        }
    }

    private static void requireWord(String word) {
        if (!word.matches("\\p{L}+")) {
            throw new IllegalArgumentException("Not a word: " + word);
        }
    }

    private static void requireFileName(String name) {
        if (!name.matches("[\\p{L}\\p{N}._-]+")) {
            throw new IllegalArgumentException("Not a file name: " + name);
        }
    }

    private static void requirePath(String path) {
        if (!path.matches("[\\p{L}\\p{N}._-]+(/[\\p{L}\\p{N}._-]+)+")) {
            throw new IllegalArgumentException("Not a path: " + path);
        }
    }

    private record Restriction(String from, List<Object> args) {
    }

    private static Restriction restriction(SearchFilters filters) {
        StringBuilder from = new StringBuilder("""
                FROM chunk c
                  JOIN repository_state s ON s.active_revision_id = c.revision_id
                  JOIN index_revision r ON r.id = c.revision_id
                WHERE s.repository_id = ANY (?)""");
        List<Object> args = new ArrayList<>();
        args.add(filters.repositoryIds().toArray(String[]::new));
        if (filters.pathPrefix() != null && !filters.pathPrefix().isBlank()) {
            from.append(" AND c.path LIKE ? ESCAPE '\\'");
            args.add(escapeLike(filters.pathPrefix()) + "%");
        }
        if (filters.language() != null && !filters.language().isBlank()) {
            from.append(" AND c.language = ?");
            args.add(filters.language());
        }
        if (filters.fileType() != null && !filters.fileType().isBlank()) {
            from.append(" AND c.file_type = ?");
            args.add(filters.fileType());
        }
        if (filters.contentKind() != null && !filters.contentKind().isBlank()) {
            from.append(" AND c.content_kind = ?");
            args.add(filters.contentKind());
        }
        if (filters.excludeTests()) {
            from.append(" AND c.content_kind <> ?");
            args.add(ContentKind.TEST.id());
        }
        return new Restriction(from.toString(), args);
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }


    private static final RowMapper<SearchHit> HIT = (rs, row) -> new SearchHit(
            rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5),
            rs.getInt(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11),
            rs.getString(12), rs.getString(13), rs.getDouble(14), null, null);
}
