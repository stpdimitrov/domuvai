-- LAW-11 — bills in progress: a bill touching the statute, seen on a watched list, is a low-priority watch item.
-- Rule: PM-LAW-010 — known before it is in force. One item per bill entry and source. Append-only.
-- Rule: PM-LAW-001 — the watcher's role writes it; it is a note to a person, never a change to a rule.
-- Not per entrance, so no entrance_id and no row-level security, as the other watch tables (V202612220307).
CREATE TABLE law.watch_item (
  id           uuid PRIMARY KEY,
  source_id    text NOT NULL,
  retrieval_id uuid NOT NULL REFERENCES law.source_retrieval,   -- the archived page it was first read on
  opened_at    timestamptz NOT NULL,
  priority     text NOT NULL CHECK (priority = 'low'),
  entry        text NOT NULL CHECK (entry <> ''),
  entry_sha256 text NOT NULL CHECK (entry_sha256 ~ '^[0-9a-f]{64}$'),
  UNIQUE (source_id, entry_sha256)
);
GRANT SELECT, INSERT ON law.watch_item TO domuvai_law_watcher;
