-- SEC10-21 — the audited read path for an interaction's evidence (#1369).
-- Rule: PM-AI-007 — the evidence of an interaction is opened for the entrance's manager or board (Policy.MATRIX, READ_INTERACTION_EVIDENCE).
-- Rule: PM-SEC-004 — every read is a row: who read it, in which derived role, which interaction, and when; added, never changed nor removed.
-- Rule: PM-PMC-007 — entrance_id under forced row-level security, as agent.escalation_read.
CREATE TABLE agent.interaction_read (
  id                    uuid PRIMARY KEY,
  interaction_id        uuid NOT NULL,
  entrance_id           uuid NOT NULL,
  read_by_issuer        text NOT NULL CHECK (read_by_issuer ~ '\S'),
  read_by_subject       text NOT NULL CHECK (read_by_subject ~ '\S'),
  role                  text NOT NULL CHECK (role ~ '^[A-Z][A-Z_]*$'),   -- the derived role that carried the read
  read_at               timestamptz NOT NULL,
  -- a read lies in its interaction's entrance: no row can name another entrance's interaction
  CONSTRAINT interaction_read_interaction FOREIGN KEY (interaction_id, entrance_id) REFERENCES agent.interaction (id, entrance_id)
);
CREATE INDEX interaction_read_by_interaction ON agent.interaction_read (interaction_id);
COMMENT ON TABLE agent.interaction_read IS 'Every read of an interaction''s evidence (PM-AI-007, PM-SEC-004); added, never changed.';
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
