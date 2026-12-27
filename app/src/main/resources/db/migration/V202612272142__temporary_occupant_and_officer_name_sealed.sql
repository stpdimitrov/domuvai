-- SEC10-06 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). A temporary occupant's display name and the name of the
-- officer in a disclosure of the book are personal data the processing register marks; from now on they are stored only
-- sealed, through the field cipher, under the entrance's own key. No look-up or uniqueness reads either by its value, so
-- no blind index is kept. The plaintext columns stay until a later slice drops them: new writes leave them NULL.
ALTER TABLE registry.temporary_occupant ADD COLUMN display_name_sealed bytea;
ALTER TABLE registry.temporary_occupant ALTER COLUMN display_name DROP NOT NULL;
ALTER TABLE registry.book_disclosure ADD COLUMN officer_name_sealed bytea;
ALTER TABLE registry.book_disclosure ALTER COLUMN officer_name DROP NOT NULL;

-- each name is held one way, exactly: in plaintext (a row written before this file) or sealed
ALTER TABLE registry.temporary_occupant
  ADD CONSTRAINT temporary_occupant_display_name_one_way CHECK ((display_name IS NULL) <> (display_name_sealed IS NULL));
ALTER TABLE registry.book_disclosure
  ADD CONSTRAINT book_disclosure_officer_name_one_way CHECK ((officer_name IS NULL) <> (officer_name_sealed IS NULL));

-- Rule: PM-SEC-004 — still append-only. The one change a row takes is the one-off sealing of a row written in plaintext
-- (DOMUVAI_SEAL_EXISTING=1): its name replaced by the sealed value, once, everything else as it was. Any other UPDATE
-- changes nothing, as the rule each trigger replaces did; DELETE and TRUNCATE stay as they were.
DROP RULE temporary_occupant_no_update ON registry.temporary_occupant;
CREATE FUNCTION registry.temporary_occupant_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.id, NEW.entrance_id, NEW.unit_id, NEW.stay_from, NEW.stay_to, NEW.corrects, NEW.entered_by, NEW.entered_at)
       IS NOT DISTINCT FROM
     (OLD.id, OLD.entrance_id, OLD.unit_id, OLD.stay_from, OLD.stay_to, OLD.corrects, OLD.entered_by, OLD.entered_at)
     AND OLD.display_name IS NOT NULL AND OLD.display_name_sealed IS NULL
     AND NEW.display_name IS NULL AND NEW.display_name_sealed IS NOT NULL
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER temporary_occupant_sealed_once BEFORE UPDATE ON registry.temporary_occupant
  FOR EACH ROW EXECUTE FUNCTION registry.temporary_occupant_sealed_once();

DROP RULE book_disclosure_no_update ON registry.book_disclosure;
CREATE FUNCTION registry.book_disclosure_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.id, NEW.entrance_id, NEW.requesting_body, NEW.officer_position, NEW.legal_basis, NEW.request_reference,
      NEW.request_date, NEW.all_units, NEW.disclosed_on, NEW.at, NEW.actor, NEW.login_issuer, NEW.login_subject)
       IS NOT DISTINCT FROM
     (OLD.id, OLD.entrance_id, OLD.requesting_body, OLD.officer_position, OLD.legal_basis, OLD.request_reference,
      OLD.request_date, OLD.all_units, OLD.disclosed_on, OLD.at, OLD.actor, OLD.login_issuer, OLD.login_subject)
     AND OLD.officer_name IS NOT NULL AND OLD.officer_name_sealed IS NULL
     AND NEW.officer_name IS NULL AND NEW.officer_name_sealed IS NOT NULL
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER book_disclosure_sealed_once BEFORE UPDATE ON registry.book_disclosure
  FOR EACH ROW EXECUTE FUNCTION registry.book_disclosure_sealed_once();
