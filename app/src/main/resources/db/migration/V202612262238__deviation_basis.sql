-- Rule: PM-SYS-006 — a kept deviation carries the basis it was taken on, its hash, and the law and engine versions in
-- force (ADR-001 amendment). Compliance accepts a deviation only from a paperwork precondition (its closed list, in
-- Deviations.kt — product data, kept in one place); the database does not repeat the list. A row kept before this
-- migration keeps its absence (NOT VALID); every row written since carries all four.
ALTER TABLE compliance.precondition_deviation ADD COLUMN basis text;
ALTER TABLE compliance.precondition_deviation ADD COLUMN basis_hash text CHECK (basis_hash ~ '^[0-9a-f]{64}$');
ALTER TABLE compliance.precondition_deviation ADD COLUMN law_version text;
ALTER TABLE compliance.precondition_deviation ADD COLUMN engine_version text;
ALTER TABLE compliance.precondition_deviation ADD CONSTRAINT precondition_deviation_stamped
  CHECK (basis IS NOT NULL AND basis_hash IS NOT NULL AND law_version IS NOT NULL AND engine_version IS NOT NULL) NOT VALID;
