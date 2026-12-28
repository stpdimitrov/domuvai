-- EVD-LEGACY-PURGE (#1358) — Rule: PM-SEC-010, PM-SEC-004, PM-DOC-001, PM-DOC-005 (ADR-017 §2.3, §2.5: "destroying its
-- KEK in the KMS makes every copy of its personal data unreadable" — which holds only if no plaintext copy remains).
-- The one-off command DOMUVAI_SEAL_EXISTING=1 now also takes away the plaintext a sealed copy replaces. Removing a copy
-- whose content survives, byte for byte, in a verified sealed copy changes the storage form, not the record: it is no
-- deletion of evidence (PM-DOC-005), and no deletion log row is written for it. The application verifies each sealed
-- copy before it removes anything (LegacyFilesToSeal, LegacyFieldsToSeal); the database checks what it can see.

-- A plaintext file goes as before — once no document names it and a log row does — or once every entrance whose
-- document names it holds its own sealed copy: then no document reads the plaintext row any more (DocumentStore.bytes).
CREATE OR REPLACE FUNCTION evidence.blob_deleted_only_when_unnamed_and_logged() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM evidence.document d WHERE d.content_hash = OLD.content_hash OR d.display_copy_hash = OLD.content_hash)
     AND EXISTS (SELECT 1 FROM evidence.deletion_log l WHERE l.content_hash = OLD.content_hash OR l.display_copy_hash = OLD.content_hash) THEN
    RETURN OLD;
  END IF;
  -- Rule: PM-SEC-010 — the storage form alone: a sealed copy in every entrance that names the file. Only the one-off
  -- command does it, in the SYSTEM scope: an entrance's scope sees its own documents alone, so it could not tell that
  -- another entrance still reads the plaintext row (PM-DOC-001)
  IF app.scope_is_system() AND EXISTS (SELECT 1 FROM evidence.document d WHERE d.content_hash = OLD.content_hash OR d.display_copy_hash = OLD.content_hash)
     AND NOT EXISTS (SELECT 1 FROM evidence.document d
                      WHERE (d.content_hash = OLD.content_hash OR d.display_copy_hash = OLD.content_hash)
                        AND NOT EXISTS (SELECT 1 FROM evidence.sealed_blob s WHERE s.entrance_id = d.entrance_id AND s.content_hash = OLD.content_hash)) THEN
    RETURN OLD;
  END IF;
  RAISE EXCEPTION 'a stored document is evidence, and is neither changed nor removed while a document names it or before its deletion is logged (PM-DOC-005)'
    USING ERRCODE = 'check_violation';
END $$;

-- Rule: PM-SEC-010 — the older validation report (V202611151332, json, written no more since V202612251916) names a
-- signer, as the report that replaced it: sealed in place by the same command, and refused in plaintext from now on.
ALTER TABLE evidence.document ADD COLUMN signature_validation_report_sealed bytea;
ALTER TABLE evidence.document ADD CONSTRAINT document_validation_report_one_way
  CHECK (num_nonnulls(signature_validation_report, signature_validation_report_sealed) <= 1);
CREATE TRIGGER document_validation_report_is_sealed BEFORE INSERT ON evidence.document
  FOR EACH ROW WHEN (NEW.signature_validation_report IS NOT NULL) EXECUTE FUNCTION evidence.report_is_sealed();

-- Rule: PM-DOC-001, PM-SEC-004 — a document still changes its retention date alone, and now also, once each, a
-- plaintext value of before for its sealed copy: who keeps the paper, what the breach was, either signature report. Any
-- other change is dropped, as before; a statement that changes nothing allowed is nothing.
CREATE OR REPLACE FUNCTION evidence.document_changes_only_its_retention() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE kept evidence.document; changed boolean := false;
BEGIN
  kept := OLD;
  IF NEW.retention_until IS DISTINCT FROM OLD.retention_until THEN
    kept.retention_until := NEW.retention_until; changed := true;
  END IF;
  IF OLD.paper_custodian IS NOT NULL AND NEW.paper_custodian IS NULL AND NEW.paper_custodian_sealed IS NOT NULL THEN
    kept.paper_custodian := NULL; kept.paper_custodian_sealed := NEW.paper_custodian_sealed; changed := true;
  END IF;
  IF OLD.breach_description IS NOT NULL AND NEW.breach_description IS NULL AND NEW.breach_description_sealed IS NOT NULL THEN
    kept.breach_description := NULL; kept.breach_description_sealed := NEW.breach_description_sealed; changed := true;
  END IF;
  IF OLD.signature_report IS NOT NULL AND NEW.signature_report IS NULL AND NEW.signature_report_sealed IS NOT NULL THEN
    kept.signature_report := NULL; kept.signature_report_sealed := NEW.signature_report_sealed; changed := true;
  END IF;
  IF OLD.signature_validation_report IS NOT NULL AND NEW.signature_validation_report IS NULL AND NEW.signature_validation_report_sealed IS NOT NULL THEN
    kept.signature_validation_report := NULL; kept.signature_validation_report_sealed := NEW.signature_validation_report_sealed; changed := true;
  END IF;
  IF NOT changed THEN
    RETURN NULL;
  END IF;
  RETURN kept;
