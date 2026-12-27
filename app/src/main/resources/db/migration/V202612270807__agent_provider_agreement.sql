-- AI-10 — the model provider's processing agreement (GDPR art. 28), one deployment's (ADR-016 §2.9, §6).
-- Rule: PM-AI-013 — personal data goes to an external provider only under a processing agreement in force on the legal
--                   day: a provider, its locality, the agreement's reference and document hash, dated from valid_from to
--                   valid_to (exclusive; none is open). No provider is chosen here: the administrator records one.
-- Rule: PM-SEC-004 — added, never changed nor removed: a provider's later row (the later seq on one day) is how it stands
--                   from its valid_from, an ended agreement included; the login that recorded it is on the row.
-- Rule: PM-PMC-007 — no entrance's: an entrance-scoped connection reads it and can never write it.
CREATE TABLE agent.provider_agreement (
  id             uuid PRIMARY KEY,
  seq            bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
  provider       text NOT NULL CHECK (provider ~ '\S' AND char_length(provider) <= 200),
  locality       text NOT NULL CHECK (locality IN ('EXTERNAL_EU', 'LOCAL')),
  agreement_ref  text NOT NULL CHECK (agreement_ref ~ '\S' AND char_length(agreement_ref) <= 200),
  document_hash  text NOT NULL CHECK (document_hash ~ '^[0-9a-f]{64}$'),
  valid_from     date NOT NULL,
  valid_to       date CHECK (valid_to >= valid_from),   -- on valid_from itself: withdrawn, never in force
  by_issuer      text NOT NULL,
  by_subject     text NOT NULL,
  recorded_at    timestamptz NOT NULL
);
CREATE INDEX provider_agreement_standing ON agent.provider_agreement (provider, valid_from, seq);
COMMENT ON TABLE agent.provider_agreement IS 'A provider stands on a day as its latest row from on or before it (the later seq on one day); in force while valid_to is null or after the day.';

CREATE FUNCTION agent.provider_agreement_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'agent.provider_agreement: an agreement is added, and a change is a new row; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER provider_agreement_kept BEFORE UPDATE OR DELETE ON agent.provider_agreement
  FOR EACH ROW EXECUTE FUNCTION agent.provider_agreement_is_kept();
CREATE TRIGGER provider_agreement_not_emptied BEFORE TRUNCATE ON agent.provider_agreement
  FOR EACH STATEMENT EXECUTE FUNCTION agent.provider_agreement_is_kept();

GRANT SELECT ON agent.provider_agreement TO domuvai_agent;
GRANT SELECT, INSERT ON agent.provider_agreement TO domuvai_scoped;

-- Read in any scope — it names no entrance and is the deployment's; written only where no entrance is named (the
-- administrator's deployment-level request, or SYSTEM), and never as the agent's role.
ALTER TABLE agent.provider_agreement ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent.provider_agreement FORCE ROW LEVEL SECURITY;
CREATE POLICY deployment_read ON agent.provider_agreement FOR SELECT USING (true);
CREATE POLICY deployment_write ON agent.provider_agreement FOR INSERT
  WITH CHECK (cardinality(app.scope_entrances()) = 0 AND current_user <> 'domuvai_agent');
