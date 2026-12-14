package ch.admin.bit.jeap.context.persistence;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Trigram similarity of the stored terms ({@code term_frequency}), for typo tolerance: the extension {@code pg_trgm}
 * and a GIN index over the terms. Both are optional - the schema migration only tries to create the extension, and the
 * index is created at runtime once the extension is there ({@link JdbcIndexRepository#indexTermsForSimilarity()}).
 * Whether they can be used is asked by name through the search path, so an extension installed in a schema the
 * service does not see counts as missing.
 */
final class TrigramSimilarity {

    static final String INDEX = "term_frequency_trigram_idx";

    static final String CREATE_INDEX = "CREATE INDEX IF NOT EXISTS " + INDEX
            + " ON term_frequency USING gin (term gin_trgm_ops)";

    private static final String OFFERED = "to_regprocedure('similarity(text,text)') IS NOT NULL";
    private static final String INDEXED = "to_regclass('" + INDEX + "') IS NOT NULL";

    private TrigramSimilarity() {
    }

    /** Whether {@code pg_trgm} is installed where the service sees it. */
    static boolean offered(JdbcTemplate jdbc) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT " + OFFERED, Boolean.class));
    }

    /** Whether {@code pg_trgm} is installed and the terms are indexed by trigrams. */
    static boolean usable(JdbcTemplate jdbc) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT " + OFFERED + " AND " + INDEXED, Boolean.class));
    }
}