END $$;

-- Rule: PM-SEC-004 — a pack is still never removed, and changed only once: its plaintext archive of before replaced by
-- the sealed archive and that one's hash, every other column as it was. Any other update is refused, as before.
CREATE FUNCTION evidence.handover_pack_sealed_once() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.id, NEW.entrance_id, NEW.on_date, NEW.exported_by, NEW.login_issuer, NEW.login_subject, NEW.exported_at,
      NEW.manifest, NEW.basis::text, NEW.basis_hash, NEW.law_version, NEW.engine_version, NEW.content_hash)
       IS NOT DISTINCT FROM
     (OLD.id, OLD.entrance_id, OLD.on_date, OLD.exported_by, OLD.login_issuer, OLD.login_subject, OLD.exported_at,
      OLD.manifest, OLD.basis::text, OLD.basis_hash, OLD.law_version, OLD.engine_version, OLD.content_hash)
     AND OLD.archive IS NOT NULL AND OLD.archive_sealed IS NULL
     AND NEW.archive IS NULL AND NEW.archive_sealed IS NOT NULL
  THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'a stored document is evidence, and is neither changed nor removed' USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER handover_pack_no_change ON evidence.handover_pack;
CREATE TRIGGER handover_pack_no_change BEFORE DELETE ON evidence.handover_pack
  FOR EACH ROW EXECUTE FUNCTION evidence.documents_are_kept();
CREATE TRIGGER handover_pack_sealed_once BEFORE UPDATE ON evidence.handover_pack
  FOR EACH ROW EXECUTE FUNCTION evidence.handover_pack_sealed_once();
GRANT UPDATE (archive, archive_sealed, stored_hash) ON evidence.handover_pack TO domuvai_scoped;

-- Rule: PM-SEC-004 — what the command removed or emptied, one row for each entrance's part of it: the run, its time, the
-- table, the row (a document's or a pack's id; a file is named by its hash) and the columns emptied. Ids and hashes
-- only, never a value. Insert-only, written in the same transaction as the change it records.
CREATE TABLE evidence.plaintext_purge_log (
  id           uuid PRIMARY KEY,
  run_id       uuid NOT NULL,
  run_at       timestamptz NOT NULL,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance (id),
  what         text NOT NULL CHECK (what IN ('evidence.blob', 'evidence.document', 'evidence.handover_pack')),
  row_id       uuid,
  content_hash text NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  columns      text[] NOT NULL CHECK (cardinality(columns) > 0),
  CONSTRAINT plaintext_purge_log_names_its_row CHECK ((what = 'evidence.blob') = (row_id IS NULL))
);
CREATE INDEX plaintext_purge_log_run ON evidence.plaintext_purge_log (run_id);
CREATE TRIGGER plaintext_purge_log_no_change BEFORE UPDATE OR DELETE ON evidence.plaintext_purge_log
  FOR EACH ROW EXECUTE FUNCTION evidence.documents_are_kept();
CREATE TRIGGER plaintext_purge_log_no_truncate BEFORE TRUNCATE ON evidence.plaintext_purge_log
  FOR EACH STATEMENT EXECUTE FUNCTION evidence.documents_are_kept();
-- Rule: PM-PMC-007, PM-PMC-008 — RLS by entrance_id, as every evidence table that carries it (RLS-07).
ALTER TABLE evidence.plaintext_purge_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE evidence.plaintext_purge_log FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON evidence.plaintext_purge_log
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
GRANT SELECT, INSERT ON evidence.plaintext_purge_log TO domuvai_scoped;
