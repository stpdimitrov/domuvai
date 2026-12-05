-- Rule: PM-FUND-011 — a remedial measure of the building's technical passport, as the entrance plans to fund it: a code
-- (the text a PASSPORT_MEASURE disbursement names, PM-FUND-006), a title, the year it is planned for, its estimated
-- cost in EUR minor units (PM-FEE-016) and where in the passport it comes from. One code per entrance. It keeps the
-- basis it was recorded on, its hash, and the law and engine versions that read it (ADR-001 amendment), all four always.
CREATE TABLE money.fund_measure (
  id                  uuid PRIMARY KEY,
  entrance_id         uuid NOT NULL REFERENCES registry.entrance(id),
  code                text NOT NULL CHECK (code ~ '\S'),
  title               text NOT NULL CHECK (title ~ '\S'),
  planned_year        integer NOT NULL CHECK (planned_year BETWEEN 1 AND 9999),
  cost_minor          bigint NOT NULL CHECK (cost_minor > 0),
  passport_reference  text NOT NULL CHECK (passport_reference ~ '\S'),
  basis               jsonb NOT NULL,
  basis_hash          text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version         text NOT NULL,
  engine_version      text NOT NULL,
  recorded_at         timestamptz NOT NULL DEFAULT now(),
  UNIQUE (entrance_id, code)
);
-- A planned measure is never altered nor removed: a projection read on it must be reproducible (PM-SEC-004).
CREATE RULE fund_measure_no_update AS ON UPDATE TO money.fund_measure DO INSTEAD NOTHING;
CREATE RULE fund_measure_no_delete AS ON DELETE TO money.fund_measure DO INSTEAD NOTHING;
CREATE FUNCTION money.fund_measures_are_kept() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'money.fund_measure holds the planned passport measures, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER fund_measure_no_truncate BEFORE TRUNCATE ON money.fund_measure
  FOR EACH STATEMENT EXECUTE FUNCTION money.fund_measures_are_kept();
