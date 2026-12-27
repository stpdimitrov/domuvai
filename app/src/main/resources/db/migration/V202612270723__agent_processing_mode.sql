-- AI-09 — the entrance's processing mode, and the token map's hash of each interaction (ADR-016 §2.9).
-- Rule: PM-AI-013 — EXTERNAL_EU, LOCAL_ONLY or OFF, dated per entrance; an entrance with no row is OFF. EXTERNAL_EU is
--                   recorded only with the entrance's processing agreement on file (checked in code, PM-SEC-006).
-- Rule: PM-SEC-004 — added, never changed nor removed; the login that recorded it is on the row.
-- Rule: PM-PMC-007 — entrance_id under forced row-level security, as RLS-01.
-- Rule: PM-SYS-010 — the row keeps both versions.
CREATE TABLE agent.processing_mode_log (
  id             uuid PRIMARY KEY,
  seq            bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
  entrance_id    uuid NOT NULL,
  mode           text NOT NULL CHECK (mode IN ('EXTERNAL_EU', 'LOCAL_ONLY', 'OFF')),
  in_force_from  date NOT NULL,
  reason         text NOT NULL CHECK (reason ~ '\S' AND char_length(reason) <= 500),
  by_issuer      text NOT NULL,
  by_subject     text NOT NULL,
  role           text NOT NULL,
  recorded_at    timestamptz NOT NULL,
  law_version    text NOT NULL CHECK (law_version ~ '\S'),
  engine_version text NOT NULL CHECK (engine_version ~ '\S')
);
CREATE INDEX processing_mode_log_in_force ON agent.processing_mode_log (entrance_id, in_force_from, seq);
COMMENT ON TABLE agent.processing_mode_log IS 'In force from in_force_from until a later row of the same entrance (the later seq on one day); none is OFF.';

CREATE FUNCTION agent.processing_mode_log_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'agent.processing_mode_log: a mode is added, and a change is a new row; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER processing_mode_log_kept BEFORE UPDATE OR DELETE ON agent.processing_mode_log
  FOR EACH ROW EXECUTE FUNCTION agent.processing_mode_log_is_kept();
CREATE TRIGGER processing_mode_log_not_emptied BEFORE TRUNCATE ON agent.processing_mode_log
  FOR EACH STATEMENT EXECUTE FUNCTION agent.processing_mode_log_is_kept();

GRANT SELECT, INSERT ON agent.processing_mode_log TO domuvai_agent;
GRANT USAGE ON SCHEMA agent TO domuvai_scoped;
GRANT SELECT ON agent.processing_mode_log TO domuvai_scoped;

ALTER TABLE agent.processing_mode_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.processing_mode_log FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.processing_mode_log
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'));

-- Rule: PM-AI-013 — the interaction keeps the minimised prompt and the hash of its token map, never the map itself.
ALTER TABLE agent.interaction ADD COLUMN token_map_hash text CHECK (token_map_hash ~ '^[0-9a-f]{64}$');
