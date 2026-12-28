-- SEC10-19 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3; #1383). Two registry free-text columns SEC10-15 left are stored only
-- sealed, through the field cipher, under the entrance's own key: the purpose of an access to the book, which a reader types
-- and which may name a person, and an owner–user entry's document reference (a notarial deed's number, which names the
-- notary). Nothing looks a row up by either, so no blind index is kept. management_contract.entry_reference stays plaintext:
-- the Registry Agency's number of an entry names no person. New writes leave the plaintext columns NULL.
ALTER TABLE registry.book_access ADD COLUMN purpose_sealed bytea;
ALTER TABLE registry.book_access ALTER COLUMN purpose DROP NOT NULL;
ALTER TABLE registry.owner_user_rights ADD COLUMN document_ref_sealed bytea;

-- a purpose is held one way, exactly; an entry may name no document, so there the rule is at most one. A sealed value is
-- 33 bytes beside the plaintext's UTF-8 (FieldCipher): a non-empty one is 34 or more, and 500 characters at most 2033.
-- That a purpose is not blank, and its length, a sealed value cannot show: the application holds both.
ALTER TABLE registry.book_access
  ADD CONSTRAINT book_access_purpose_one_way CHECK ((purpose IS NULL) <> (purpose_sealed IS NULL)),
  ADD CONSTRAINT book_access_purpose_sealed_length CHECK (octet_length(purpose_sealed) BETWEEN 34 AND 2033);
ALTER TABLE registry.owner_user_rights
  ADD CONSTRAINT owner_user_rights_document_ref_one_way CHECK (num_nonnulls(document_ref, document_ref_sealed) <= 1),
  ADD CONSTRAINT owner_user_rights_document_ref_sealed_length CHECK (octet_length(document_ref_sealed) BETWEEN 34 AND 2033);

-- Rule: PM-SEC-004 — the records stay append-only. The one change a row takes is the sealing of one of the columns its
-- trigger names, written in plaintext: in the SYSTEM scope, once, everything else as it was. As V202612280554 made it,
-- now for a table with more than one such column. Any other UPDATE changes nothing.
CREATE OR REPLACE FUNCTION registry.book_record_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  plain  text;
  sealed text;
BEGIN
  IF NOT app.scope_is_system() THEN
    RETURN NULL;
  END IF;
  FOREACH plain IN ARRAY TG_ARGV LOOP
    sealed := plain || '_sealed';
    IF to_jsonb(NEW) - plain - sealed = to_jsonb(OLD) - plain - sealed
       AND to_jsonb(OLD) ->> plain IS NOT NULL AND to_jsonb(OLD) ->> sealed IS NULL
       AND to_jsonb(NEW) ->> plain IS NULL AND to_jsonb(NEW) ->> sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END LOOP;
  RETURN NULL;
END $$;

DROP TRIGGER owner_user_rights_sealed_once ON registry.owner_user_rights;
CREATE TRIGGER owner_user_rights_sealed_once BEFORE UPDATE ON registry.owner_user_rights
  FOR EACH ROW EXECUTE FUNCTION registry.book_record_sealed_once('terms', 'document_ref');
DROP RULE book_access_no_update ON registry.book_access;
CREATE TRIGGER book_access_sealed_once BEFORE UPDATE ON registry.book_access
  FOR EACH ROW EXECUTE FUNCTION registry.book_record_sealed_once('purpose');

-- no request path changes the log: the scoped role of a request no longer holds UPDATE on it
REVOKE UPDATE ON registry.book_access FROM domuvai_scoped;
