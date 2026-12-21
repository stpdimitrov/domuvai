-- BUILD-02 (#912) — Rule: PM-SYS-010, PM-FUND-002. A tariff version keeps the basis it was recorded on and the law and
-- engine versions that read it (ADR-001 amendment). V202612051701 let a version have all four or none, so that versions
-- recorded before it keep their rows; but "none" stayed open to every version written since. Every row written from
-- now on carries all four; the rows from before keep theirs (NOT VALID) — the form petition_unlock's basis took.
ALTER TABLE money.tariff_version ADD CONSTRAINT tariff_version_keeps_its_basis
  CHECK (basis IS NOT NULL AND basis_hash IS NOT NULL AND law_version IS NOT NULL AND engine_version IS NOT NULL) NOT VALID;
