-- Search by file name, and what decides whether an active revision is up to date.

-- The name of a chunk's file, lower case with its extension (application.yml), and its stem in canonical form:
-- without directory and last extension, lower case, without the separators _ - . (KeyReferenceCryptoService.java and
-- key-reference-crypto-service.md both give keyreferencecryptoservice; IdentifierTerms.fileStem computes the same).
-- A query naming an identifier, a file or a path is matched against these, with an index, instead of a substring
-- of the whole path - which matched every file below a directory of that name and read nearly every chunk.
-- Plain nullable columns, filled when a chunk is written (JdbcIndexRepository), not generated columns: adding a column
-- without a default changes only the catalog, whereas a stored generated column rewrites the table and rebuilds its
-- vector index - longer than the socket timeout allows on a large index. Chunks written before stay NULL; they are
-- replaced by the first run after this migration, which indexes every repository once more (see below). Until
-- then only the file name match misses them; semantic and keyword search find them as before.
ALTER TABLE chunk ADD COLUMN file_name text;
ALTER TABLE chunk ADD COLUMN file_stem text;
-- text_pattern_ops: equality, and LIKE 'prefix%' for the files whose name starts with an identifier
CREATE INDEX chunk_file_name_idx ON chunk (file_name text_pattern_ops);
CREATE INDEX chunk_file_stem_idx ON chunk (file_stem text_pattern_ops);

-- A commit is indexed again when the file selection, the limits or the chunking changed (selection, a fingerprint),
-- or the term extraction (term_version) - not only when the commit changed. Revisions from before have no selection
-- and the first term version, so every repository is indexed once more after this migration: unchanged files are
-- reused with their embeddings, and their terms are recomputed.
ALTER TABLE index_revision ADD COLUMN selection text;
ALTER TABLE index_revision ADD COLUMN term_version integer NOT NULL DEFAULT 1;
