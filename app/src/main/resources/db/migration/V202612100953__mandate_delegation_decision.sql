-- Rule: PM-GOV-010, PM-PMC-004 — the firm's own mandate (body PMC) rests on the GA decision that delegated the executive
-- powers to it, taken by the delegation item's majority: the decision's id is kept on the mandate. Only a firm's mandate
-- carries one, and a firm's mandate recorded from now on must. A PMC row written before this has none (NOT VALID).
ALTER TABLE identity_org.management_mandate
  ADD COLUMN delegation_decision_id text CONSTRAINT management_mandate_delegation_decision_id CHECK (delegation_decision_id ~ '\S' AND char_length(delegation_decision_id) <= 500),
  ADD CONSTRAINT management_mandate_delegation_only_firm CHECK (delegation_decision_id IS NULL OR body = 'PMC');
ALTER TABLE identity_org.management_mandate
  ADD CONSTRAINT management_mandate_firm_is_delegated CHECK (body <> 'PMC' OR delegation_decision_id IS NOT NULL) NOT VALID;
COMMENT ON COLUMN identity_org.management_mandate.delegation_decision_id IS 'PM-PMC-004: the passed GA decision of the delegation item the firm''s mandate (PMC) rests on; NULL on any other office.';

-- Rule: PM-SEC-011 — the decision is kept as the rest of the mandate is: given once, never changed. The guard of
-- V202612052255 now names it too.
CREATE OR REPLACE FUNCTION identity_org.mandate_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND OLD.succeeded_at IS NULL AND NEW.succeeded_at IS NOT NULL
     AND (NEW.id, NEW.entrance_id, NEW.body, NEW.party_id, NEW.elected_by_protocol, NEW.valid_from, NEW.valid_to, NEW.protocol_ref, NEW.chair,
          NEW.remuneration_minor, NEW.remuneration_currency, NEW.remuneration_period, NEW.remuneration_decision_ref, NEW.delegation_decision_id)
         IS NOT DISTINCT FROM (OLD.id, OLD.entrance_id, OLD.body, OLD.party_id, OLD.elected_by_protocol, OLD.valid_from, OLD.valid_to, OLD.protocol_ref, OLD.chair,
          OLD.remuneration_minor, OLD.remuneration_currency, OLD.remuneration_period, OLD.remuneration_decision_ref, OLD.delegation_decision_id) THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'identity_org.management_mandate: a mandate is added and its end recorded once; it is not otherwise changed, and not removed' USING ERRCODE = 'check_violation';
END $$;

-- Rule: PM-SEC-004 — a RECORDED entry of a firm's mandate says the decision it was recorded on.
ALTER TABLE identity_org.mandate_act ADD COLUMN delegation_decision_id text;
