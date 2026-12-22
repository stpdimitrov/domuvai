-- LAW-08 — the law watcher: what each statute source said, and when; a change opens a review; a dead source an incident.
-- Rule: PM-LAW-004 — every poll is a retrieval row (URL, timestamp, content hash); the bytes are archived by their hash.
-- Rule: PM-LAW-008 — a failed poll is a row too, never a gap; past the configured run count it opens an incident.
-- Rule: PM-LAW-001 — the watcher runs as domuvai_law_watcher, which may write this schema's watch tables and nothing else.
--
-- Not per entrance, so no entrance_id and no row-level security: a statute source (ДВ, the ministry's page) is the
-- country's, not an entrance's — the same bytes bind every entrance, and no row here names or reveals one. Nor is the
-- schema granted to domuvai_scoped: no request reads or writes it.
CREATE SCHEMA IF NOT EXISTS law;

-- The retrieved bytes, once per distinct content: what the law said, kept by what it hashes to.
CREATE TABLE law.source_document (
  content_sha256 text PRIMARY KEY CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
  content        bytea NOT NULL,
  media_type     text
);

-- Every poll of every source, reached or not. Append-only.
CREATE TABLE law.source_retrieval (
  id             uuid PRIMARY KEY,
  source_id      text NOT NULL,
  url            text NOT NULL,
  retrieved_at   timestamptz NOT NULL,
  content_sha256 text REFERENCES law.source_document,
  failure        text,
  changed        boolean,   -- NULL when the poll failed: unknown, never "no change" (PM-LAW-008)
  CONSTRAINT retrieval_read_or_failed CHECK ((content_sha256 IS NULL) <> (failure IS NULL)),
  CONSTRAINT retrieval_change_only_when_read CHECK ((changed IS NULL) = (failure IS NOT NULL))
);
CREATE INDEX source_retrieval_by_source ON law.source_retrieval (source_id, retrieved_at);

-- A detected change, for a human to read and apply (PM-LAW-001: detected automatically, applied manually). Append-only.
CREATE TABLE law.review_task (
  id               uuid PRIMARY KEY,
  source_id        text NOT NULL,
  retrieval_id     uuid NOT NULL UNIQUE REFERENCES law.source_retrieval,
  previous_sha256  text NOT NULL REFERENCES law.source_document,
  content_sha256   text NOT NULL REFERENCES law.source_document,
  opened_at        timestamptz NOT NULL
);

-- A source unreachable for the configured number of consecutive runs. One open at a time; closed when it answers.
CREATE TABLE law.source_incident (
  id           uuid PRIMARY KEY,
  source_id    text NOT NULL,
  opened_at    timestamptz NOT NULL,
  failed_runs  integer NOT NULL CHECK (failed_runs > 0),
  last_failure text NOT NULL,
  closed_at    timestamptz
);
CREATE UNIQUE INDEX source_incident_one_open ON law.source_incident (source_id) WHERE closed_at IS NULL;

-- The watcher's credential (ADR-009's pattern: limits held by a grant, not by code). Explicit grants only.
DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'domuvai_law_watcher') THEN
    CREATE ROLE domuvai_law_watcher NOLOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT NOCREATEDB NOCREATEROLE;
  END IF;
END $$;
GRANT domuvai_law_watcher TO CURRENT_USER;   -- the worker's login becomes it (SET LOCAL ROLE) for a poll
GRANT USAGE ON SCHEMA law TO domuvai_law_watcher;
GRANT SELECT, INSERT ON law.source_document, law.source_retrieval, law.review_task TO domuvai_law_watcher;
GRANT SELECT, INSERT, UPDATE (closed_at) ON law.source_incident TO domuvai_law_watcher;
