-- Rule: PM-GOV-013 — the owners' association's founding agreement (чл. 28 ЗУЕС): its name, seat, purpose, the order in
-- which it decides, and the composition and mandate of each of its bodies; one agreement per entrance.
-- Rule: PM-GOV-011 — it is stored only when its founding owners held at least the threshold in force on the day it was
-- agreed (чл. 25 ЗУЕС); what they held, the threshold and the rule are its `basis`, pinned by `basis_hash`,
-- `law_version` and `engine_version` (ADR-001 amendment). The founders are party ids only (registry's, no foreign key
-- across modules, ADR-003).
-- Rule: PM-SEC-004 — who recorded it and when is on the row itself; nobody is named only with sign-in switched off.
CREATE TABLE identity_org.association_agreement (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL UNIQUE REFERENCES registry.entrance(id),
  name            text NOT NULL CHECK (name ~ '\S' AND char_length(name) <= 200),
  seat            text NOT NULL CHECK (seat ~ '\S' AND char_length(seat) <= 300),
  purpose         text NOT NULL CHECK (purpose ~ '\S' AND char_length(purpose) <= 4000),
  decision_order  text NOT NULL CHECK (decision_order ~ '\S' AND char_length(decision_order) <= 8000),
  agreed_on       date NOT NULL,
  founders_pct    numeric NOT NULL CHECK (founders_pct > 0),
  threshold_pct   numeric NOT NULL,
  basis           jsonb NOT NULL,
  basis_hash      text NOT NULL,
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  by_issuer       text,
  by_subject      text,
  at              timestamptz NOT NULL,
  CONSTRAINT association_agreement_reached CHECK (founders_pct >= threshold_pct),
  CONSTRAINT association_agreement_by_is_whole CHECK ((by_issuer IS NULL) = (by_subject IS NULL))
);

CREATE TABLE identity_org.association_body (
  agreement_id    uuid NOT NULL REFERENCES identity_org.association_agreement(id),
  ordinal         int NOT NULL CHECK (ordinal >= 1),
  name            text NOT NULL CHECK (name ~ '\S' AND char_length(name) <= 200),
  composition     text NOT NULL CHECK (composition ~ '\S' AND char_length(composition) <= 4000),
  mandate         text NOT NULL CHECK (mandate ~ '\S' AND char_length(mandate) <= 4000),
  PRIMARY KEY (agreement_id, ordinal)
);

CREATE TABLE identity_org.association_founder (
  agreement_id    uuid NOT NULL REFERENCES identity_org.association_agreement(id),
  party_id        uuid NOT NULL,
  ideal_parts_pct numeric NOT NULL CHECK (ideal_parts_pct > 0),
  PRIMARY KEY (agreement_id, party_id)
);

-- Added to, never changed and never removed. The database's owner can still drop these guards.
CREATE FUNCTION identity_org.association_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '%: an association agreement is added, and never changed or removed', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER association_agreement_kept BEFORE UPDATE OR DELETE ON identity_org.association_agreement
  FOR EACH ROW EXECUTE FUNCTION identity_org.association_is_kept();
CREATE TRIGGER association_agreement_not_emptied BEFORE TRUNCATE ON identity_org.association_agreement
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.association_is_kept();
CREATE TRIGGER association_body_kept BEFORE UPDATE OR DELETE ON identity_org.association_body
  FOR EACH ROW EXECUTE FUNCTION identity_org.association_is_kept();
CREATE TRIGGER association_body_not_emptied BEFORE TRUNCATE ON identity_org.association_body
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.association_is_kept();
CREATE TRIGGER association_founder_kept BEFORE UPDATE OR DELETE ON identity_org.association_founder
  FOR EACH ROW EXECUTE FUNCTION identity_org.association_is_kept();
CREATE TRIGGER association_founder_not_emptied BEFORE TRUNCATE ON identity_org.association_founder
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.association_is_kept();
