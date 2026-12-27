-- AI-02 — the agent's proposals: the exact content a human will release, its hash, its grounding (ADR-016 §2.4 step 1).
-- Rule: PM-AI-002 — the exact content, and the SHA-256 of its exact bytes, which the owning module's release records.
-- Rule: PM-AI-005 — the grounding (cited source record ids and rule ids) is the basis; none cited, none written.
-- Rule: PM-AI-006 — written under the asking person's subject, in a scope of that one entrance: never SYSTEM, never a
--                   scope of several entrances (a firm's), whatever the setting says.
-- Rule: PM-SEC-004 — added, never changed nor removed.
-- Rule: PM-PMC-007 — entrance_id under forced row-level security, as the class log.
CREATE TABLE agent.proposal (
  id                    uuid PRIMARY KEY,
  entrance_id           uuid NOT NULL,
  capability            text NOT NULL CHECK (capability ~ '^[A-Z][A-Z_]*$'),
  target_kind           text NOT NULL CHECK (target_kind ~ '^[a-z][a-z_]*\.[a-z][a-z_]*$'),
  content               text NOT NULL CHECK (content ~ '\S'),
  content_hash          text NOT NULL,
  basis                 json NOT NULL,            -- json keeps the bytes as written; jsonb would rewrite them (PM-LAW-007)
  basis_hash            text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version           text NOT NULL CHECK (law_version ~ '\S'),
  engine_version        text NOT NULL CHECK (engine_version ~ '\S'),
  requested_by_issuer   text NOT NULL CHECK (requested_by_issuer ~ '\S'),
  requested_by_subject  text NOT NULL CHECK (requested_by_subject ~ '\S'),
  created_at            timestamptz NOT NULL,
  -- the hash is of the exact bytes stored: a row whose hash is not its content's cannot be written
  CONSTRAINT proposal_content_hash CHECK (content_hash = encode(sha256(convert_to(content, 'UTF8')), 'hex')),
  CONSTRAINT proposal_basis_hash CHECK (basis_hash = encode(sha256(convert_to(basis::text, 'UTF8')), 'hex')),
  CONSTRAINT proposal_grounded CHECK (
    json_typeof(basis -> 'sources') = 'array' AND json_typeof(basis -> 'rules') = 'array'
    AND json_array_length(basis -> 'sources') + json_array_length(basis -> 'rules') > 0
  )
);
COMMENT ON TABLE agent.proposal IS 'A draft the agent wrote for a named human to release (ADR-016 §2.4); the release, and its outcome, are the owning module''s.';

CREATE FUNCTION agent.proposal_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'agent.proposal: a proposal is added; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER proposal_kept BEFORE UPDATE OR DELETE ON agent.proposal
  FOR EACH ROW EXECUTE FUNCTION agent.proposal_is_kept();
CREATE TRIGGER proposal_not_emptied BEFORE TRUNCATE ON agent.proposal
  FOR EACH STATEMENT EXECUTE FUNCTION agent.proposal_is_kept();

-- Written by the agent's role only; read by the entrance-scoped role (the owning modules, through agent's read API).
GRANT SELECT, INSERT ON agent.proposal TO domuvai_agent;
GRANT SELECT ON agent.proposal TO domuvai_scoped;

-- Reads: the entrances in scope, or the deployment's own work as the login. Writes: exactly one entrance in scope, and
-- no SYSTEM clause at all — a proposal is never composed under a system's or a firm's authority (PM-AI-006).
ALTER TABLE agent.proposal ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.proposal FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.proposal
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1);
