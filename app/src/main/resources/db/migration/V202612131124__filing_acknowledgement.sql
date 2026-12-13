-- REG-01a. Rule: PM-REG-008 — an authority's acknowledgement of a municipal filing (PM-REG-001, PM-REG-002), the evidence
-- of timely filing: its reference, a stored document, or both, never neither. One per task; who recorded it, and when.
CREATE TABLE compliance.filing_acknowledgement (
  id               uuid PRIMARY KEY,
  task_id          uuid NOT NULL UNIQUE REFERENCES compliance.statutory_task(id),
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  authority_ref    text CHECK (authority_ref IS NULL OR (authority_ref ~ '\S' AND char_length(authority_ref) <= 200)),
  document_id      uuid,
  acknowledged_on  date NOT NULL,
  recorded_by      uuid NOT NULL,
  recorded_at      timestamptz NOT NULL,
  CONSTRAINT filing_acknowledgement_has_evidence CHECK (authority_ref IS NOT NULL OR document_id IS NOT NULL)
);

-- Append-only, as the sweep's own records are: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE RULE filing_acknowledgement_no_update AS ON UPDATE TO compliance.filing_acknowledgement DO INSTEAD NOTHING;
CREATE RULE filing_acknowledgement_no_delete AS ON DELETE TO compliance.filing_acknowledgement DO INSTEAD NOTHING;
CREATE TRIGGER filing_acknowledgement_no_truncate BEFORE TRUNCATE ON compliance.filing_acknowledgement
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.sweep_keeps_its_records();
