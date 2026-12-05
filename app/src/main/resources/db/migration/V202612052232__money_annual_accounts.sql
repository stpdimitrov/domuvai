-- Rule: PM-FEE-013, PM-REG-011 — the general assembly's approval of an entrance's annual accounts, recorded as the
-- passed decision that approved them (`decision_id`), never a status: the calendar year, the year's budget where one
-- was recorded (`budget_id`), and the figures approved, one line per charge kind in EUR minor units (PM-FEE-016).
-- One approval per entrance per year. It keeps its basis, its hash, and the law and engine versions (ADR-001 amendment).
CREATE TABLE money.annual_accounts (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  decision_id     text NOT NULL CHECK (decision_id <> ''),
  year            integer NOT NULL CHECK (year BETWEEN 1 AND 9999),
  budget_id       uuid REFERENCES money.budget(id),
  lines           jsonb NOT NULL,
  basis           jsonb NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  recorded_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (entrance_id, year)
);
-- An approval is never altered nor removed: it is what the assembly approved (PM-SEC-004).
CREATE RULE annual_accounts_no_update AS ON UPDATE TO money.annual_accounts DO INSTEAD NOTHING;
CREATE RULE annual_accounts_no_delete AS ON DELETE TO money.annual_accounts DO INSTEAD NOTHING;
CREATE FUNCTION money.approvals_are_kept() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'money.annual_accounts holds what the assemblies approved, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER annual_accounts_no_truncate BEFORE TRUNCATE ON money.annual_accounts
  FOR EACH STATEMENT EXECUTE FUNCTION money.approvals_are_kept();
