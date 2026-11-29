-- TALLY-03 — an unlock keeps what was weighed (Rule: PM-GA-003): the holdings counted, and which units counted whole though
-- their owners' stored shares round short of them. An unlock stored before this one keeps its row as it was, with none.
ALTER TABLE assembly.petition_unlock ADD COLUMN basis text;
ALTER TABLE assembly.petition_unlock ADD COLUMN basis_hash text;
ALTER TABLE assembly.petition_unlock ADD CONSTRAINT petition_unlock_keeps_its_basis
  CHECK (basis ~ '\S' AND basis_hash ~ '^[0-9a-f]{64}$' AND basis IS NOT NULL AND basis_hash IS NOT NULL) NOT VALID;
