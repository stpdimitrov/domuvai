-- REG-09a. Rules: PM-REG-009, PM-REG-010 — the monthly income and expense report of an entrance, generated from its own
-- journal once the month has ended in Sofia, and archived: the figures frozen at issue (`report`), its canonical basis
-- and the hash that stamps it, the law and engine versions (ADR-001 amendment). One per entrance per month.
CREATE TABLE money.monthly_report (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  month           text NOT NULL CHECK (month ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
  report          jsonb NOT NULL,
  basis           jsonb NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  issued_on       date NOT NULL,
  issued_by       uuid REFERENCES registry.party(id),
  issued_at       timestamptz NOT NULL DEFAULT now(),
  UNIQUE (entrance_id, month)
);
-- PM-REG-009 — the act of posting a report at a visible, publicly accessible place: the day, the place, who recorded
-- it. Once per report.
CREATE TABLE money.monthly_report_posting (
  id           uuid PRIMARY KEY,
  report_id    uuid NOT NULL UNIQUE REFERENCES money.monthly_report(id),
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  posted_on    date NOT NULL,
  place        text NOT NULL CHECK (btrim(place) <> ''),
  posted_by    uuid REFERENCES registry.party(id),
  recorded_at  timestamptz NOT NULL DEFAULT now()
);
-- A report and its posting are never altered nor removed: they are the book's archive (PM-REG-010, PM-SEC-004).
CREATE RULE monthly_report_no_update AS ON UPDATE TO money.monthly_report DO INSTEAD NOTHING;
CREATE RULE monthly_report_no_delete AS ON DELETE TO money.monthly_report DO INSTEAD NOTHING;
CREATE RULE monthly_report_posting_no_update AS ON UPDATE TO money.monthly_report_posting DO INSTEAD NOTHING;
CREATE RULE monthly_report_posting_no_delete AS ON DELETE TO money.monthly_report_posting DO INSTEAD NOTHING;
CREATE FUNCTION money.monthly_reports_are_kept() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is the archive of the monthly reports, and is not emptied', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER monthly_report_no_truncate BEFORE TRUNCATE ON money.monthly_report
  FOR EACH STATEMENT EXECUTE FUNCTION money.monthly_reports_are_kept();
CREATE TRIGGER monthly_report_posting_no_truncate BEFORE TRUNCATE ON money.monthly_report_posting
  FOR EACH STATEMENT EXECUTE FUNCTION money.monthly_reports_are_kept();
