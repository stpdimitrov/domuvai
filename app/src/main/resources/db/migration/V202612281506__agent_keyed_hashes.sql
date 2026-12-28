-- SEC10-27 — Rule: PM-SEC-010, PM-AI-002, PM-AI-007 (ADR-017 §2.3, #1411). The agent kept unkeyed SHA-256 of a draft's
-- text (proposal.content_hash), of the words of an interaction (prompt_hash, question_hash, reply_hash, output_hash,
-- released_hash) and of a released notice (interaction_release.content_hash): after the entrance's key is destroyed a
-- guessed text would still confirm against them. A new row keeps each hash keyed under the key version that sealed its
-- text (FieldCipher.indexAs over the text's SHA-256), and says so. The database cannot recompute a keyed hash; the
-- application checks it against the opened text each time it reads one (PM-AI-002, PM-AI-007).
ALTER TABLE agent.proposal ADD COLUMN hash_keyed boolean NOT NULL DEFAULT false;
-- a keyed hash is of a sealed row only; a plaintext row's stays the one proposal_content_hash reads
ALTER TABLE agent.proposal ADD CONSTRAINT proposal_keyed_is_sealed CHECK (NOT hash_keyed OR content IS NULL);
ALTER TABLE agent.interaction ADD COLUMN hashes_keyed boolean NOT NULL DEFAULT false;
ALTER TABLE agent.interaction ADD CONSTRAINT interaction_keyed_is_sealed
  CHECK (NOT hashes_keyed OR num_nonnulls(prompt, question, reply, output, released) = 0);
-- the release's hashes as assembly keeps them (keyed since SEC10-25), carried by NoticeReleased
ALTER TABLE agent.interaction_release ADD COLUMN content_hash_keyed boolean NOT NULL DEFAULT false;

-- Rule: PM-SEC-004 — a row from before is never re-hashed: the rows are append-only, and their triggers let no hash
-- change. The one-off sealing (DOMUVAI_SEAL_EXISTING=1) names each such row once in this log of what is left.
ALTER TABLE agent.proposal ADD CONSTRAINT proposal_of_entrance UNIQUE (id, entrance_id);
ALTER TABLE agent.interaction ADD CONSTRAINT interaction_of_entrance UNIQUE (id, entrance_id);
ALTER TABLE agent.interaction_release ADD CONSTRAINT interaction_release_of_entrance UNIQUE (id, entrance_id);
CREATE TABLE agent.unkeyed_hash_log (
  id          uuid PRIMARY KEY,
  run_id      uuid NOT NULL,
  run_at      timestamptz NOT NULL,
  entrance_id uuid NOT NULL REFERENCES registry.entrance (id),
  what        text NOT NULL CHECK (what IN ('agent.proposal.content_hash', 'agent.interaction.hashes', 'agent.interaction_release.content_hash')),
  row_id      uuid NOT NULL,
  proposal_id uuid GENERATED ALWAYS AS (CASE WHEN what = 'agent.proposal.content_hash' THEN row_id END) STORED,
  interaction_id uuid GENERATED ALWAYS AS (CASE WHEN what = 'agent.interaction.hashes' THEN row_id END) STORED,
  interaction_release_id uuid GENERATED ALWAYS AS (CASE WHEN what = 'agent.interaction_release.content_hash' THEN row_id END) STORED,
  CONSTRAINT unkeyed_hash_log_once UNIQUE (what, row_id),
  CONSTRAINT unkeyed_hash_log_proposal FOREIGN KEY (proposal_id, entrance_id) REFERENCES agent.proposal (id, entrance_id),
  CONSTRAINT unkeyed_hash_log_interaction FOREIGN KEY (interaction_id, entrance_id) REFERENCES agent.interaction (id, entrance_id),
  CONSTRAINT unkeyed_hash_log_release FOREIGN KEY (interaction_release_id, entrance_id) REFERENCES agent.interaction_release (id, entrance_id)
);
COMMENT ON TABLE agent.unkeyed_hash_log IS 'Which agent rows keep an unkeyed hash of their text, written before the hashes were keyed: ids only (PM-SEC-004, PM-SEC-010).';
CREATE TRIGGER unkeyed_hash_log_kept BEFORE UPDATE OR DELETE ON agent.unkeyed_hash_log
  FOR EACH ROW EXECUTE FUNCTION agent.interaction_is_kept();
CREATE TRIGGER unkeyed_hash_log_not_emptied BEFORE TRUNCATE ON agent.unkeyed_hash_log
  FOR EACH STATEMENT EXECUTE FUNCTION agent.interaction_is_kept();
-- Rule: PM-PMC-007, PM-PMC-008 — RLS by entrance_id; written by the sealing command in a SYSTEM scope, never by the agent
ALTER TABLE agent.unkeyed_hash_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.unkeyed_hash_log FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON agent.unkeyed_hash_log
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (app.scope_is_system() AND current_user <> 'domuvai_agent');
GRANT SELECT, INSERT ON agent.unkeyed_hash_log TO domuvai_scoped;
