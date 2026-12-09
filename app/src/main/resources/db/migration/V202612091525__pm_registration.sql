-- Rule: PM-PMC-001 — a professional manager is a trader entered in the register of professional managers kept in the
-- ЕИСЕС (чл. 47а ЗУЕС): the trader's ЕИК, the registration number and the last day it is valid, entered on the firm's
-- own mandate (body PMC). A renewed certificate is a new row that supersedes the last (the highest `seq`).
-- Rule: PM-SEC-004 — who recorded it and when is on the row itself; nobody is named only with sign-in switched off.
CREATE TABLE identity_org.pm_registration (
  id            uuid PRIMARY KEY,
  seq           bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
  entrance_id   uuid NOT NULL REFERENCES registry.entrance(id),
  mandate_id    uuid NOT NULL REFERENCES identity_org.management_mandate(id),
  trader_eik    text NOT NULL CONSTRAINT pm_registration_trader_eik CHECK (trader_eik ~ '^([0-9]{9}|[0-9]{13})$'),
  register_no   text NOT NULL CHECK (register_no ~ '\S' AND char_length(register_no) <= 100),
  valid_until   date NOT NULL,
  by_issuer     text,
  by_subject    text,
  at            timestamptz NOT NULL,
  CONSTRAINT pm_registration_by_is_whole CHECK ((by_issuer IS NULL) = (by_subject IS NULL))
);
CREATE INDEX pm_registration_mandate ON identity_org.pm_registration (entrance_id, mandate_id, seq);

-- Added to, never changed and never removed. The database's owner can still drop these guards.
CREATE FUNCTION identity_org.pm_registration_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'identity_org.pm_registration: a register entry is added, and never changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER pm_registration_kept BEFORE UPDATE OR DELETE ON identity_org.pm_registration
  FOR EACH ROW EXECUTE FUNCTION identity_org.pm_registration_is_kept();
CREATE TRIGGER pm_registration_not_emptied BEFORE TRUNCATE ON identity_org.pm_registration
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.pm_registration_is_kept();
