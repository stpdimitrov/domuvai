-- MON-SNAP — Rule: PM-SYS-012 — reports and exports are reproducible: the same period re-exported yields the same
-- figures unless a documented correction intervened. A month's report (money.monthly_report) is its first snapshot;
-- a correction is a new snapshot beside it, never an overwrite: the figures as the journal then held them, the
-- snapshot it supersedes (`supersedes_id`, the report or the correction before it, `seq` counting from 1), why, and
-- the journals posted since that moved the figures (`cited_journals`). Never altered, removed or emptied.
-- Rule: PM-PMC-007 — carries entrance_id and sits under the forced row-level security of RLS-01.
CREATE TABLE money.monthly_report_correction (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  report_id       uuid NOT NULL REFERENCES money.monthly_report(id),
  seq             integer NOT NULL CHECK (seq >= 1),
  supersedes_id   uuid NOT NULL UNIQUE,              -- one successor per snapshot: the chain never forks
  month           text NOT NULL CHECK (month ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
  report          json NOT NULL,
  figures_hash    text NOT NULL CHECK (figures_hash ~ '^[0-9a-f]{64}$'),
  reason          text NOT NULL CHECK (btrim(reason) <> ''),
  cited_journals  json NOT NULL CHECK (json_typeof(cited_journals) = 'array' AND json_array_length(cited_journals) > 0),
  basis           json NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  issued_on       date NOT NULL,
  issued_by       uuid REFERENCES registry.party(id),
  issued_at       timestamptz NOT NULL DEFAULT now(),
  UNIQUE (report_id, seq),
  CONSTRAINT monthly_report_correction_first_supersedes_report CHECK (seq > 1 OR supersedes_id = report_id)
);

CREATE RULE monthly_report_correction_no_update AS ON UPDATE TO money.monthly_report_correction DO INSTEAD NOTHING;
CREATE RULE monthly_report_correction_no_delete AS ON DELETE TO money.monthly_report_correction DO INSTEAD NOTHING;
CREATE TRIGGER monthly_report_correction_no_truncate BEFORE TRUNCATE ON money.monthly_report_correction
  FOR EACH STATEMENT EXECUTE FUNCTION money.monthly_reports_are_kept();

GRANT SELECT, INSERT ON money.monthly_report_correction TO domuvai_scoped;
REVOKE UPDATE, DELETE ON money.monthly_report_correction FROM domuvai_scoped;
ALTER TABLE money.monthly_report_correction ENABLE ROW LEVEL SECURITY;
ALTER TABLE money.monthly_report_correction FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON money.monthly_report_correction
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
