-- Structure-aware chunking and reuse of unchanged files.

-- Where a chunk is in its file's structure, and the declaration, heading, key or block it is.
ALTER TABLE chunk ADD COLUMN heading_path text;
ALTER TABLE chunk ADD COLUMN symbol_name text;
ALTER TABLE chunk ADD COLUMN symbol_kind text;

-- The heading path is searchable like the content: a search for a heading finds the chunks below it.
DROP INDEX chunk_search_vector_idx;
ALTER TABLE chunk DROP COLUMN search_vector;
ALTER TABLE chunk ADD COLUMN search_vector tsvector GENERATED ALWAYS AS (
    to_tsvector('simple', path || ' ' || coalesce(heading_path, '') || ' ' || content || ' ' || identifier_terms)) STORED;
CREATE INDEX chunk_search_vector_idx ON chunk USING gin (search_vector);

-- How a file was chunked, and whether its structure-aware strategy failed on it.
ALTER TABLE indexed_file ADD COLUMN parser_strategy text NOT NULL DEFAULT 'generic';
ALTER TABLE indexed_file ADD COLUMN parser_fallback boolean NOT NULL DEFAULT false;

-- What decided the chunking of a revision: files are only reused from a revision chunked the same way.
ALTER TABLE index_revision ADD COLUMN chunking text;
ALTER TABLE index_revision ADD COLUMN reused_files integer;
ALTER TABLE index_revision ADD COLUMN strategies jsonb;
ALTER TABLE index_revision ADD COLUMN parser_fallbacks integer;
