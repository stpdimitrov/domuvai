-- REG-RETAIN2 — Rule: PM-BOOK-010. The book's retention pass also anonymises a temporary occupant's name and a former
-- resident's contacts once their window has passed. Both tables are append-only (PM-SEC-004): the one change each now
-- takes besides the one-off sealing is the retention's — every identifying column set to NULL and the day stamped in
-- anonymised_on, once, everything else as it was. Any other UPDATE still changes nothing; DELETE and TRUNCATE stay as
-- they were.

ALTER TABLE registry.temporary_occupant ADD COLUMN anonymised_on date;

-- a name is held one way (plaintext or sealed) until it is anonymised, and then not at all
ALTER TABLE registry.temporary_occupant DROP CONSTRAINT temporary_occupant_display_name_one_way;
ALTER TABLE registry.temporary_occupant
  ADD CONSTRAINT temporary_occupant_display_name_one_way CHECK (
    CASE WHEN anonymised_on IS NULL THEN (display_name IS NULL) <> (display_name_sealed IS NULL)
         ELSE display_name IS NULL AND display_name_sealed IS NULL END
  );

CREATE OR REPLACE FUNCTION registry.temporary_occupant_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.id, NEW.entrance_id, NEW.unit_id, NEW.stay_from, NEW.stay_to, NEW.corrects, NEW.entered_by, NEW.entered_at)
       IS DISTINCT FROM
     (OLD.id, OLD.entrance_id, OLD.unit_id, OLD.stay_from, OLD.stay_to, OLD.corrects, OLD.entered_by, OLD.entered_at)
  THEN
    RETURN NULL;
  END IF;
  -- the one-off sealing of a row written in plaintext
  IF OLD.anonymised_on IS NULL AND NEW.anonymised_on IS NULL
     AND OLD.display_name IS NOT NULL AND OLD.display_name_sealed IS NULL
     AND NEW.display_name IS NULL AND NEW.display_name_sealed IS NOT NULL
  THEN
    RETURN NEW;
  END IF;
  -- Rule: PM-BOOK-010 — the retention: the name gone, the day stamped, once
  IF OLD.anonymised_on IS NULL AND NEW.anonymised_on IS NOT NULL
     AND NEW.display_name IS NULL AND NEW.display_name_sealed IS NULL
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;

ALTER TABLE registry.party_contact_entry ADD COLUMN anonymised_on date;
ALTER TABLE registry.party_contact_entry
  ADD CONSTRAINT party_contact_entry_anonymised_holds_nothing CHECK (
    anonymised_on IS NULL OR (phone IS NULL AND email IS NULL AND phone_sealed IS NULL AND email_sealed IS NULL)
  );

CREATE OR REPLACE FUNCTION registry.party_contact_entry_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.id, NEW.entrance_id, NEW.party_id, NEW.entered_by, NEW.entered_at) IS DISTINCT FROM
       (OLD.id, OLD.entrance_id, OLD.party_id, OLD.entered_by, OLD.entered_at)
  THEN
    RETURN NULL;
  END IF;
  -- the one-off sealing of a row written in plaintext
  IF OLD.anonymised_on IS NULL AND NEW.anonymised_on IS NULL
     AND OLD.phone_sealed IS NULL AND OLD.email_sealed IS NULL
     AND (OLD.phone IS NOT NULL OR OLD.email IS NOT NULL)
     AND NEW.phone IS NULL AND NEW.email IS NULL
     AND (OLD.phone IS NULL) = (NEW.phone_sealed IS NULL)
     AND (OLD.email IS NULL) = (NEW.email_sealed IS NULL)
  THEN
    RETURN NEW;
  END IF;
  -- Rule: PM-BOOK-010 — the retention: the contacts gone, the day stamped, once
  IF OLD.anonymised_on IS NULL AND NEW.anonymised_on IS NOT NULL
     AND NEW.phone IS NULL AND NEW.email IS NULL AND NEW.phone_sealed IS NULL AND NEW.email_sealed IS NULL
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;

-- Rule: PM-SEC-004 — each retention pass, one row per field group: how many records it anonymised. Counts only, no
-- personal data; who ran it is in registry.book_access (kind RETENTION). Append-only: an UPDATE or a DELETE changes
-- nothing, a TRUNCATE is refused.
CREATE TABLE registry.book_retention_pass (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  applied_on   date NOT NULL,
  field_group  text NOT NULL CHECK (field_group IN ('HOUSEHOLD', 'ANIMAL', 'TEMPORARY_OCCUPANT', 'CONTACT')),
  anonymised   integer NOT NULL CHECK (anonymised >= 0),
  at           timestamptz NOT NULL
);
CREATE INDEX book_retention_pass_entrance ON registry.book_retention_pass (entrance_id, at);

-- Under the one registry policy (V202612210916): a pass is seen and written only in its entrance's scope or SYSTEM's.
ALTER TABLE registry.book_retention_pass ENABLE ROW LEVEL SECURITY;
ALTER TABLE registry.book_retention_pass FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON registry.book_retention_pass
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());

CREATE RULE book_retention_pass_no_update AS ON UPDATE TO registry.book_retention_pass DO INSTEAD NOTHING;
CREATE RULE book_retention_pass_no_delete AS ON DELETE TO registry.book_retention_pass DO INSTEAD NOTHING;
CREATE FUNCTION registry.book_retention_pass_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the book''s retention passes are not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER book_retention_pass_no_truncate BEFORE TRUNCATE ON registry.book_retention_pass
  FOR EACH STATEMENT EXECUTE FUNCTION registry.book_retention_pass_kept();
