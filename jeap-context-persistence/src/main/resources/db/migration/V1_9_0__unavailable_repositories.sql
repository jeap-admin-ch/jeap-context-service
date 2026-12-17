-- Track which listing supplied the reasons. A replica on an older version may replace
-- a listing during rollout without writing these rows.
CREATE TABLE unavailable_repository (
    source text NOT NULL REFERENCES discovery_source (source) ON DELETE CASCADE,
    listed_at timestamptz NOT NULL,
    name text NOT NULL,
    reason text NOT NULL,
    PRIMARY KEY (source, name)
);
