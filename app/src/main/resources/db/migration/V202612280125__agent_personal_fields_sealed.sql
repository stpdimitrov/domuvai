-- SEC10-10 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). The agent's free text that can quote or describe a person is
-- personal data the processing register marks: the question as asked, the prompt as sent, the model's reply, the output
-- and what reached the person (agent.interaction), the draft a human releases (agent.proposal.content), and the reason a
-- manager gives for an entrance's processing mode (agent.processing_mode_log.reason). From now on each is stored only
-- sealed, through the field cipher, under the key of the row's own entrance. Nothing looks one up by its value: no blind
-- index. The plaintext columns stay until a later slice drops them: new writes leave them NULL.
-- Rule: PM-AI-002, PM-AI-007 — each hash stays the hash of the plaintext as it was (the exact content approved, the
-- prompt as sent): the database checks it of a plaintext row, and the application of a sealed one when it opens it.
-- Left plaintext, as the register says why: basis, retrieved (record and rule ids), interaction.reason and
-- capability_class_log.reason (composed by code from rule ids, record ids, counts and dates).
ALTER TABLE agent.interaction
  ADD COLUMN prompt_sealed bytea, ADD COLUMN question_sealed bytea, ADD COLUMN reply_sealed bytea,
  ADD COLUMN output_sealed bytea, ADD COLUMN released_sealed bytea,
  ADD COLUMN released_hash text;   -- Rule: PM-AI-007 — what reached the person, checked when it is opened, as the others are
ALTER TABLE agent.proposal ADD COLUMN content_sealed bytea;
ALTER TABLE agent.proposal ALTER COLUMN content DROP NOT NULL;
ALTER TABLE agent.processing_mode_log ADD COLUMN reason_sealed bytea;
ALTER TABLE agent.processing_mode_log ALTER COLUMN reason DROP NOT NULL;

-- each value is held one way: in plaintext (a row written before this file) or sealed, never both; a required one exactly
ALTER TABLE agent.interaction
  ADD CONSTRAINT interaction_prompt_one_way CHECK (num_nonnulls(prompt, prompt_sealed) <= 1),
  ADD CONSTRAINT interaction_question_one_way CHECK (num_nonnulls(question, question_sealed) <= 1),
  ADD CONSTRAINT interaction_reply_one_way CHECK (num_nonnulls(reply, reply_sealed) <= 1),
  ADD CONSTRAINT interaction_output_one_way CHECK (num_nonnulls(output, output_sealed) <= 1),
  ADD CONSTRAINT interaction_released_one_way CHECK (num_nonnulls(released, released_sealed) <= 1);
ALTER TABLE agent.proposal ADD CONSTRAINT proposal_content_one_way CHECK (num_nonnulls(content, content_sealed) = 1);
ALTER TABLE agent.processing_mode_log ADD CONSTRAINT processing_mode_log_reason_one_way CHECK (num_nonnulls(reason, reason_sealed) = 1);

-- a hash stands exactly when its value does, either way; of a plaintext value it is that value's
ALTER TABLE agent.interaction
  DROP CONSTRAINT interaction_prompt_hash, DROP CONSTRAINT interaction_reply_hash,
  DROP CONSTRAINT interaction_output_hash, DROP CONSTRAINT interaction_question_hash, DROP CONSTRAINT interaction_verdict;
