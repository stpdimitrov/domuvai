-- Rule: PM-SYS-006 — a kept deviation carries the basis it was taken on, its hash, and the law and engine versions in
-- force (ADR-001 amendment). Compliance accepts a deviation only from a paperwork precondition (its closed list, in
-- Deviations.kt — product data, kept in one place); the database does not repeat the list. A row kept before this
-- migration has none of the four: either all four are there or none is.
ALTER TABLE compliance.precondition_deviation ADD COLUMN basis text;
ALTER TABLE compliance.precondition_deviation ADD COLUMN basis_hash text CHECK (basis_hash ~ '^[0-9a-f]{64}$');
ALTER TABLE compliance.precondition_deviation ADD COLUMN law_version text;
ALTER TABLE compliance.precondition_deviation ADD COLUMN engine_version text;
ALTER TABLE compliance.precondition_deviation ADD CONSTRAINT precondition_deviation_basis_whole
  CHECK (num_nulls(basis, basis_hash, law_version, engine_version) IN (0, 4));
