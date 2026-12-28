-- SEC10-14 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). The last personal values of money are stored only sealed,
-- through the field cipher, under the entrance's own key: a handover signature's artefact (it carries the signer's
-- certificate), and why a disbursement is urgent, an emergency or cancelled, why a note corrects a charge and why a
-- report was corrected — words that name or describe people. Nothing looks a row up by any of them, so no blind index
-- is kept. New writes leave the plaintext columns NULL; a later slice drops them. No stored basis is rewritten.
ALTER TABLE money.fund_handover_signature ADD COLUMN signature_sealed bytea;
ALTER TABLE money.fund_handover_signature ALTER COLUMN signature DROP NOT NULL;
ALTER TABLE money.fund_disbursement ADD COLUMN emergency_justification_sealed bytea;
ALTER TABLE money.fund_disbursement ADD COLUMN urgent_reason_sealed bytea;
ALTER TABLE money.fund_disbursement ADD COLUMN cancel_reason_sealed bytea;
ALTER TABLE money.charge_note ADD COLUMN reason_sealed bytea;
ALTER TABLE money.charge_note ALTER COLUMN reason DROP NOT NULL;
ALTER TABLE money.monthly_report_correction ADD COLUMN reason_sealed bytea;
ALTER TABLE money.monthly_report_correction ALTER COLUMN reason DROP NOT NULL;

-- each value is held one way, exactly: in plaintext (a row written before this file) or sealed. A sealed value is 33
-- bytes beside the plaintext's UTF-8 (FieldCipher), so 34 is the shortest.
ALTER TABLE money.fund_handover_signature
  ADD CONSTRAINT fund_handover_signature_signature_one_way CHECK ((signature IS NULL) <> (signature_sealed IS NULL)),
  ADD CONSTRAINT fund_handover_signature_signature_sealed_length CHECK (octet_length(signature_sealed) >= 34);
ALTER TABLE money.charge_note
  ADD CONSTRAINT charge_note_reason_one_way CHECK ((reason IS NULL) <> (reason_sealed IS NULL)),
  ADD CONSTRAINT charge_note_reason_sealed_length CHECK (octet_length(reason_sealed) >= 34);
ALTER TABLE money.monthly_report_correction
  ADD CONSTRAINT monthly_report_correction_reason_one_way CHECK ((reason IS NULL) <> (reason_sealed IS NULL)),
  ADD CONSTRAINT monthly_report_correction_reason_sealed_length CHECK (octet_length(reason_sealed) >= 34);

-- the disbursement's own rules (PM-FUND-007, PM-FUND-008, PM-VOTE-009) read whichever way the words are held
ALTER TABLE money.fund_disbursement
  DROP CONSTRAINT fund_disbursement_decision_or_emergency,
  DROP CONSTRAINT fund_disbursement_emergency_is_works,
  DROP CONSTRAINT fund_disbursement_urgent_cites_decision,
  DROP CONSTRAINT fund_disbursement_cancel_reason_recorded;
ALTER TABLE money.fund_disbursement
  ADD CONSTRAINT fund_disbursement_decision_or_emergency
    CHECK ((decision_id IS NULL) = (num_nonnulls(emergency_justification, emergency_justification_sealed) > 0)),
  ADD CONSTRAINT fund_disbursement_emergency_is_works
    CHECK (num_nonnulls(emergency_justification, emergency_justification_sealed) = 0 OR purpose = 'WORKS'),
  ADD CONSTRAINT fund_disbursement_urgent_cites_decision
    CHECK (num_nonnulls(urgent_reason, urgent_reason_sealed) = 0 OR decision_id IS NOT NULL),
  ADD CONSTRAINT fund_disbursement_cancel_reason_recorded
    CHECK ((cancelled_on IS NULL) = (num_nonnulls(cancel_reason, cancel_reason_sealed) = 0)),
  ADD CONSTRAINT fund_disbursement_emergency_justification_one_way CHECK (num_nonnulls(emergency_justification, emergency_justification_sealed) <= 1),
  ADD CONSTRAINT fund_disbursement_urgent_reason_one_way CHECK (num_nonnulls(urgent_reason, urgent_reason_sealed) <= 1),
  ADD CONSTRAINT fund_disbursement_cancel_reason_one_way CHECK (num_nonnulls(cancel_reason, cancel_reason_sealed) <= 1),
  ADD CONSTRAINT fund_disbursement_emergency_justification_sealed_length CHECK (octet_length(emergency_justification_sealed) >= 34),
  ADD CONSTRAINT fund_disbursement_urgent_reason_sealed_length CHECK (octet_length(urgent_reason_sealed) >= 34),
  ADD CONSTRAINT fund_disbursement_cancel_reason_sealed_length CHECK (octet_length(cancel_reason_sealed) >= 34);

