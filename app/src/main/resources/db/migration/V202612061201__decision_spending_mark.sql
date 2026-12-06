-- FUND-06a. Rules: PM-FUND-006, PM-FUND-007 — a decision's fund spending mark: what fund monies it lets be spent on
-- (WORKS under чл. 48–49 and equipment, a PASSPORT_MEASURE, or another GA_PURPOSE) and, only where the assembly voted
-- one, a ceiling in EUR minor units (the owner on #539, 2026-12-05: a ceiling is optional, never required). Entered as
-- an item is closed, or as a paper protocol is recorded; nullable, as most decisions spend no fund money and those
-- stored before it was asked carry none; never edited, as the rest of either row.
ALTER TABLE assembly.decision ADD COLUMN spending_purpose text;
ALTER TABLE assembly.decision ADD COLUMN spending_ceiling_minor bigint;
ALTER TABLE assembly.decision ADD CONSTRAINT decision_spending_purpose
  CHECK (spending_purpose IN ('WORKS', 'PASSPORT_MEASURE', 'GA_PURPOSE'));
ALTER TABLE assembly.decision ADD CONSTRAINT decision_spending_ceiling
  CHECK (spending_ceiling_minor IS NULL OR (spending_purpose IS NOT NULL AND spending_ceiling_minor > 0));

ALTER TABLE assembly.paper_decision ADD COLUMN spending_purpose text;
ALTER TABLE assembly.paper_decision ADD COLUMN spending_ceiling_minor bigint;
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_spending_purpose
  CHECK (spending_purpose IN ('WORKS', 'PASSPORT_MEASURE', 'GA_PURPOSE'));
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_spending_ceiling
  CHECK (spending_ceiling_minor IS NULL OR (spending_purpose IS NOT NULL AND spending_ceiling_minor > 0));
