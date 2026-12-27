-- SEC10-03 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). A party's phone and e-mail as entered are personal data the
-- processing register marks; from now on they are stored only sealed, through the field cipher, under the entrance's
-- own key. A sealed value is opaque bytes: the plaintext columns' format checks stay on the plaintext, which new rows
-- leave NULL. No look-up reads a contact by its value, so no blind index is kept here.
ALTER TABLE registry.party_contact_entry
  ADD COLUMN phone_sealed bytea,
  ADD COLUMN email_sealed bytea;

-- a value is held one way: in plaintext (a row written before this file) or sealed, never both
ALTER TABLE registry.party_contact_entry
  ADD CONSTRAINT party_contact_entry_phone_one_way CHECK (phone IS NULL OR phone_sealed IS NULL),
  ADD CONSTRAINT party_contact_entry_email_one_way CHECK (email IS NULL OR email_sealed IS NULL);

-- Rule: PM-SEC-004 — still append-only. The one change an entry takes is the one-off sealing of a row written in
-- plaintext (DOMUVAI_SEAL_EXISTING=1): its plaintext replaced by the sealed value, once, everything else as it was.
-- Any other UPDATE changes nothing, as the rule this trigger replaces did; DELETE and TRUNCATE stay as they were.
DROP RULE party_contact_entry_no_update ON registry.party_contact_entry;
CREATE FUNCTION registry.party_contact_entry_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.id, NEW.entrance_id, NEW.party_id, NEW.entered_by, NEW.entered_at) IS NOT DISTINCT FROM
       (OLD.id, OLD.entrance_id, OLD.party_id, OLD.entered_by, OLD.entered_at)
     AND OLD.phone_sealed IS NULL AND OLD.email_sealed IS NULL
     AND (OLD.phone IS NOT NULL OR OLD.email IS NOT NULL)
     AND NEW.phone IS NULL AND NEW.email IS NULL
     AND (OLD.phone IS NULL) = (NEW.phone_sealed IS NULL)
     AND (OLD.email IS NULL) = (NEW.email_sealed IS NULL)
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER party_contact_entry_sealed_once BEFORE UPDATE ON registry.party_contact_entry
  FOR EACH ROW EXECUTE FUNCTION registry.party_contact_entry_sealed_once();
