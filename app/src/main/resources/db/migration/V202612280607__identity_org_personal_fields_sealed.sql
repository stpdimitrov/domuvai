-- SEC10-12 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). The last personal fields of identity_org are stored only
-- sealed, through the field cipher, under the entrance's own key: who composes a body of an owners' association, and the
-- statutory ground on which a named person refused to serve on the board (it can say they are ill). Nothing looks a row
-- up by either, so no blind index is kept. New writes leave the plaintext columns NULL; a later slice drops them.
ALTER TABLE identity_org.association_body ADD COLUMN composition_sealed bytea;
ALTER TABLE identity_org.association_body ALTER COLUMN composition DROP NOT NULL;
ALTER TABLE identity_org.board_service_refusal ADD COLUMN reason_sealed bytea;
ALTER TABLE identity_org.board_service_refusal ALTER COLUMN reason DROP NOT NULL;

-- each value is held one way, exactly: in plaintext (a row written before this file) or sealed. A sealed value is 33
-- bytes beside the plaintext's UTF-8 (FieldCipher); a ground is padded to 20 characters, so every sealed one is 53 bytes
-- and its length does not say which it is. The ground of a sealed row is the statute's by the application (PM-GOV-009).
ALTER TABLE identity_org.association_body
  ADD CONSTRAINT association_body_composition_one_way CHECK (num_nonnulls(composition, composition_sealed) = 1),
  ADD CONSTRAINT association_body_composition_sealed_length CHECK (octet_length(composition_sealed) BETWEEN 34 AND 16033);
ALTER TABLE identity_org.board_service_refusal
  ADD CONSTRAINT board_service_refusal_reason_one_way CHECK (num_nonnulls(reason, reason_sealed) = 1),
  ADD CONSTRAINT board_service_refusal_reason_sealed_length CHECK (octet_length(reason_sealed) = 53);

-- Rule: PM-SEC-004 — still append-only. The one change a row takes is the one-off sealing of a row written in plaintext
-- (DOMUVAI_SEAL_EXISTING=1), in a SYSTEM scope as the login, never the scoped role: the value replaced by the sealed
-- one, once, everything else as it was. Every other UPDATE, and DELETE and TRUNCATE, stay refused.
CREATE FUNCTION identity_org.association_body_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND app.scope_is_system() THEN
    IF to_jsonb(NEW) - 'composition' - 'composition_sealed' = to_jsonb(OLD) - 'composition' - 'composition_sealed'
       AND OLD.composition IS NOT NULL AND OLD.composition_sealed IS NULL AND NEW.composition IS NULL AND NEW.composition_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'identity_org.association_body: an association agreement is added, and never changed or removed' USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER association_body_kept ON identity_org.association_body;
CREATE TRIGGER association_body_kept BEFORE UPDATE OR DELETE ON identity_org.association_body
  FOR EACH ROW EXECUTE FUNCTION identity_org.association_body_sealed_once();

CREATE FUNCTION identity_org.board_service_refusal_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND app.scope_is_system() THEN
    IF to_jsonb(NEW) - 'reason' - 'reason_sealed' = to_jsonb(OLD) - 'reason' - 'reason_sealed'
       AND OLD.reason IS NOT NULL AND OLD.reason_sealed IS NULL AND NEW.reason IS NULL AND NEW.reason_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'identity_org.board_service_refusal: a refusal is added, and never changed or removed' USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER board_service_refusal_kept ON identity_org.board_service_refusal;
CREATE TRIGGER board_service_refusal_kept BEFORE UPDATE OR DELETE ON identity_org.board_service_refusal
  FOR EACH ROW EXECUTE FUNCTION identity_org.board_service_refusal_sealed_once();
