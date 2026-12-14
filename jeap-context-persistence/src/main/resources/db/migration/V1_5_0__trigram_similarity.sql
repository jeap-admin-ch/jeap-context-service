-- Typo tolerance in search: a query word that no chunk contains is compared with the stored terms (term_frequency)
-- by trigram similarity, which needs the extension pg_trgm. It is optional: without it the service runs, and search
-- runs without typo tolerance. So this migration only tries to create it - which works where the database user may
-- (a superuser, or a user with the CREATE privilege on the database: pg_trgm is a trusted extension) - and goes on
-- if it cannot. Where a platform creates the extensions, as for vector, it is already there and nothing happens.
-- The trigram index over the terms is created at runtime, not here, because the extension may be installed after
-- this migration ran (JdbcIndexRepository.indexTermsForSimilarity). It is on the small term table only; the chunk
-- table is not touched.
DO
$$
    BEGIN
        CREATE EXTENSION IF NOT EXISTS pg_trgm;
    EXCEPTION
        WHEN OTHERS THEN
            RAISE NOTICE 'Extension pg_trgm not created (%): search runs without typo tolerance', SQLERRM;
    END
$$;
