-- MNY-CC — Rule: PM-FEE-012, PM-ORG-006 (catalogue v1.10: the owner's assumption A3, released without legal sign-off —
-- not counsel's answer). A tariff version rests on a passed GA decision (`decision_id`, the rule's protocol_id) or, for a
-- CLOSED_COMPLEX entrance only, on a clause recorded on the registered management contract in force on its first day:
-- the clause reference, the contract record and the hash of its stored copy. Exactly one of the two. Which entrance may
-- take a clause is checked where the version is recorded, through registry's published answer (no cross-schema read).
ALTER TABLE money.tariff_version ALTER COLUMN decision_id DROP NOT NULL;
ALTER TABLE money.tariff_version ADD COLUMN contract_clause_ref text CHECK (btrim(contract_clause_ref) <> '');
ALTER TABLE money.tariff_version ADD COLUMN contract_id uuid;
ALTER TABLE money.tariff_version ADD COLUMN contract_hash text CHECK (contract_hash ~ '^[0-9a-f]{64}$');
ALTER TABLE money.tariff_version ADD CONSTRAINT tariff_version_one_basis CHECK (
  (decision_id IS NOT NULL AND contract_clause_ref IS NULL AND contract_id IS NULL AND contract_hash IS NULL)
  OR (decision_id IS NULL AND contract_clause_ref IS NOT NULL AND contract_id IS NOT NULL AND contract_hash IS NOT NULL)
);
