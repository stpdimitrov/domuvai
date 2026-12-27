-- SEC10-05 — Rule: PM-SEC-010, PM-SEC-005, PM-BOOK-011 (ADR-017 §2.3). A party's name and its identity number (ЕГН, ЛНЧ,
-- БУЛСТАТ, passport) are personal data the processing register marks; from now on they are stored only sealed, through
-- the field cipher, under the key of the party's own entrance. An identity number is found by its blind index — a keyed
-- hash under a per-entrance key, over the number trimmed, upper-cased and bound to its kind — never by its plaintext.
-- The plaintext columns stay until a later slice drops them: new writes leave them NULL.
ALTER TABLE registry.party
  ADD COLUMN full_name_sealed bytea,
  ADD COLUMN id_value_sealed bytea,
  ADD COLUMN id_value_index bytea;

ALTER TABLE registry.party
  ALTER COLUMN full_name DROP NOT NULL;

-- the name is held one way, exactly: in plaintext (a row written before this file) or sealed; the number at most one
-- way, its index beside the sealed one; and anything sealed belongs to an entrance, whose key alone opens it
ALTER TABLE registry.party
  ADD CONSTRAINT party_full_name_one_way CHECK ((full_name IS NULL) <> (full_name_sealed IS NULL)),
  ADD CONSTRAINT party_id_value_one_way CHECK (id_value IS NULL OR id_value_sealed IS NULL),
  ADD CONSTRAINT party_id_value_indexed CHECK ((id_value_sealed IS NULL) = (id_value_index IS NULL)),
  ADD CONSTRAINT party_identity_sealed_of_an_entrance CHECK ((full_name_sealed IS NULL AND id_value_sealed IS NULL) OR entrance_id IS NOT NULL);

-- the look-up by identity number, within one entrance
CREATE INDEX party_id_value_index_idx ON registry.party (entrance_id, id_value_index) WHERE id_value_index IS NOT NULL;
