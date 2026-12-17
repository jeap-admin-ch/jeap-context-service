CREATE TABLE pending_indexing_tick (
    tick timestamptz PRIMARY KEY,
    owner uuid,
    claimed_at timestamptz
);

ALTER TABLE discovery_source ADD COLUMN missing_since timestamptz;
