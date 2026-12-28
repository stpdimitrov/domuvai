-- SEC10-13 (#1375) — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). A data subject's request reference and what a breach
-- was are free text that may name or describe a person: each is stored only sealed, through the field cipher, under the
-- entrance's own key. Nothing looks a row up by either, so no blind index is kept. New writes leave the plaintext
-- columns NULL; a later slice drops them.
ALTER TABLE policy.subject_request ADD COLUMN reference_sealed bytea;
ALTER TABLE policy.subject_request ALTER COLUMN reference DROP NOT NULL;
ALTER TABLE policy.breach_incident ADD COLUMN description_sealed bytea;
ALTER TABLE policy.breach_incident ALTER COLUMN description DROP NOT NULL;

-- each value is held one way, exactly. A sealed value is 33 bytes beside the plaintext's UTF-8 (FieldCipher), so 34 is
-- the shortest, and a limit of n characters is 4n + 33.
ALTER TABLE policy.subject_request
  ADD CONSTRAINT subject_request_reference_one_way CHECK ((reference IS NULL) <> (reference_sealed IS NULL)),
  ADD CONSTRAINT subject_request_reference_sealed_length CHECK (octet_length(reference_sealed) BETWEEN 34 AND 2033);
ALTER TABLE policy.breach_incident
  ADD CONSTRAINT breach_incident_description_one_way CHECK ((description IS NULL) <> (description_sealed IS NULL)),
  ADD CONSTRAINT breach_incident_description_sealed_length CHECK (octet_length(description_sealed) BETWEEN 34 AND 16033);

-- Rule: PM-SEC-004 — still append-only. The one change a row takes is the one-off sealing of a row written in plaintext
-- (DOMUVAI_SEAL_EXISTING=1): the value replaced by the sealed one, once, everything else as it was. Every other UPDATE,
-- and DELETE, are refused as before; TRUNCATE stays refused.

CREATE FUNCTION policy.subject_request_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF to_jsonb(NEW) - 'reference' - 'reference_sealed' = to_jsonb(OLD) - 'reference' - 'reference_sealed'
       AND OLD.reference IS NOT NULL AND OLD.reference_sealed IS NULL AND NEW.reference IS NULL AND NEW.reference_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'policy.subject_request: an entry is added, and never changed or removed' USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER subject_request_kept ON policy.subject_request;
CREATE TRIGGER subject_request_kept BEFORE UPDATE OR DELETE ON policy.subject_request
  FOR EACH ROW EXECUTE FUNCTION policy.subject_request_sealed_once();

CREATE FUNCTION policy.breach_incident_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF to_jsonb(NEW) - 'description' - 'description_sealed' = to_jsonb(OLD) - 'description' - 'description_sealed'
       AND OLD.description IS NOT NULL AND OLD.description_sealed IS NULL AND NEW.description IS NULL AND NEW.description_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'policy.breach_incident: an entry is added, and never changed or removed' USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER breach_incident_kept ON policy.breach_incident;
CREATE TRIGGER breach_incident_kept BEFORE UPDATE OR DELETE ON policy.breach_incident
  FOR EACH ROW EXECUTE FUNCTION policy.breach_incident_sealed_once();
