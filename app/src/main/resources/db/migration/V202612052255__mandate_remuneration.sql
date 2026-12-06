-- Rule: PM-GOV-015 — the remuneration the general assembly set for a mandate's office (чл. 11 ал. 1 т. 16, 16а ЗУЕС),
-- given when the mandate is recorded: an amount in EUR minor units per period, and the reference of the GA decision
-- that set it. 0 with its decision is "the GA resolved to pay nothing" — a configured state; all four columns empty is
-- "not set". Nothing in between: an amount without its decision is no remuneration the law knows. Existing mandates
-- are "not set".
ALTER TABLE identity_org.management_mandate
  ADD COLUMN remuneration_minor        money_minor CONSTRAINT management_mandate_remuneration_not_negative CHECK (remuneration_minor >= 0),
  ADD COLUMN remuneration_currency     currency_eur,
  ADD COLUMN remuneration_period       text CONSTRAINT management_mandate_remuneration_period CHECK (remuneration_period IN ('MONTH','YEAR')),
  ADD COLUMN remuneration_decision_ref text CONSTRAINT management_mandate_remuneration_decision_ref CHECK (remuneration_decision_ref ~ '\S' AND char_length(remuneration_decision_ref) <= 500),
  ADD CONSTRAINT management_mandate_remuneration_is_whole CHECK (
    (remuneration_minor IS NULL) = (remuneration_currency IS NULL)
    AND (remuneration_minor IS NULL) = (remuneration_period IS NULL)
    AND (remuneration_minor IS NULL) = (remuneration_decision_ref IS NULL));
COMMENT ON COLUMN identity_org.management_mandate.remuneration_minor IS 'PM-GOV-015: EUR minor units per remuneration_period, set by the GA decision remuneration_decision_ref; 0 = resolved to pay nothing; NULL = not set.';

-- Rule: PM-SEC-011 — the remuneration is kept as the rest of the mandate is: given once, never changed. The guard of
-- V202611231059 now names it too.
CREATE OR REPLACE FUNCTION identity_org.mandate_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND OLD.succeeded_at IS NULL AND NEW.succeeded_at IS NOT NULL
     AND (NEW.id, NEW.entrance_id, NEW.body, NEW.party_id, NEW.elected_by_protocol, NEW.valid_from, NEW.valid_to, NEW.protocol_ref, NEW.chair,
          NEW.remuneration_minor, NEW.remuneration_currency, NEW.remuneration_period, NEW.remuneration_decision_ref)
         IS NOT DISTINCT FROM (OLD.id, OLD.entrance_id, OLD.body, OLD.party_id, OLD.elected_by_protocol, OLD.valid_from, OLD.valid_to, OLD.protocol_ref, OLD.chair,
          OLD.remuneration_minor, OLD.remuneration_currency, OLD.remuneration_period, OLD.remuneration_decision_ref) THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'identity_org.management_mandate: a mandate is added and its end recorded once; it is not otherwise changed, and not removed' USING ERRCODE = 'check_violation';
END $$;

-- Rule: PM-SEC-004 — a RECORDED entry says the remuneration it was recorded with, or none. Earlier entries, refused
-- attempts and every end say nothing.
ALTER TABLE identity_org.mandate_act
  ADD COLUMN remuneration_minor        money_minor,
  ADD COLUMN remuneration_period       text,
  ADD COLUMN remuneration_decision_ref text;
