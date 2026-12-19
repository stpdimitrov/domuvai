-- DEC-02. Rules: PM-SEC-004, PM-FEE-012 — a mis-recorded paper decision is corrected by a superseding record (#398).
-- The record stays append-only: a correction is a new paper decision naming the one it replaces and why; who made it
-- and when are its own login and recorded_at. The corrected row is never edited — it stays, read as superseded.
-- A record is superseded once (a chain, never a fork), and only by a record of its own entrance.
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_of_its_entrance UNIQUE (id, entrance_id);
ALTER TABLE assembly.paper_decision ADD COLUMN supersedes uuid;
ALTER TABLE assembly.paper_decision ADD COLUMN correction_reason text;
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_superseded_once UNIQUE (supersedes);
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_supersedes_its_entrance
  FOREIGN KEY (supersedes, entrance_id) REFERENCES assembly.paper_decision (id, entrance_id);
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_correction_whole
  CHECK ((supersedes IS NULL) = (correction_reason IS NULL) AND (correction_reason IS NULL OR btrim(correction_reason) <> ''));
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_not_itself CHECK (supersedes <> id);
