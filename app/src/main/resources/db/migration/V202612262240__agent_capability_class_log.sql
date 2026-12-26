-- AI-01 — the agent module's schema and credential, and the registry's per-entrance history (ADR-016 §2.1–§2.3).
-- Rule: PM-AI-003 — the class in force for an entrance: the registry's, or a stricter one recorded here; never looser.
-- Rule: PM-SEC-004 — added, never changed nor removed; the login that recorded it is on the row.
-- Rule: PM-PMC-007 — entrance_id under forced row-level security, as RLS-01.
-- Rule: PM-AI-008 — the agent's role writes agent.* and nothing else: no grant on any ledger (ADR-009 §2.2).
CREATE SCHEMA IF NOT EXISTS agent;

CREATE TABLE agent.capability_class_log (
  id             uuid PRIMARY KEY,
  entrance_id    uuid NOT NULL,
  capability     text NOT NULL CHECK (capability ~ '^[A-Z][A-Z_]*$'),
  cls            text NOT NULL CHECK (cls IN ('AUTONOMOUS', 'HUMAN_RELEASE', 'PROHIBITED')),
  in_force_from  date NOT NULL,
  reason         text NOT NULL CHECK (reason ~ '\S' AND char_length(reason) <= 500),
  by_issuer      text NOT NULL,
  by_subject     text NOT NULL,
  recorded_at    timestamptz NOT NULL,
  UNIQUE (entrance_id, capability, in_force_from)
);
COMMENT ON TABLE agent.capability_class_log IS 'In force from in_force_from until a later row of the same entrance and capability; stricter than the registry only (checked in code, and read as the stricter of the two).';

CREATE FUNCTION agent.capability_class_log_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'agent.capability_class_log: a class is added, and a change is a new row; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER capability_class_log_kept BEFORE UPDATE OR DELETE ON agent.capability_class_log
  FOR EACH ROW EXECUTE FUNCTION agent.capability_class_log_is_kept();
CREATE TRIGGER capability_class_log_not_emptied BEFORE TRUNCATE ON agent.capability_class_log
  FOR EACH STATEMENT EXECUTE FUNCTION agent.capability_class_log_is_kept();

-- The agent's credential (ADR-016 §2.2): SELECT and INSERT on agent.*, no privilege on any other schema's tables. USAGE
-- on app is for the scope functions the policies call. The login becomes it (SET LOCAL ROLE) for the agent's own SQL.
DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'domuvai_agent') THEN
    CREATE ROLE domuvai_agent NOLOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT NOCREATEDB NOCREATEROLE;
  END IF;
END $$;
GRANT domuvai_agent TO CURRENT_USER;
GRANT USAGE ON SCHEMA agent, app TO domuvai_agent;
GRANT SELECT, INSERT ON agent.capability_class_log TO domuvai_agent;
-- The entrance-scoped role reads the class log of the entrances in scope (the policy below bounds it); it writes none —
-- a class is recorded as the agent's role only.
GRANT USAGE ON SCHEMA agent TO domuvai_scoped;
GRANT SELECT ON agent.capability_class_log TO domuvai_scoped;

-- A SYSTEM setting never widens the agent: app.scope_is_system() is false for it here, whatever the setting says.
ALTER TABLE agent.capability_class_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.capability_class_log FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.capability_class_log
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'));
