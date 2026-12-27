-- CMP-DEV2. Rule: PM-REG-008 — a filing is FILED only with an acknowledgement; this is not one. A filing lodged with the
-- administration whose acknowledgement is to follow: the day lodged, and the documented deviation that let the act
-- through. Rule: PM-SYS-006 — the deviation itself is kept in compliance.precondition_deviation (deviation_id); it is
-- published in the act's own transaction and kept after it commits, so no foreign key ties the two. One per task; who
-- recorded it and when; the basis, its hash, the law and engine versions (ADR-001 amendment).
CREATE TABLE compliance.filing_lodged (
  id              uuid PRIMARY KEY,
  task_id         uuid NOT NULL UNIQUE REFERENCES compliance.statutory_task(id),
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  filed_on        date NOT NULL,
  deviation_id    uuid NOT NULL UNIQUE,
  recorded_by     uuid NOT NULL REFERENCES registry.party(id),
  recorded_at     timestamptz NOT NULL,
  basis           text NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL
);

-- Append-only, as the sweep's own records are: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE RULE filing_lodged_no_update AS ON UPDATE TO compliance.filing_lodged DO INSTEAD NOTHING;
CREATE RULE filing_lodged_no_delete AS ON DELETE TO compliance.filing_lodged DO INSTEAD NOTHING;
CREATE TRIGGER filing_lodged_no_truncate BEFORE TRUNCATE ON compliance.filing_lodged
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.sweep_keeps_its_records();

-- RLS-05's policy on entrance_id (V202612200948__compliance_entrance_rls), for the table it did not yet see.
GRANT SELECT, INSERT ON compliance.filing_lodged TO domuvai_scoped;
REVOKE UPDATE, DELETE ON compliance.filing_lodged FROM domuvai_scoped;
ALTER TABLE compliance.filing_lodged ENABLE ROW LEVEL SECURITY;
ALTER TABLE compliance.filing_lodged FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON compliance.filing_lodged
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