-- Rule: PM-SEC-004 — still append-only. The one change a row takes besides its own is the one-off sealing of a row
-- written in plaintext (DOMUVAI_SEAL_EXISTING=1), in a SYSTEM scope only: the value replaced by the sealed one, once,
-- everything else as it was. Every other UPDATE of these three changes nothing, as before.
DROP RULE fund_handover_signature_no_update ON money.fund_handover_signature;
CREATE FUNCTION money.fund_handover_signature_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF app.scope_is_system()
     AND to_jsonb(NEW) - 'signature' - 'signature_sealed' = to_jsonb(OLD) - 'signature' - 'signature_sealed'
     AND OLD.signature IS NOT NULL AND OLD.signature_sealed IS NULL AND NEW.signature IS NULL AND NEW.signature_sealed IS NOT NULL
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER fund_handover_signature_sealed_once BEFORE UPDATE ON money.fund_handover_signature
  FOR EACH ROW EXECUTE FUNCTION money.fund_handover_signature_sealed_once();
DROP RULE charge_note_no_update ON money.charge_note;
CREATE FUNCTION money.charge_note_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF app.scope_is_system()
     AND to_jsonb(NEW) - 'reason' - 'reason_sealed' = to_jsonb(OLD) - 'reason' - 'reason_sealed'
     -- jsonb forgets spacing and key order, and the hash is over the stored text
     AND NEW.basis::text = OLD.basis::text
     AND OLD.reason IS NOT NULL AND OLD.reason_sealed IS NULL AND NEW.reason IS NULL AND NEW.reason_sealed IS NOT NULL
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER charge_note_sealed_once BEFORE UPDATE ON money.charge_note
  FOR EACH ROW EXECUTE FUNCTION money.charge_note_sealed_once();
DROP RULE monthly_report_correction_no_update ON money.monthly_report_correction;
CREATE FUNCTION money.monthly_report_correction_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF app.scope_is_system()
     AND to_jsonb(NEW) - 'reason' - 'reason_sealed' = to_jsonb(OLD) - 'reason' - 'reason_sealed'
     -- jsonb forgets spacing and key order, and the hashes are over the stored text
     AND NEW.basis::text = OLD.basis::text AND NEW.report::text = OLD.report::text AND NEW.cited_journals::text = OLD.cited_journals::text
     AND OLD.reason IS NOT NULL AND OLD.reason_sealed IS NULL AND NEW.reason IS NULL AND NEW.reason_sealed IS NOT NULL
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER monthly_report_correction_sealed_once BEFORE UPDATE ON money.monthly_report_correction
  FOR EACH ROW EXECUTE FUNCTION money.monthly_report_correction_sealed_once();
REVOKE UPDATE, DELETE ON money.fund_handover_signature FROM domuvai_scoped;

-- a disbursement still closes once; the sealed words are part of what was signed off and is not rewritten
CREATE OR REPLACE FUNCTION money.fund_disbursement_closes_once() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  cols constant text[] := ARRAY['emergency_justification', 'emergency_justification_sealed', 'urgent_reason',
                                'urgent_reason_sealed', 'cancel_reason', 'cancel_reason_sealed'];
