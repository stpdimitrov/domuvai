-- GA-20c. Rules: PM-GOV-010, PM-PMC-004 — a paper decision's delegation mark: the ideal parts in favour of delegating the
-- executive powers to a professional manager, in percent of all of them, as the protocol states them (an exact decimal,
-- ADR-006), and the law's PM_DELEGATION majority they met on the protocol's date. A mark that falls short is refused
-- before anything is stored, so a kept mark always names its majority. Nullable, as most paper decisions delegate
-- nothing and those stored before it was asked carry none; never edited, as the rest of the row.
ALTER TABLE assembly.paper_decision ADD COLUMN delegation_for_parts numeric;
ALTER TABLE assembly.paper_decision ADD COLUMN delegation_majority_rule_id text;
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_delegation
  CHECK ((delegation_for_parts IS NULL) = (delegation_majority_rule_id IS NULL)
     AND (delegation_for_parts IS NULL OR (delegation_for_parts > 0 AND delegation_for_parts <= 100)));
