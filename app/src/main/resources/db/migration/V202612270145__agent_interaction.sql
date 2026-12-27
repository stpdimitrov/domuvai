-- AI-03 — the evidence of every agent interaction (ADR-016 §2.7).
-- Rule: PM-AI-007 — per dispatch: who asked and where; the capability and its class at that moment; the prompt as sent
--                   and its hash; the model's reply as it came and its hash; the records retrieved; the grounding; the model provider, id and version; the catalogue and engine versions;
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
  reply                 text,                     -- the model's reply exactly as it came; null when none was asked or it said nothing
  reply_hash            text,
  retrieved             json NOT NULL CHECK (json_typeof(retrieved) = 'array'),   -- the records the handler retrieved, cited or not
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
  CONSTRAINT interaction_reply_hash CHECK (reply_hash IS NOT DISTINCT FROM encode(sha256(convert_to(reply, 'UTF8')), 'hex')),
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
  WITH CHECK (
    (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1)
    -- a dispatch refused out of its one entrance (PM-AI-006) is kept in any scope, as a row with no content at all
    OR (verdict = 'NOT_RUN' AND prompt IS NULL AND reply IS NULL AND output IS NULL AND released IS NULL AND proposal_id IS NULL
        AND json_array_length(retrieved) = 0)
  );

-- Rule: PM-AI-007 — "the releasing human where one applied": an interaction's output released by a named person in the
-- owning module (ADR-016 §2.4), recorded beside it without changing it. The release slice writes it; nothing does yet.
CREATE TABLE agent.interaction_release (
  id                    uuid PRIMARY KEY,
  interaction_id        uuid NOT NULL REFERENCES agent.interaction (id),
  entrance_id           uuid NOT NULL,
  release_ref           text NOT NULL CHECK (release_ref ~ '\S'),   -- the owning module's release record, <module>.<kind>:<id>
  released_by_issuer    text NOT NULL CHECK (released_by_issuer ~ '\S'),
  released_by_subject   text NOT NULL CHECK (released_by_subject ~ '\S'),
  released_at           timestamptz NOT NULL
);
COMMENT ON TABLE agent.interaction_release IS 'Who released an agent interaction''s output, and where (PM-AI-007); added, never changed.';
CREATE TRIGGER interaction_release_kept BEFORE UPDATE OR DELETE ON agent.interaction_release
  FOR EACH ROW EXECUTE FUNCTION agent.interaction_is_kept();
CREATE TRIGGER interaction_release_not_emptied BEFORE TRUNCATE ON agent.interaction_release
  FOR EACH STATEMENT EXECUTE FUNCTION agent.interaction_is_kept();
GRANT SELECT ON agent.interaction_release TO domuvai_agent, domuvai_scoped;
ALTER TABLE agent.interaction_release ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.interaction_release FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.interaction_release
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1);
