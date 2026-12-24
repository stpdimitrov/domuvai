-- ASM-152 (#1035): the item type a paper decision states (PM-FEE-002, PM-FEE-003, PM-VOTE-004), the ideal parts in favour
-- where it states them, and the law's majority row in force on the protocol's date. No backfill: a record made before
-- states none, and stays unknown.
ALTER TABLE assembly.paper_decision ADD COLUMN item_type text;
ALTER TABLE assembly.paper_decision ADD COLUMN item_for_parts numeric;
ALTER TABLE assembly.paper_decision ADD COLUMN item_majority_rule_id text;
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_item CHECK (
  (item_type IS NULL) = (item_majority_rule_id IS NULL)
  AND (item_for_parts IS NULL OR (item_type IS NOT NULL AND item_for_parts > 0 AND item_for_parts <= 100)));
