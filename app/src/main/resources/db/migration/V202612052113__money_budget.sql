-- Rule: PM-FEE-013 — an entrance's annual budget of income and expenses, as its general assembly adopted it: the
-- decision it was adopted under (`decision_id`), the calendar year it covers, and one line per charge kind —
-- MANAGEMENT, MAINTENANCE, REPAIR_FUND — each a budgeted income and a budgeted expense in EUR minor units (PM-FEE-016).
-- One budget per entrance per year. It keeps the basis it was recorded on, its hash, and the law and engine versions
-- that read it (ADR-001 amendment), all four always.
CREATE TABLE money.budget (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  decision_id     text NOT NULL CHECK (decision_id <> ''),
  year            integer NOT NULL CHECK (year BETWEEN 1 AND 9999),
  lines           jsonb NOT NULL,
  basis           jsonb NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  recorded_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (entrance_id, year)
);
-- A budget is never altered nor removed: it is what the assembly adopted (PM-SEC-004).
CREATE RULE budget_no_update AS ON UPDATE TO money.budget DO INSTEAD NOTHING;
CREATE RULE budget_no_delete AS ON DELETE TO money.budget DO INSTEAD NOTHING;
CREATE FUNCTION money.budgets_are_kept() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'money.budget holds what the assemblies adopted, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER budget_no_truncate BEFORE TRUNCATE ON money.budget
  FOR EACH STATEMENT EXECUTE FUNCTION money.budgets_are_kept();
