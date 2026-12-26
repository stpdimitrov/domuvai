-- Rule: PM-GOV-012 — the evidence of each step of an owners' association's filing after its founding meeting: filed for
-- entry in the municipal register, the certificate received, BULSTAT applied for. Once per entrance and step.
CREATE TABLE compliance.founding_filing (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  step            text NOT NULL CHECK (step IN ('REGISTER_FILED', 'CERTIFICATE_RECEIVED', 'BULSTAT_APPLIED')),
  happened_on     date NOT NULL,
  document_id     uuid NOT NULL,
  recorded_by     uuid NOT NULL REFERENCES registry.party(id),
  recorded_at     timestamptz NOT NULL,
  basis           text NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  CONSTRAINT founding_filing_once UNIQUE (entrance_id, step)
);

-- Append-only, as the sweep's own records are: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE RULE founding_filing_no_update AS ON UPDATE TO compliance.founding_filing DO INSTEAD NOTHING;
CREATE RULE founding_filing_no_delete AS ON DELETE TO compliance.founding_filing DO INSTEAD NOTHING;
CREATE TRIGGER founding_filing_no_truncate BEFORE TRUNCATE ON compliance.founding_filing
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.sweep_keeps_its_records();

-- RLS-05's policy on entrance_id (V202612200948__compliance_entrance_rls), for the table it did not yet see.
GRANT SELECT, INSERT ON compliance.founding_filing TO domuvai_scoped;
REVOKE UPDATE, DELETE ON compliance.founding_filing FROM domuvai_scoped;
ALTER TABLE compliance.founding_filing ENABLE ROW LEVEL SECURITY;
ALTER TABLE compliance.founding_filing FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON compliance.founding_filing
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
