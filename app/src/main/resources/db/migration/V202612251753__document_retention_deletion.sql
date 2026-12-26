-- DOC-RET — a document past its retention is deleted, its deletion logged first (Rule: PM-DOC-005).
--
-- The retention pass (evidence.RetentionPass) deletes a document once the period its kind has in force has passed;
-- the period is the law module's, and a kind with none is never deleted. The log row is written first and is what
-- lets the delete through: a document, or its bytes, goes only once a log row names it.

-- The log carries what the pass decided on: the day the document could go from, the period it read, and the basis,
-- hashed and versioned as every stored decision is (ADR-001 amendment). [deleted_by] is null for the pass: no person
-- decided it — then the basis must be there. A row written before this migration keeps what it had.
ALTER TABLE evidence.deletion_log ALTER COLUMN deleted_by DROP NOT NULL;
ALTER TABLE evidence.deletion_log ADD COLUMN display_copy_hash text;
ALTER TABLE evidence.deletion_log ADD COLUMN retention_until date;
ALTER TABLE evidence.deletion_log ADD COLUMN period text;
ALTER TABLE evidence.deletion_log ADD COLUMN basis text;
ALTER TABLE evidence.deletion_log ADD COLUMN basis_hash text CHECK (basis_hash ~ '^[0-9a-f]{64}$');
ALTER TABLE evidence.deletion_log ADD COLUMN law_version text;
ALTER TABLE evidence.deletion_log ADD COLUMN engine_version text;
ALTER TABLE evidence.deletion_log ADD CONSTRAINT deletion_log_someone_or_its_basis CHECK (
  deleted_by IS NOT NULL OR (
    retention_until IS NOT NULL AND period ~ '\S' AND basis ~ '\S' AND basis_hash IS NOT NULL
    AND law_version ~ '\S' AND engine_version ~ '\S'
  )
);
-- Every row written from now on is stamped (PM-SYS-010); a row from before keeps what it had (NOT VALID).
ALTER TABLE evidence.deletion_log ADD CONSTRAINT deletion_log_stamped
  CHECK (basis_hash IS NOT NULL AND law_version IS NOT NULL AND engine_version IS NOT NULL) NOT VALID;
CREATE INDEX deletion_log_by_document ON evidence.deletion_log (document_id);

-- A document row is deleted only once a log row names it and its bytes. V1's `document_no_delete … DO INSTEAD NOTHING`
-- made every delete nothing; a delete with no log row now fails loudly instead.
CREATE FUNCTION evidence.document_deleted_only_when_logged() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM evidence.deletion_log l WHERE l.document_id = OLD.id AND l.content_hash = OLD.content_hash) THEN
    RAISE EXCEPTION 'a stored document is evidence, and is neither changed nor removed until its deletion is logged (PM-DOC-005)'
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN OLD;
END $$;
DROP RULE document_no_delete ON evidence.document;
CREATE TRIGGER document_deleted_only_when_logged BEFORE DELETE ON evidence.document
  FOR EACH ROW EXECUTE FUNCTION evidence.document_deleted_only_when_logged();

-- The bytes go only once no document names them (a file two documents hold is one row, PM-DOC-001) and a log row
-- names them. An update stays refused.
CREATE FUNCTION evidence.blob_deleted_only_when_unnamed_and_logged() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM evidence.document d WHERE d.content_hash = OLD.content_hash OR d.display_copy_hash = OLD.content_hash)
     OR NOT EXISTS (SELECT 1 FROM evidence.deletion_log l WHERE l.content_hash = OLD.content_hash OR l.display_copy_hash = OLD.content_hash) THEN
    RAISE EXCEPTION 'a stored document is evidence, and is neither changed nor removed while a document names it or before its deletion is logged (PM-DOC-005)'
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN OLD;
END $$;
DROP TRIGGER blob_no_change ON evidence.blob;
CREATE TRIGGER blob_no_change BEFORE UPDATE ON evidence.blob
  FOR EACH ROW EXECUTE FUNCTION evidence.documents_are_kept();
CREATE TRIGGER blob_deleted_only_when_unnamed_and_logged BEFORE DELETE ON evidence.blob
  FOR EACH ROW EXECUTE FUNCTION evidence.blob_deleted_only_when_unnamed_and_logged();