BEGIN
  -- the one-off sealing: each of the three is left as it is, or goes from plaintext to sealed; nothing else moves
  IF app.scope_is_system() AND to_jsonb(NEW) <> to_jsonb(OLD) AND to_jsonb(NEW) - cols = to_jsonb(OLD) - cols
     AND ((NEW.emergency_justification IS NOT DISTINCT FROM OLD.emergency_justification
           AND NEW.emergency_justification_sealed IS NOT DISTINCT FROM OLD.emergency_justification_sealed)
          OR (OLD.emergency_justification IS NOT NULL AND OLD.emergency_justification_sealed IS NULL
              AND NEW.emergency_justification IS NULL AND NEW.emergency_justification_sealed IS NOT NULL))
     AND ((NEW.urgent_reason IS NOT DISTINCT FROM OLD.urgent_reason
           AND NEW.urgent_reason_sealed IS NOT DISTINCT FROM OLD.urgent_reason_sealed)
          OR (OLD.urgent_reason IS NOT NULL AND OLD.urgent_reason_sealed IS NULL
              AND NEW.urgent_reason IS NULL AND NEW.urgent_reason_sealed IS NOT NULL))
     AND ((NEW.cancel_reason IS NOT DISTINCT FROM OLD.cancel_reason
           AND NEW.cancel_reason_sealed IS NOT DISTINCT FROM OLD.cancel_reason_sealed)
          OR (OLD.cancel_reason IS NOT NULL AND OLD.cancel_reason_sealed IS NULL
              AND NEW.cancel_reason IS NULL AND NEW.cancel_reason_sealed IS NOT NULL))
  THEN
    RETURN NEW;
  END IF;
  IF OLD.status <> 'COMMITTED' THEN
    RAISE EXCEPTION 'fund disbursement % is already %, and closes once', OLD.id, OLD.status
      USING ERRCODE = 'check_violation';
  END IF;
  IF (NEW.id, NEW.entrance_id, NEW.fund_account_id, NEW.amount_minor, NEW.currency, NEW.purpose, NEW.decision_id,
      NEW.passport_measure, NEW.emergency_justification, NEW.authorised_by, NEW.committed_on, NEW.urgent_reason,
      NEW.emergency_justification_sealed, NEW.urgent_reason_sealed)
     IS DISTINCT FROM
     (OLD.id, OLD.entrance_id, OLD.fund_account_id, OLD.amount_minor, OLD.currency, OLD.purpose, OLD.decision_id,
      OLD.passport_measure, OLD.emergency_justification, OLD.authorised_by, OLD.committed_on, OLD.urgent_reason,
      OLD.emergency_justification_sealed, OLD.urgent_reason_sealed) THEN
    RAISE EXCEPTION 'fund disbursement % stands as signed off, and is not rewritten', OLD.id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;

-- Rule: PM-SEC-004 — neither removed nor emptied
CREATE RULE fund_disbursement_no_delete AS ON DELETE TO money.fund_disbursement DO INSTEAD NOTHING;
REVOKE DELETE ON money.fund_disbursement FROM domuvai_scoped;
CREATE FUNCTION money.signed_records_are_kept() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'money.% is not emptied (PM-SEC-004)', TG_TABLE_NAME;
END $$;
CREATE TRIGGER fund_disbursement_no_truncate BEFORE TRUNCATE ON money.fund_disbursement
  FOR EACH STATEMENT EXECUTE FUNCTION money.signed_records_are_kept();
CREATE TRIGGER fund_handover_signature_no_truncate BEFORE TRUNCATE ON money.fund_handover_signature
  FOR EACH STATEMENT EXECUTE FUNCTION money.signed_records_are_kept();
CREATE TRIGGER charge_note_no_truncate BEFORE TRUNCATE ON money.charge_note
  FOR EACH STATEMENT EXECUTE FUNCTION money.signed_records_are_kept();
