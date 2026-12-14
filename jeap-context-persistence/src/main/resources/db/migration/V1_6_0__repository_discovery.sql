-- Repositories discovered from sources (GitHub organisations), and the removal of repositories that are no longer
-- known. Three new, small tables; no existing table is read or changed, so the migration is fast however large the
-- index is. Removing a repository's index happens at runtime, in batches (JdbcIndexRepository.remove), never here.

-- The last successful listing of each source, so that a restart while the source cannot be reached does not forget
-- its repositories, and all instances start from the same list. One row per source, replaced with its repositories in
-- one transaction.
CREATE TABLE discovery_source
(
    source    text PRIMARY KEY,
    listed_at timestamptz NOT NULL
);

-- What the listing found, unfiltered: filters and ids are applied when the catalog is built, so a changed filter takes
-- effect at the next startup without a new listing.
CREATE TABLE discovered_repository
(
    source         text    NOT NULL REFERENCES discovery_source (source) ON DELETE CASCADE,
    name           text    NOT NULL,
    clone_uri      text    NOT NULL,
    default_branch text,
    archived       boolean NOT NULL,
    fork           boolean NOT NULL,
    PRIMARY KEY (source, name)
);

-- Indexed repositories that are neither configured nor discovered, and since when: removed from the index once they
-- have been missing for jeap.indexing.indexing.removal-grace. A repository known again is forgotten here.
CREATE TABLE missing_repository
(
    repository_id text PRIMARY KEY,
    missing_since timestamptz NOT NULL
);
