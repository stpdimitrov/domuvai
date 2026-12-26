-- CMP-23. Rule: PM-GOV-007 — the controller's report of a cashbox audit, filed by the control board or the controller in
-- office, to the general assembly: the day the cashbox was audited, the period it covers, the findings and the document
-- in evidence (a document stored for the entrance, by reference). Who filed it and when are kept with it, with the basis
-- it was filed on. Insert-only (PM-SEC-004): a report is never changed; a correction is a later report.
CREATE TABLE compliance.cashbox_report (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  audited_on      date NOT NULL,
  period_from     date NOT NULL,
  period_to       date NOT NULL,
  findings        text NOT NULL CHECK (findings ~ '\S' AND char_length(findings) <= 10000),
  document_id     uuid NOT NULL,
  filed_by        uuid NOT NULL REFERENCES registry.party(id),
  filed_at        timestamptz NOT NULL,
  basis           text NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  CONSTRAINT cashbox_report_period CHECK (period_from <= period_to AND period_to <= audited_on)
);
CREATE INDEX cashbox_report_entrance ON compliance.cashbox_report (entrance_id, audited_on);

-- Append-only, as the sweep's own records are: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE RULE cashbox_report_no_update AS ON UPDATE TO compliance.cashbox_report DO INSTEAD NOTHING;
CREATE RULE cashbox_report_no_delete AS ON DELETE TO compliance.cashbox_report DO INSTEAD NOTHING;
CREATE TRIGGER cashbox_report_no_truncate BEFORE TRUNCATE ON compliance.cashbox_report
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.sweep_keeps_its_records();

-- RLS-05's policy on entrance_id (V202612200948__compliance_entrance_rls), for the table it did not yet see.
GRANT SELECT, INSERT ON compliance.cashbox_report TO domuvai_scoped;
REVOKE UPDATE, DELETE ON compliance.cashbox_report FROM domuvai_scoped;
ALTER TABLE compliance.cashbox_report ENABLE ROW LEVEL SECURITY;
ALTER TABLE compliance.cashbox_report FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON compliance.cashbox_report
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
