-- INT-SHEET-UNITS (#1322, finding #1320). ADR-012 §7 — a sheet of some units, or of zeros, matches to the cent and proves
-- nothing; the gate opens only on one that also covers the registry's units and bills something.
-- Rule: PM-FEE-014 — what was held against what is stored with the run.
-- Rule: PM-SEC-004 — earlier runs are not rewritten: they were never checked, so they are not covered and open nothing.
ALTER TABLE intake.fee_sheet_reproduction ADD COLUMN covered boolean NOT NULL DEFAULT false;
ALTER TABLE intake.fee_sheet_reproduction ADD COLUMN coverage jsonb;          -- missing, unknown and repeated units, zero total
ALTER TABLE intake.fee_sheet_reproduction ALTER COLUMN covered DROP DEFAULT;  -- a new run states it
ALTER TABLE intake.fee_sheet_reproduction
  ADD CONSTRAINT fee_sheet_reproduction_covered_checked CHECK (NOT covered OR coverage IS NOT NULL);
