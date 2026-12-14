-- Code navigation: the definitions and references of the indexed code, per revision like the chunks.

CREATE TABLE symbol
(
    revision_id    uuid    NOT NULL REFERENCES index_revision (id) ON DELETE CASCADE,
    repository_id  text    NOT NULL,
    path           text    NOT NULL,
    name           text    NOT NULL,
    qualified_name text    NOT NULL,
    kind           text    NOT NULL,
    container      text,
    start_line     integer NOT NULL,
    start_column   integer NOT NULL,
    end_line       integer NOT NULL,
    name_line      integer NOT NULL,
    name_column    integer NOT NULL,
    signature      text,
    doc_comment    text,
    visibility     text
);
CREATE INDEX symbol_name_idx ON symbol (revision_id, name);
CREATE INDEX symbol_path_idx ON symbol (revision_id, path, start_line);

-- A use of a name. Which definition it means is decided when it is looked up, by name: a change in another file
-- cannot make a stored resolution stale.
CREATE TABLE symbol_reference
(
    revision_id   uuid    NOT NULL REFERENCES index_revision (id) ON DELETE CASCADE,
    repository_id text    NOT NULL,
    path          text    NOT NULL,
    name          text    NOT NULL,
    kind          text    NOT NULL,
    line          integer NOT NULL,
    start_column  integer NOT NULL,
    end_column    integer NOT NULL,
    enclosing     text
);
CREATE INDEX symbol_reference_name_idx ON symbol_reference (revision_id, name);
CREATE INDEX symbol_reference_path_idx ON symbol_reference (revision_id, path, line);
CREATE INDEX symbol_reference_enclosing_idx ON symbol_reference (revision_id, path, enclosing);

ALTER TABLE index_revision ADD COLUMN symbol_count integer;
ALTER TABLE index_revision ADD COLUMN reference_count integer;
