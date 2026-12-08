-- VOTE-09a. Rule: PM-VOTE-009 — the general assembly MAY authorise the management board to decide urgent repairs and
-- non-deferrable expenses without a further meeting. A decision's standing authorisation: its cap in EUR minor units,
-- required and more than nothing (PM-FEE-016) — the assembly's number, not the law's — and, only where the assembly set
-- one, the last day it is valid. Entered as an item is closed, or as a paper protocol is recorded. At most one per
-- decision, of a sitting's decision or of a paper decision, never both. Never changed, never removed.
CREATE TABLE assembly.standing_authorisation (
  id                uuid PRIMARY KEY,
  decision_id       uuid UNIQUE REFERENCES assembly.decision(id),
  paper_decision_id uuid UNIQUE REFERENCES assembly.paper_decision(id),
  cap_minor         bigint NOT NULL CHECK (cap_minor > 0),
  valid_until       date,
  CONSTRAINT standing_authorisation_of_one_decision CHECK (num_nonnulls(decision_id, paper_decision_id) = 1)
);

CREATE FUNCTION assembly.standing_authorisation_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.standing_authorisation: entered with its decision; it is not changed, removed or emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER standing_authorisation_kept BEFORE UPDATE OR DELETE ON assembly.standing_authorisation
  FOR EACH ROW EXECUTE FUNCTION assembly.standing_authorisation_is_kept();
CREATE TRIGGER standing_authorisation_not_emptied BEFORE TRUNCATE ON assembly.standing_authorisation
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.standing_authorisation_is_kept();
