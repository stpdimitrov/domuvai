-- AI-03 — the evidence of every agent interaction (ADR-016 §2.7).
-- Rule: PM-AI-007 — per dispatch: who asked and where; the capability and its class at that moment; the prompt as sent
--                   and its hash; the grounding; the model provider, id and version; the catalogue and engine versions;
--                   the output and its hash; the guard's verdict; what reached the person; the proposal, if one was stored.
--                   How long a row is kept is configuration with no default — TODO(legal): PM-AI-007. Nothing deletes one.
-- Rule: PM-AI-004 — the guard's verdict is kept beside the output it judged, a blocked one too.
-- Rule: PM-SEC-004 — added, never changed nor removed.
-- Rule: PM-PMC-007 — entrance_id under forced row-level security, as the proposal.
CREATE TABLE agent.interaction (
  id                    uuid PRIMARY KEY,
  entrance_id           uuid NOT NULL,
  requested_by_issuer   text NOT NULL CHECK (requested_by_issuer ~ '\S'),
  requested_by_subject  text NOT NULL CHECK (requested_by_subject ~ '\S'),
  capability            text NOT NULL CHECK (capability ~ '^[A-Z][A-Z_]*$'),
  cls                   text NOT NULL CHECK (cls IN ('AUTONOMOUS', 'HUMAN_RELEASE', 'PROHIBITED')),
  prompt                text,                     -- null when nothing was sent to the model
  prompt_hash           text,
  basis                 json NOT NULL,            -- the output's grounding; json keeps the bytes as written (PM-LAW-007)
  basis_hash            text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  model_provider        text NOT NULL CHECK (model_provider ~ '\S'),
  model_id              text NOT NULL CHECK (model_id ~ '\S'),
  model_version         text NOT NULL CHECK (model_version ~ '\S'),
  law_version           text NOT NULL CHECK (law_version ~ '\S'),
  engine_version        text NOT NULL CHECK (engine_version ~ '\S'),
  output                text,                     -- what the handler produced, before the guard; null when none ran
  output_hash           text,
  verdict               text NOT NULL CHECK (verdict IN ('PASSED', 'BLOCKED', 'NOT_RUN')),
  reason                text,                     -- why it was refused or blocked; null when it reached the person
  released              text,                     -- what left the module for the person; null on a plain refusal
  proposal_id           uuid,                     -- agent.proposal, when one was stored (no foreign key: both are append-only)
  created_at            timestamptz NOT NULL,
  CONSTRAINT interaction_prompt_hash CHECK (prompt_hash IS NOT DISTINCT FROM encode(sha256(convert_to(prompt, 'UTF8')), 'hex')),
  CONSTRAINT interaction_output_hash CHECK (output_hash IS NOT DISTINCT FROM encode(sha256(convert_to(output, 'UTF8')), 'hex')),
  CONSTRAINT interaction_basis_hash CHECK (basis_hash = encode(sha256(convert_to(basis::text, 'UTF8')), 'hex')),
  CONSTRAINT interaction_verdict CHECK ((verdict = 'NOT_RUN') = (output IS NULL) AND (verdict <> 'BLOCKED' OR reason IS NOT NULL))
);
COMMENT ON TABLE agent.interaction IS 'One row per agent dispatch, kept as evidence (PM-AI-007); retention is configuration with no default.';

CREATE FUNCTION agent.interaction_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'agent.interaction: an interaction is added; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER interaction_kept BEFORE UPDATE OR DELETE ON agent.interaction
  FOR EACH ROW EXECUTE FUNCTION agent.interaction_is_kept();
CREATE TRIGGER interaction_not_emptied BEFORE TRUNCATE ON agent.interaction
  FOR EACH STATEMENT EXECUTE FUNCTION agent.interaction_is_kept();

-- Written by the agent's role only; read by the entrance-scoped role.
GRANT SELECT, INSERT ON agent.interaction TO domuvai_agent;
GRANT USAGE ON SCHEMA agent TO domuvai_scoped;
GRANT SELECT ON agent.interaction TO domuvai_scoped;

ALTER TABLE agent.interaction ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.interaction FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.interaction
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1);