ALTER TABLE agent.interaction
  ADD CONSTRAINT interaction_prompt_hash CHECK ((prompt_hash IS NULL) = (prompt IS NULL AND prompt_sealed IS NULL)
    AND prompt_hash ~ '^[0-9a-f]{64}$' AND (prompt IS NULL OR prompt_hash = encode(sha256(convert_to(prompt, 'UTF8')), 'hex'))),
  ADD CONSTRAINT interaction_reply_hash CHECK ((reply_hash IS NULL) = (reply IS NULL AND reply_sealed IS NULL)
    AND reply_hash ~ '^[0-9a-f]{64}$' AND (reply IS NULL OR reply_hash = encode(sha256(convert_to(reply, 'UTF8')), 'hex'))),
  ADD CONSTRAINT interaction_output_hash CHECK ((output_hash IS NULL) = (output IS NULL AND output_sealed IS NULL)
    AND output_hash ~ '^[0-9a-f]{64}$' AND (output IS NULL OR output_hash = encode(sha256(convert_to(output, 'UTF8')), 'hex'))),
  -- the question's hash alone, no text, on a row with no content: a refusal out of its one entrance, in a scope that holds
  -- no key of the entrance asked about (PM-AI-006, PM-SEC-010) — the attempt stays evidence without its words
  ADD CONSTRAINT interaction_question_hash CHECK ((question_hash IS NOT NULL OR (question IS NULL AND question_sealed IS NULL))
    AND (question_hash IS NULL OR question IS NOT NULL OR question_sealed IS NOT NULL OR (verdict = 'NOT_RUN'
         AND num_nonnulls(prompt, prompt_sealed, output, output_sealed, released, released_sealed, proposal_id) = 0))
    AND question_hash ~ '^[0-9a-f]{64}$' AND (question IS NULL OR question_hash = encode(sha256(convert_to(question, 'UTF8')), 'hex'))),
  ADD CONSTRAINT interaction_verdict CHECK ((verdict = 'NOT_RUN') = (output IS NULL AND output_sealed IS NULL) AND (verdict <> 'BLOCKED' OR reason IS NOT NULL));
