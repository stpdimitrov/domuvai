-- AGT-ESC-NOTICE (#1308). Rule: PM-AI-011 — "Residents MUST be told they are interacting with an automated assistant and
-- MUST have a route to the human manager." The route reaches the manager: an in-app notice of each escalation, and the
-- manager's or board's marks on it (TODO(legal): PM-AI-011 — the rule's source and the form are unconfirmed).
-- Rule: PM-SEC-004 — all added, never changed nor removed. Rule: PM-PMC-007 — entrance_id under forced row-level security.

-- the notice names the escalation and its time only: no question, no person (PM-SEC-010)
CREATE TABLE compliance.escalation_notice (
  id                    uuid PRIMARY KEY,
  escalation_id         uuid NOT NULL,                       -- the agent's row; another module's, so no foreign key (ADR-003)
  entrance_id           uuid NOT NULL REFERENCES registry.entrance(id),
  escalated_at          timestamptz NOT NULL,
  basis                 text NOT NULL,
  basis_hash            text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version           text NOT NULL,
  engine_version        text NOT NULL,
  created_at            timestamptz NOT NULL,
  CONSTRAINT escalation_notice_once UNIQUE (escalation_id, entrance_id)
);
COMMENT ON TABLE compliance.escalation_notice IS 'The in-app notice that an interaction was handed to the entrance''s manager (PM-AI-011); added, never changed.';

CREATE FUNCTION compliance.escalation_notice_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'an escalation notice is a record: added, never changed nor removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER escalation_notice_kept BEFORE UPDATE OR DELETE ON compliance.escalation_notice
  FOR EACH ROW EXECUTE FUNCTION compliance.escalation_notice_is_kept();
CREATE TRIGGER escalation_notice_not_emptied BEFORE TRUNCATE ON compliance.escalation_notice
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.escalation_notice_is_kept();
GRANT SELECT, INSERT ON compliance.escalation_notice TO domuvai_scoped;
REVOKE UPDATE, DELETE ON compliance.escalation_notice FROM domuvai_scoped;
ALTER TABLE compliance.escalation_notice ENABLE ROW LEVEL SECURITY;
ALTER TABLE compliance.escalation_notice FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON compliance.escalation_notice
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());

ALTER TABLE agent.escalation ADD CONSTRAINT escalation_in_entrance UNIQUE (id, entrance_id);

CREATE TABLE agent.escalation_mark (
  id                    uuid PRIMARY KEY,
  escalation_id         uuid NOT NULL,
  entrance_id           uuid NOT NULL,
  kind                  text NOT NULL CHECK (kind IN ('READ', 'CLOSED')),
  by_issuer             text NOT NULL CHECK (by_issuer ~ '\S'),
  by_subject            text NOT NULL CHECK (by_subject ~ '\S'),
  role                  text NOT NULL CHECK (role ~ '^[A-Z][A-Z_]*$'),   -- the derived role that carried the mark
  reason_sealed         bytea,                               -- why it was closed, sealed (PM-SEC-010)
  marked_at             timestamptz NOT NULL,
  CONSTRAINT escalation_mark_reason CHECK ((kind = 'CLOSED') = (reason_sealed IS NOT NULL)),
  CONSTRAINT escalation_mark_escalation FOREIGN KEY (escalation_id, entrance_id) REFERENCES agent.escalation (id, entrance_id)
);
CREATE UNIQUE INDEX escalation_read_mark_once ON agent.escalation_mark (escalation_id, by_issuer, by_subject) WHERE kind = 'READ';
CREATE UNIQUE INDEX escalation_closed_once ON agent.escalation_mark (escalation_id) WHERE kind = 'CLOSED';
COMMENT ON TABLE agent.escalation_mark IS 'An escalation marked read or closed by the manager or board (PM-AI-011); added, never changed.';
CREATE TRIGGER escalation_mark_kept BEFORE UPDATE OR DELETE ON agent.escalation_mark
  FOR EACH ROW EXECUTE FUNCTION agent.interaction_is_kept();
CREATE TRIGGER escalation_mark_not_emptied BEFORE TRUNCATE ON agent.escalation_mark
  FOR EACH STATEMENT EXECUTE FUNCTION agent.interaction_is_kept();
GRANT SELECT, INSERT ON agent.escalation_mark TO domuvai_agent;
GRANT SELECT ON agent.escalation_mark TO domuvai_scoped;
ALTER TABLE agent.escalation_mark ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.escalation_mark FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.escalation_mark
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1);
