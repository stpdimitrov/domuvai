-- SEC10-21 — the audited read path for an interaction's evidence (#1369).
-- Rule: PM-AI-007 — the evidence of an interaction is opened for the entrance's manager or board (Policy.MATRIX, READ_INTERACTION_EVIDENCE).
-- Rule: PM-SEC-004 — every attempt is a row, as assembly.minutes_read keeps one: who asked (the login), which interaction of
--                    which entrance, when, and how it was decided — SERVED in the derived role that carried it, or REFUSED
--                    citing its rule. The interaction is what was asked: a refused reader may ask under any id, so it is no
--                    reference. Added, never changed nor removed.
-- Rule: PM-PMC-007 — entrance_id under forced row-level security, as agent.escalation_read.
CREATE TABLE agent.interaction_read (
  id                    uuid PRIMARY KEY,
  interaction_id        uuid NOT NULL,
  entrance_id           uuid NOT NULL,
  read_by_issuer        text NOT NULL CHECK (read_by_issuer ~ '\S'),
  read_by_subject       text NOT NULL CHECK (read_by_subject ~ '\S'),
  outcome               text NOT NULL CHECK (outcome IN ('SERVED', 'REFUSED')),
  role                  text CHECK (role ~ '^[A-Z][A-Z_]*$'),   -- the derived role that carried a served read
  rule_id               text NOT NULL CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),   -- the rule that decided it
  read_at               timestamptz NOT NULL,
  CONSTRAINT interaction_read_served_names_its_role CHECK ((outcome = 'SERVED') = (role IS NOT NULL))
);
CREATE INDEX interaction_read_by_interaction ON agent.interaction_read (interaction_id);
COMMENT ON TABLE agent.interaction_read IS 'Every attempt to read an interaction''s evidence, served or refused (PM-AI-007, PM-SEC-004); added, never changed.';
CREATE TRIGGER interaction_read_kept BEFORE UPDATE OR DELETE ON agent.interaction_read
  FOR EACH ROW EXECUTE FUNCTION agent.interaction_is_kept();
CREATE TRIGGER interaction_read_not_emptied BEFORE TRUNCATE ON agent.interaction_read
  FOR EACH STATEMENT EXECUTE FUNCTION agent.interaction_is_kept();

GRANT SELECT, INSERT ON agent.interaction_read TO domuvai_agent;
GRANT SELECT ON agent.interaction_read TO domuvai_scoped;

ALTER TABLE agent.interaction_read ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.interaction_read FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.interaction_read
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1);
