-- INT-GOLIVE (#1311). ADR-012 §7 — no entrance is billed for real until at least one real fee sheet reproduces to the cent
-- through the dry-run. This is the evidence of each attempt: the sheet's hash, the dry-run's whole report, who and when,
-- and the basis, law and engine versions it was run under. A failing run is recorded too.
-- Rule: PM-FEE-014 — a past bill is exactly reproducible; the reproduction names what it was reproduced from.
-- Rule: PM-SEC-004 — added, never changed nor removed.
-- Rule: PM-PMC-007 — entrance_id under forced row-level security.
CREATE TABLE intake.fee_sheet_reproduction (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  sheet_sha256    text NOT NULL CHECK (sheet_sha256 ~ '^[0-9a-f]{64}$'),
  period          text NOT NULL CHECK (period ~ '^\d{4}-\d{2}$'),
  legal_date      date NOT NULL,
  rows_parsed     integer NOT NULL CHECK (rows_parsed >= 0),
  matched         integer NOT NULL CHECK (matched >= 0),
  differing       integer NOT NULL CHECK (differing >= 0),
  reproduced      boolean NOT NULL,
  report          jsonb NOT NULL,                              -- the DryRunReport as answered: diffs per unit, violations
  recorded_by     uuid,                                        -- the sign-in's party; none only with sign-in switched off
  recorded_at     timestamptz NOT NULL,
  basis           json NOT NULL,                               -- kept byte for byte, so its basis_hash recomputes from storage (PM-LAW-007)
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  CONSTRAINT fee_sheet_reproduction_counts CHECK (matched + differing <= rows_parsed),
  CONSTRAINT fee_sheet_reproduction_to_the_cent CHECK (NOT reproduced OR (rows_parsed > 0 AND differing = 0 AND matched = rows_parsed))
);
CREATE INDEX fee_sheet_reproduction_by_entrance ON intake.fee_sheet_reproduction (entrance_id, recorded_at DESC);
COMMENT ON TABLE intake.fee_sheet_reproduction IS 'Each go-live reproduction of a real fee sheet through the dry-run (ADR-012 §7, PM-FEE-014); added, never changed.';

CREATE FUNCTION intake.fee_sheet_reproduction_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'a fee-sheet reproduction is evidence: added, never changed nor removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER fee_sheet_reproduction_kept BEFORE UPDATE OR DELETE ON intake.fee_sheet_reproduction
  FOR EACH ROW EXECUTE FUNCTION intake.fee_sheet_reproduction_is_kept();
CREATE TRIGGER fee_sheet_reproduction_not_emptied BEFORE TRUNCATE ON intake.fee_sheet_reproduction
  FOR EACH STATEMENT EXECUTE FUNCTION intake.fee_sheet_reproduction_is_kept();

GRANT SELECT, INSERT ON intake.fee_sheet_reproduction TO domuvai_scoped;
REVOKE UPDATE, DELETE, TRUNCATE ON intake.fee_sheet_reproduction FROM domuvai_scoped;
ALTER TABLE intake.fee_sheet_reproduction ENABLE ROW LEVEL SECURITY;
ALTER TABLE intake.fee_sheet_reproduction FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON intake.fee_sheet_reproduction
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
