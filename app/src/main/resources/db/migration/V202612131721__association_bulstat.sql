-- Rule: PM-REG-005 — the association's BULSTAT registration, kept with the association (чл. 29 ЗУЕС): its ЕИК/BULSTAT
-- code (9 or 13 digits, check digit verified by the application), the day it was registered and the registering
-- authority's reference. A correction is a new row that supersedes the last (the highest `seq`).
-- Rule: PM-SEC-004 — who recorded it and when is on the row itself; nobody is named only with sign-in switched off.
-- The registration is kept with its entrance's own agreement: (agreement_id, entrance_id) is that agreement's pair.
ALTER TABLE identity_org.association_agreement ADD CONSTRAINT association_agreement_of_entrance UNIQUE (id, entrance_id);
CREATE TABLE identity_org.association_bulstat (
  id             uuid PRIMARY KEY,
  seq            bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
  entrance_id    uuid NOT NULL REFERENCES registry.entrance(id),
  agreement_id   uuid NOT NULL,
  code           text NOT NULL CONSTRAINT association_bulstat_code CHECK (code ~ '^([0-9]{9}|[0-9]{13})$'),
  registered_on  date NOT NULL,
  authority_ref  text NOT NULL CHECK (authority_ref ~ '\S' AND char_length(authority_ref) <= 200),
  by_issuer      text,
  by_subject     text,
  at             timestamptz NOT NULL,
  CONSTRAINT association_bulstat_of_its_agreement FOREIGN KEY (agreement_id, entrance_id) REFERENCES identity_org.association_agreement(id, entrance_id),
  CONSTRAINT association_bulstat_by_is_whole CHECK ((by_issuer IS NULL) = (by_subject IS NULL))
);
CREATE INDEX association_bulstat_agreement ON identity_org.association_bulstat (agreement_id, seq);

-- Added to, never changed and never removed. The database's owner can still drop these guards.
CREATE TRIGGER association_bulstat_kept BEFORE UPDATE OR DELETE ON identity_org.association_bulstat
  FOR EACH ROW EXECUTE FUNCTION identity_org.association_is_kept();
CREATE TRIGGER association_bulstat_not_emptied BEFORE TRUNCATE ON identity_org.association_bulstat
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.association_is_kept();
