-- Rule: PM-PMC-003 — the professional manager holds professional liability insurance, concluded within a term of
-- receiving the registration certificate and submitted within a term after, then renewed without interruption. The
-- day the certificate was received is kept on its register entry; null on an entry recorded before it was asked for.
ALTER TABLE identity_org.pm_registration ADD COLUMN received_on date;

-- Each policy on the firm's own mandate: insurer, number, cover, the day concluded and the day submitted (null while
-- it is not). A correction is a new row naming the one it supersedes; a row is superseded at most once.
-- Rule: PM-SEC-004 — who recorded it and when is on the row itself.
CREATE TABLE identity_org.pm_insurance (
  id            uuid PRIMARY KEY,
  seq           bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
  entrance_id   uuid NOT NULL REFERENCES registry.entrance(id),
  mandate_id    uuid NOT NULL REFERENCES identity_org.management_mandate(id),
  supersedes    uuid UNIQUE REFERENCES identity_org.pm_insurance(id),
  insurer       text NOT NULL CHECK (insurer ~ '\S' AND char_length(insurer) <= 200),
  policy_no     text NOT NULL CHECK (policy_no ~ '\S' AND char_length(policy_no) <= 100),
  cover_from    date NOT NULL,
  cover_to      date NOT NULL,
  concluded_on  date NOT NULL,
  submitted_on  date,
  by_issuer     text,
  by_subject    text,
  at            timestamptz NOT NULL,
  CONSTRAINT pm_insurance_cover CHECK (cover_from <= cover_to),
  CONSTRAINT pm_insurance_submitted_after CHECK (submitted_on IS NULL OR submitted_on >= concluded_on),
  CONSTRAINT pm_insurance_by_is_whole CHECK ((by_issuer IS NULL) = (by_subject IS NULL))
);
CREATE INDEX pm_insurance_mandate ON identity_org.pm_insurance (entrance_id, mandate_id, seq);

-- Added to, never changed and never removed. The database's owner can still drop these guards.
CREATE FUNCTION identity_org.pm_insurance_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'identity_org.pm_insurance: an insurance policy is added, and never changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER pm_insurance_kept BEFORE UPDATE OR DELETE ON identity_org.pm_insurance
  FOR EACH ROW EXECUTE FUNCTION identity_org.pm_insurance_is_kept();
CREATE TRIGGER pm_insurance_not_emptied BEFORE TRUNCATE ON identity_org.pm_insurance
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.pm_insurance_is_kept();
