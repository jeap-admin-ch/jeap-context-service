CREATE TABLE indexing_batch (
    id uuid PRIMARY KEY,
    trigger_name text NOT NULL,
    published boolean NOT NULL DEFAULT false,
    started_at timestamptz
);

ALTER TABLE repository_state
    ADD COLUMN corpus text NOT NULL DEFAULT 'default',
    ADD COLUMN queued_at timestamptz,
    ADD COLUMN force_index boolean NOT NULL DEFAULT false,
    ADD COLUMN batch_id uuid REFERENCES indexing_batch;

CREATE INDEX repository_queue ON repository_state (queued_at, repository_id) WHERE queued_at IS NOT NULL;
CREATE INDEX repository_batch ON repository_state (batch_id) WHERE batch_id IS NOT NULL;

CREATE TABLE indexing_schedule (
    singleton boolean PRIMARY KEY CHECK (singleton),
    last_tick timestamptz NOT NULL
);
