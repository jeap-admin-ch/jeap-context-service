-- How common each search term is: the number of chunks of the active revisions that contain it. The keyword search
-- leaves out the terms that nearly every chunk contains (jeap in an index of jEAP repositories) and keeps the rarest
-- terms of a long query. Derived data, counted from chunk.search_vector after a revision is published and at startup
-- if it never was (JdbcIndexRepository.refreshTermFrequencies); terms in only a few chunks are not stored.
-- Two new, small tables: the migration neither reads nor changes the chunk table, so it is fast however large the
-- index is. Until the first count, the keyword search works as before, with at most the configured number of terms.
CREATE TABLE term_frequency
(
    term   text PRIMARY KEY,
    chunks integer NOT NULL
);

-- What the counts were taken over: the number of active chunks, and when. One row.
CREATE TABLE term_frequency_basis
(
    id           boolean PRIMARY KEY DEFAULT true CHECK (id),
    chunks       integer     NOT NULL,
    refreshed_at timestamptz NOT NULL
);
