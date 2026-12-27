-- SEC10-04 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). A party's current contact document (its phone and e-mail as
-- they now stand) is personal data the processing register marks; from now on it is stored only sealed, through the
-- field cipher, under the key of the party's own entrance. The plaintext column stays until a later slice drops it:
-- new writes leave it NULL, and a party registered from now on starts with no document at all, not an empty one.
-- No look-up reads a party by its contact, so no blind index is kept here.
ALTER TABLE registry.party
  ADD COLUMN contact_sealed bytea;

ALTER TABLE registry.party
  ALTER COLUMN contact DROP NOT NULL,
  ALTER COLUMN contact DROP DEFAULT;

-- the document is held one way: in plaintext (a row written before this file) or sealed, never both; and a sealed one
-- belongs to an entrance, whose key alone opens it
ALTER TABLE registry.party
  ADD CONSTRAINT party_contact_one_way CHECK (contact IS NULL OR contact_sealed IS NULL),
  ADD CONSTRAINT party_contact_sealed_of_an_entrance CHECK (contact_sealed IS NULL OR entrance_id IS NOT NULL);
