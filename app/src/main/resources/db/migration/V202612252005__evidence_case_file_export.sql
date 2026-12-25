-- EVD-04 — the log of case-file exports (Rule: PM-DOC-006, PM-SEC-004): every bundle of a matter's documents exported,
-- who exported it, under which rule, when, which documents, and the hashes of its index and archive. Personal-data
-- access, so insert-only: never changed, removed or emptied.
CREATE TABLE evidence.case_file_export (
  id             uuid PRIMARY KEY,
  entrance_id    uuid NOT NULL REFERENCES registry.entrance(id),
  matter         text NOT NULL CHECK (matter IN ('ARREARS', 'EXPULSION')),
  entity_ref     text NOT NULL,
  exported_by    uuid REFERENCES registry.party(id),
  login_issuer   text,
  login_subject  text,
  rule_id        text NOT NULL CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  document_ids   uuid[] NOT NULL CHECK (cardinality(document_ids) > 0),
  index_hash     text NOT NULL CHECK (index_hash ~ '^[0-9a-f]{64}$'),
  content_hash   text NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  exported_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX case_file_export_matter ON evidence.case_file_export (entrance_id, entity_ref, exported_at);

-- Rule: PM-SEC-004 — the access trail is kept as it was.
CREATE TRIGGER case_file_export_no_change BEFORE UPDATE OR DELETE ON evidence.case_file_export
  FOR EACH ROW EXECUTE FUNCTION evidence.documents_are_kept();
CREATE TRIGGER case_file_export_no_truncate BEFORE TRUNCATE ON evidence.case_file_export
  FOR EACH STATEMENT EXECUTE FUNCTION evidence.documents_are_kept();

-- Rule: PM-PMC-007, PM-PMC-008 — the forced entrance policy of V202612212239__evidence_entrance_rls, on this table too.
ALTER TABLE evidence.case_file_export ENABLE ROW LEVEL SECURITY;
ALTER TABLE evidence.case_file_export FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON evidence.case_file_export
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
GRANT SELECT, INSERT ON evidence.case_file_export TO domuvai_scoped;
