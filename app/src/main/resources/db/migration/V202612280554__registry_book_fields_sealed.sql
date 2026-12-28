-- SEC10-15 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). The last registry columns holding personal data are stored only
-- sealed, through the field cipher, under the entrance's own key: an animal's veterinary passport number, the notary deed
-- of a management contract, the agreed owner–user terms, the reason of an answer to a declaration. Nothing looks a row up
-- by any of them, so no blind index is kept. New writes leave the plaintext columns NULL; a later slice drops them.
ALTER TABLE registry.animal ADD COLUMN vet_passport_no_sealed bytea;
ALTER TABLE registry.management_contract ADD COLUMN notary_deed_sealed bytea;
ALTER TABLE registry.management_contract ALTER COLUMN notary_deed DROP NOT NULL;
ALTER TABLE registry.owner_user_rights ADD COLUMN terms_sealed bytea;
ALTER TABLE registry.owner_user_rights ALTER COLUMN terms DROP NOT NULL;
ALTER TABLE registry.book_declaration_decision ADD COLUMN reason_sealed bytea;
ALTER TABLE registry.book_declaration_decision ALTER COLUMN reason DROP NOT NULL;

-- each value is held one way, exactly: in plaintext (a row written before this file) or sealed. An animal may have no
-- passport number at all, and its number may be cleared (PM-BOOK-010), so there the rule is at most one. A sealed value
-- is 33 bytes beside the plaintext's UTF-8 (FieldCipher), so a non-empty one is 34 or more, and n characters at most 4n + 33.
ALTER TABLE registry.animal
  ADD CONSTRAINT animal_vet_passport_one_way CHECK (num_nonnulls(vet_passport_no, vet_passport_no_sealed) <= 1),
  ADD CONSTRAINT animal_vet_passport_sealed_length CHECK (octet_length(vet_passport_no_sealed) >= 33);
ALTER TABLE registry.management_contract
  ADD CONSTRAINT management_contract_deed_one_way CHECK ((notary_deed IS NULL) <> (notary_deed_sealed IS NULL)),
  ADD CONSTRAINT management_contract_deed_sealed_length CHECK (octet_length(notary_deed_sealed) >= 34);
ALTER TABLE registry.owner_user_rights
  ADD CONSTRAINT owner_user_rights_terms_one_way CHECK ((terms IS NULL) <> (terms_sealed IS NULL)),
  ADD CONSTRAINT owner_user_rights_terms_sealed_length CHECK (octet_length(terms_sealed) BETWEEN 34 AND 2033);
ALTER TABLE registry.book_declaration_decision
  ADD CONSTRAINT book_declaration_decision_reason_one_way CHECK ((reason IS NULL) <> (reason_sealed IS NULL)),
  ADD CONSTRAINT book_declaration_decision_reason_sealed_length CHECK (octet_length(reason_sealed) BETWEEN 34 AND 2033);

-- Rule: PM-SEC-004 — the three records stay append-only. The one change a row takes is the one-off sealing of a row written
-- in plaintext (DOMUVAI_SEAL_EXISTING=1), in the SYSTEM scope: the value replaced by the sealed one, once, everything else
-- as it was. Any other UPDATE changes nothing, as the rule each trigger replaces did; DELETE and TRUNCATE stay as they were.
CREATE FUNCTION registry.book_record_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  plain  text := TG_ARGV[0];
  sealed text := TG_ARGV[0] || '_sealed';
BEGIN
  IF app.scope_is_system()
     AND to_jsonb(NEW) - plain - sealed = to_jsonb(OLD) - plain - sealed
     AND to_jsonb(OLD) ->> plain IS NOT NULL AND to_jsonb(OLD) ->> sealed IS NULL
     AND to_jsonb(NEW) ->> plain IS NULL AND to_jsonb(NEW) ->> sealed IS NOT NULL
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;

DROP RULE management_contract_no_update ON registry.management_contract;
CREATE TRIGGER management_contract_sealed_once BEFORE UPDATE ON registry.management_contract
  FOR EACH ROW EXECUTE FUNCTION registry.book_record_sealed_once('notary_deed');
DROP RULE owner_user_rights_no_update ON registry.owner_user_rights;
CREATE TRIGGER owner_user_rights_sealed_once BEFORE UPDATE ON registry.owner_user_rights
  FOR EACH ROW EXECUTE FUNCTION registry.book_record_sealed_once('terms');
DROP RULE book_declaration_decision_no_update ON registry.book_declaration_decision;
CREATE TRIGGER book_declaration_decision_sealed_once BEFORE UPDATE ON registry.book_declaration_decision
  FOR EACH ROW EXECUTE FUNCTION registry.book_record_sealed_once('reason');

-- no request path changes these three: the scoped role of a request no longer holds UPDATE on them
REVOKE UPDATE ON registry.management_contract, registry.owner_user_rights, registry.book_declaration_decision FROM domuvai_scoped;