-- a sealed answer always has its hash; one kept in plaintext before this file has none until the sealing command seals
-- it and gives it one (the trigger checks that hash is the plaintext's)
ALTER TABLE agent.interaction ADD CONSTRAINT interaction_released_hash CHECK ((released_sealed IS NULL OR released_hash IS NOT NULL)
    AND (released_hash IS NULL OR released IS NOT NULL OR released_sealed IS NOT NULL) AND released_hash ~ '^[0-9a-f]{64}$'
    AND (released IS NULL OR released_hash IS NULL OR released_hash = encode(sha256(convert_to(released, 'UTF8')), 'hex')));
ALTER TABLE agent.proposal DROP CONSTRAINT proposal_content_hash;
ALTER TABLE agent.proposal
  ADD CONSTRAINT proposal_content_hash CHECK (content IS NULL OR content_hash = encode(sha256(convert_to(content, 'UTF8')), 'hex'));
ALTER TABLE agent.proposal ADD CONSTRAINT proposal_content_hash_form CHECK (content_hash ~ '^[0-9a-f]{64}$');

-- A sealed value is 33 bytes of format, key version, nonce and tag (FieldCipher) plus the UTF-8 plaintext: a draft is
-- never blank, and a reason is at most 500 characters of at most 4 bytes (V202612272224 reasons the same).
ALTER TABLE agent.proposal ADD CONSTRAINT proposal_content_sealed_length CHECK (octet_length(content_sealed) >= 34);
ALTER TABLE agent.processing_mode_log
  ADD CONSTRAINT processing_mode_log_reason_sealed_length CHECK (octet_length(reason_sealed) BETWEEN 34 AND 2033);

-- Rule: PM-AI-006 — a dispatch refused out of its one entrance is still kept as a row with no content: none sealed either
DROP POLICY entrance_scope ON agent.interaction;
CREATE POLICY entrance_scope ON agent.interaction
  USING (entrance_id = ANY (app.scope_entrances()) OR (app.scope_is_system() AND current_user <> 'domuvai_agent'))
  WITH CHECK (
    (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1)
    OR (verdict = 'NOT_RUN' AND num_nonnulls(prompt, prompt_sealed, reply, reply_sealed, output, output_sealed, released, released_sealed, proposal_id) = 0
        AND json_array_length(retrieved) = 0)
  );

-- Rule: PM-SEC-004 — still append-only. The one change a row takes is the one-off sealing of a row written in plaintext
-- (DOMUVAI_SEAL_EXISTING=1, in a SYSTEM scope, as the login): its plaintext replaced by the sealed values, once,
-- everything else as it was. Any other UPDATE is refused as before; DELETE and TRUNCATE stay as they were.
CREATE POLICY sealed_once ON agent.interaction FOR UPDATE
  USING (app.scope_is_system() AND current_user <> 'domuvai_agent') WITH CHECK (app.scope_is_system() AND current_user <> 'domuvai_agent');
CREATE POLICY sealed_once ON agent.proposal FOR UPDATE
  USING (app.scope_is_system() AND current_user <> 'domuvai_agent') WITH CHECK (app.scope_is_system() AND current_user <> 'domuvai_agent');

CREATE FUNCTION agent.interaction_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  sealable CONSTANT text[] := ARRAY['prompt', 'prompt_sealed', 'question', 'question_sealed', 'reply', 'reply_sealed',
                                    'output', 'output_sealed', 'released', 'released_sealed', 'released_hash'];
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF (to_jsonb(NEW) - sealable) = (to_jsonb(OLD) - sealable)
       AND NEW.retrieved::text = OLD.retrieved::text AND NEW.basis::text = OLD.basis::text   -- json: the bytes as written
       AND num_nonnulls(OLD.prompt, OLD.question, OLD.reply, OLD.output, OLD.released) > 0
       AND num_nonnulls(OLD.prompt_sealed, OLD.question_sealed, OLD.reply_sealed, OLD.output_sealed, OLD.released_sealed) = 0
       AND num_nonnulls(NEW.prompt, NEW.question, NEW.reply, NEW.output, NEW.released) = 0
       AND (OLD.prompt IS NULL) = (NEW.prompt_sealed IS NULL) AND (OLD.question IS NULL) = (NEW.question_sealed IS NULL)
       AND (OLD.reply IS NULL) = (NEW.reply_sealed IS NULL) AND (OLD.output IS NULL) = (NEW.output_sealed IS NULL)
       AND (OLD.released IS NULL) = (NEW.released_sealed IS NULL)
       AND OLD.released_hash IS NULL AND NEW.released_hash IS NOT DISTINCT FROM encode(sha256(convert_to(OLD.released, 'UTF8')), 'hex')
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'agent.interaction: an interaction is added; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER interaction_kept ON agent.interaction;
CREATE TRIGGER interaction_kept BEFORE UPDATE OR DELETE ON agent.interaction
  FOR EACH ROW EXECUTE FUNCTION agent.interaction_sealed_once();

CREATE FUNCTION agent.proposal_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF (to_jsonb(NEW) - ARRAY['content', 'content_sealed']) = (to_jsonb(OLD) - ARRAY['content', 'content_sealed'])
       AND NEW.basis::text = OLD.basis::text
       AND OLD.content IS NOT NULL AND OLD.content_sealed IS NULL AND NEW.content IS NULL AND NEW.content_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'agent.proposal: a proposal is added; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER proposal_kept ON agent.proposal;
CREATE TRIGGER proposal_kept BEFORE UPDATE OR DELETE ON agent.proposal
  FOR EACH ROW EXECUTE FUNCTION agent.proposal_sealed_once();

CREATE FUNCTION agent.processing_mode_log_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF (to_jsonb(NEW) - ARRAY['reason', 'reason_sealed']) = (to_jsonb(OLD) - ARRAY['reason', 'reason_sealed'])
       AND OLD.reason IS NOT NULL AND OLD.reason_sealed IS NULL AND NEW.reason IS NULL AND NEW.reason_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'agent.processing_mode_log: a mode is added, and a change is a new row; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER processing_mode_log_kept ON agent.processing_mode_log;
CREATE TRIGGER processing_mode_log_kept BEFORE UPDATE OR DELETE ON agent.processing_mode_log
  FOR EACH ROW EXECUTE FUNCTION agent.processing_mode_log_sealed_once();
