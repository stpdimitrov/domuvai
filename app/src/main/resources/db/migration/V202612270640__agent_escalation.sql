-- AI-08 — the route to the human manager (ADR-016 §2.10) and its count (§2.8).
-- Rule: PM-AI-011 ⚠ — the asker hands one of their own interactions to the entrance's manager: one row per interaction,
--                     however often it is asked (TODO(legal): PM-AI-011 — the rule's source and the disclosure's form).
-- Rule: PM-AI-014 — the escalation rate is derived from these rows beside agent.interaction, never a kept counter.
-- Rule: PM-SEC-004 — added, never changed nor removed; every read of the manager's list is a row of escalation_read.
-- Rule: PM-PMC-007 — entrance_id under forced row-level security, as agent.interaction_release.
-- an escalation lies in its interaction's entrance: the key carries both, so no row can name another entrance's interaction
ALTER TABLE agent.interaction ADD CONSTRAINT interaction_in_entrance UNIQUE (id, entrance_id);

CREATE TABLE agent.escalation (
  id                    uuid PRIMARY KEY,
  interaction_id        uuid NOT NULL,
  entrance_id           uuid NOT NULL,
  escalated_by_issuer   text NOT NULL CHECK (escalated_by_issuer ~ '\S'),
  escalated_by_subject  text NOT NULL CHECK (escalated_by_subject ~ '\S'),
  created_at            timestamptz NOT NULL,
  CONSTRAINT escalation_once UNIQUE (interaction_id),
  CONSTRAINT escalation_interaction FOREIGN KEY (interaction_id, entrance_id) REFERENCES agent.interaction (id, entrance_id)
);
COMMENT ON TABLE agent.escalation IS 'An agent interaction its asker handed to the entrance''s manager (PM-AI-011); added, never changed.';
CREATE TRIGGER escalation_kept BEFORE UPDATE OR DELETE ON agent.escalation
  FOR EACH ROW EXECUTE FUNCTION agent.interaction_is_kept();
CREATE TRIGGER escalation_not_emptied BEFORE TRUNCATE ON agent.escalation
  FOR EACH STATEMENT EXECUTE FUNCTION agent.interaction_is_kept();

-- Rule: PM-SEC-004 — who read the entrance's escalations, when, and which rows they were shown.
CREATE TABLE agent.escalation_read (
  id                    uuid PRIMARY KEY,
  entrance_id           uuid NOT NULL,
  read_by_issuer        text NOT NULL CHECK (read_by_issuer ~ '\S'),
  read_by_subject       text NOT NULL CHECK (read_by_subject ~ '\S'),
  role                  text NOT NULL CHECK (role ~ '^[A-Z][A-Z_]*$'),   -- the derived role that carried the read
  escalations           json NOT NULL CHECK (json_typeof(escalations) = 'array'),
  read_at               timestamptz NOT NULL
);
COMMENT ON TABLE agent.escalation_read IS 'Every read of an entrance''s escalations (PM-SEC-004); added, never changed.';
CREATE TRIGGER escalation_read_kept BEFORE UPDATE OR DELETE ON agent.escalation_read
  FOR EACH ROW EXECUTE FUNCTION agent.interaction_is_kept();
CREATE TRIGGER escalation_read_not_emptied BEFORE TRUNCATE ON agent.escalation_read
  FOR EACH STATEMENT EXECUTE FUNCTION agent.interaction_is_kept();

GRANT SELECT, INSERT ON agent.escalation, agent.escalation_read TO domuvai_agent;
GRANT USAGE ON SCHEMA agent TO domuvai_scoped;
GRANT SELECT ON agent.escalation, agent.escalation_read TO domuvai_scoped;

ALTER TABLE agent.escalation ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.escalation FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.escalation
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1);
ALTER TABLE agent.escalation_read ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.escalation_read FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.escalation_read
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1);
