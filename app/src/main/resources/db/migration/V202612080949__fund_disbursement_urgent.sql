-- PM-VOTE-009 — a disbursement the management board decides as urgent under a GA decision's standing authorisation:
-- it cites that decision and records the board's reason, never an emergency's justification instead.
ALTER TABLE money.fund_disbursement ADD COLUMN urgent_reason text
  CONSTRAINT fund_disbursement_urgent_reason_not_blank CHECK (urgent_reason ~ '\S');
ALTER TABLE money.fund_disbursement
  ADD CONSTRAINT fund_disbursement_urgent_cites_decision CHECK (urgent_reason IS NULL OR decision_id IS NOT NULL);

-- What was signed off is never rewritten — the urgent reason with it.
CREATE OR REPLACE FUNCTION money.fund_disbursement_closes_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status <> 'COMMITTED' THEN
    RAISE EXCEPTION 'fund disbursement % is already %, and closes once', OLD.id, OLD.status
      USING ERRCODE = 'check_violation';
  END IF;
  IF (NEW.id, NEW.entrance_id, NEW.fund_account_id, NEW.amount_minor, NEW.currency, NEW.purpose, NEW.decision_id,
      NEW.passport_measure, NEW.emergency_justification, NEW.authorised_by, NEW.committed_on, NEW.urgent_reason)
     IS DISTINCT FROM
     (OLD.id, OLD.entrance_id, OLD.fund_account_id, OLD.amount_minor, OLD.currency, OLD.purpose, OLD.decision_id,
      OLD.passport_measure, OLD.emergency_justification, OLD.authorised_by, OLD.committed_on, OLD.urgent_reason) THEN
    RAISE EXCEPTION 'fund disbursement % stands as signed off, and is not rewritten', OLD.id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
