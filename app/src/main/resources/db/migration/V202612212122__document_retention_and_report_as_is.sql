-- BUILD-02 (#912) — two things evidence.document's columns were made for and its baseline rule undid.
--
-- Rule: PM-DOC-005 — a document's retention date is set and cleared (Documents.markForDeletion): retention_until
-- (V1__init) is when its deletion may occur. V1's `document_no_update … DO INSTEAD NOTHING` turned that UPDATE into
-- nothing, so a mark was never kept. A document stays evidence: an update keeps every column as it was stored, and
-- changes its retention date alone; one that changes nothing else is still nothing, as before.
CREATE FUNCTION evidence.document_changes_only_its_retention() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE kept evidence.document;
BEGIN
  IF NEW.retention_until IS NOT DISTINCT FROM OLD.retention_until THEN
    RETURN NULL;
  END IF;
  kept := OLD;
  kept.retention_until := NEW.retention_until;
  RETURN kept;
END $$;
DROP RULE document_no_update ON evidence.document;
CREATE TRIGGER document_changes_only_its_retention BEFORE UPDATE ON evidence.document
  FOR EACH ROW EXECUTE FUNCTION evidence.document_changes_only_its_retention();

-- Rule: PM-DOC-008 — the validation report is kept as the provider issued it, "as-is"
-- (V202611151332__evidence_retention_export_qes_photos): jsonb reorders its keys and respaces it; json keeps the text
-- it was given, and still refuses one that is not JSON. A report stored before keeps what jsonb made of it.
ALTER TABLE evidence.document ALTER COLUMN signature_validation_report TYPE json USING signature_validation_report::json;
