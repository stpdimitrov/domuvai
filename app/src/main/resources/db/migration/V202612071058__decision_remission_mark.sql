-- DEBT-10b. Rule: PM-DEBT-010 — a decision's remission mark: the units whose debt it remits and, only where the
-- assembly voted one, a ceiling for each in EUR minor units. Entered as an item is closed, or as a paper protocol is
-- recorded. A table of lines, not columns on the decision: a decision may remit several units, each once (a UNIQUE
-- constraint, not code), each ceiling checked alone, and money asks after one unit. A line belongs to a sitting's
-- decision or to a paper decision, never both. No foreign key to the register's unit: registry's tables are not this
-- module's (ADR-003); a unit the entrance does not hold is refused by money as it records the remission. Never changed,
-- never removed: a line is added with its decision, as the rest of either row.
CREATE TABLE assembly.remission_mark (
  id                uuid PRIMARY KEY,
  decision_id       uuid REFERENCES assembly.decision(id),
  paper_decision_id uuid REFERENCES assembly.paper_decision(id),
  unit_id           uuid NOT NULL,
  ceiling_minor     bigint CHECK (ceiling_minor IS NULL OR ceiling_minor > 0),
  CONSTRAINT remission_mark_of_one_decision CHECK (num_nonnulls(decision_id, paper_decision_id) = 1),
  CONSTRAINT remission_mark_unit_once UNIQUE (decision_id, unit_id),
  CONSTRAINT remission_mark_paper_unit_once UNIQUE (paper_decision_id, unit_id)
);

CREATE FUNCTION assembly.remission_mark_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.remission_mark: a line is added with its decision; it is not changed, removed or emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER remission_mark_kept BEFORE UPDATE OR DELETE ON assembly.remission_mark
  FOR EACH ROW EXECUTE FUNCTION assembly.remission_mark_is_kept();
CREATE TRIGGER remission_mark_not_emptied BEFORE TRUNCATE ON assembly.remission_mark
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.remission_mark_is_kept();
