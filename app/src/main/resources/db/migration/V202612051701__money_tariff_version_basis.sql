-- Rule: PM-FUND-002 — a tariff version keeps the basis it was recorded on: what it was checked against, the fund's floor
-- included, the hash of that basis, and the law and engine versions that read it (ADR-001 amendment). A version recorded
-- before this migration has none; one recorded after has all four, and never some.
ALTER TABLE money.tariff_version ADD COLUMN basis jsonb;
ALTER TABLE money.tariff_version ADD COLUMN basis_hash text CHECK (basis_hash ~ '^[0-9a-f]{64}$');
ALTER TABLE money.tariff_version ADD COLUMN law_version text;
ALTER TABLE money.tariff_version ADD COLUMN engine_version text;
ALTER TABLE money.tariff_version ADD CONSTRAINT tariff_version_basis_whole
  CHECK (num_nulls(basis, basis_hash, law_version, engine_version) IN (0, 4));
