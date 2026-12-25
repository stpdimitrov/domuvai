-- Rule: PM-MNT-006 — the owner of a compliance calendar obligation, reassigned, and the evidence document named for it.
-- Append-only: the latest owner and the latest document recorded are the ones in force.
CREATE TABLE compliance.obligation_record (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  task_id         uuid NOT NULL REFERENCES compliance.statutory_task(id),
  owner_role      text CHECK (owner_role IN ('BM', 'MB', 'CTL', 'CSH', 'PMC_STAFF')),
  document_id     uuid,
  recorded_by     uuid NOT NULL REFERENCES registry.party(id),
  recorded_at     timestamptz NOT NULL,
  basis           text NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  CONSTRAINT obligation_record_says_something CHECK (owner_role IS NOT NULL OR document_id IS NOT NULL)
);
CREATE INDEX obligation_record_entrance ON compliance.obligation_record (entrance_id, task_id);

CREATE RULE obligation_record_no_update AS ON UPDATE TO compliance.obligation_record DO INSTEAD NOTHING;
CREATE RULE obligation_record_no_delete AS ON DELETE TO compliance.obligation_record DO INSTEAD NOTHING;
CREATE TRIGGER obligation_record_no_truncate BEFORE TRUNCATE ON compliance.obligation_record
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.sweep_keeps_its_records();

-- RLS-05's policy on entrance_id (V202612200948__compliance_entrance_rls), for the table it did not yet see.
GRANT SELECT, INSERT ON compliance.obligation_record TO domuvai_scoped;
REVOKE UPDATE, DELETE ON compliance.obligation_record FROM domuvai_scoped;
ALTER TABLE compliance.obligation_record ENABLE ROW LEVEL SECURITY;
ALTER TABLE compliance.obligation_record FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON compliance.obligation_record
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
