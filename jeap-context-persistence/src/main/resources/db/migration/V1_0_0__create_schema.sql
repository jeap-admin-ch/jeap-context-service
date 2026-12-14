-- The index of the indexing service. Everything a query or a read needs is in these tables: the Git clones an
-- indexing run reads from are deleted when it ends.

CREATE EXTENSION IF NOT EXISTS vector;

-- One row per repository that has ever been indexed: which revision is the one queries see, and whether an
-- indexing run currently holds the repository (a lease, so that only one instance indexes it at a time).
CREATE TABLE repository_state
(
    repository_id      text PRIMARY KEY,
    active_revision_id uuid,
    run_state          text        NOT NULL DEFAULT 'IDLE',
    run_owner          text,
    run_started_at     timestamptz,
    last_run_outcome   text,
    last_run_at        timestamptz,
    last_error         text
);

-- One indexing run of one commit. Its files and chunks are written while it is INDEXING and only become visible to
-- queries when the run is published (state ACTIVE, repository_state.active_revision_id pointing to it).
CREATE TABLE index_revision
(
    id            uuid PRIMARY KEY,
    repository_id text        NOT NULL,
    branch        text,
    commit_sha    text        NOT NULL,
    state         text        NOT NULL,
    started_at    timestamptz NOT NULL,
    finished_at   timestamptz,
    file_count    integer,
    chunk_count   integer,
    skipped       jsonb,
    error         text
);
CREATE INDEX index_revision_repository_idx ON index_revision (repository_id, started_at DESC);

-- The full content of every indexed file, so that a file can be read without a clone.
CREATE TABLE indexed_file
(
    revision_id  uuid    NOT NULL REFERENCES index_revision (id) ON DELETE CASCADE,
    path         text    NOT NULL,
    blob_id      text    NOT NULL,
    language     text    NOT NULL,
    file_type    text    NOT NULL,
    content_kind text    NOT NULL,
    size_bytes   integer NOT NULL,
    line_count   integer NOT NULL,
    content      text    NOT NULL,
    PRIMARY KEY (revision_id, path)
);

-- The chunks: the unit of search, with their embedding for semantic search and their terms for lexical search.
-- Embeddings and lexical data are one row, written in one transaction, so the two retrieval paths always see the
-- same chunks. The vector dimension is the one of the embedding model (all-MiniLM-L6-v2: 384).
CREATE TABLE chunk
(
    id               uuid PRIMARY KEY,
    revision_id      uuid        NOT NULL REFERENCES index_revision (id) ON DELETE CASCADE,
    repository_id    text        NOT NULL,
    path             text        NOT NULL,
    chunk_index      integer     NOT NULL,
    start_line       integer     NOT NULL,
    end_line         integer     NOT NULL,
    language         text        NOT NULL,
    file_type        text        NOT NULL,
    content_kind     text        NOT NULL,
    parser_strategy  text        NOT NULL,
    content          text        NOT NULL,
    content_hash     text        NOT NULL,
    identifier_terms text        NOT NULL,
    search_vector    tsvector GENERATED ALWAYS AS (
        to_tsvector('simple', path || ' ' || content || ' ' || identifier_terms)) STORED,
    embedding        vector(384) NOT NULL
);
CREATE INDEX chunk_revision_idx ON chunk (revision_id);
CREATE INDEX chunk_search_vector_idx ON chunk USING gin (search_vector);
CREATE INDEX chunk_embedding_idx ON chunk USING hnsw (embedding vector_cosine_ops);
