ALTER TABLE pending_indexing_tick
    ADD COLUMN failures integer NOT NULL DEFAULT 0,
    ADD COLUMN retry_after timestamptz;
