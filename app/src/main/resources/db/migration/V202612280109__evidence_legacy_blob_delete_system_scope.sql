-- EVD-RET-SCOPE (#1360) — Rule: PM-DOC-001, PM-DOC-005, PM-SEC-004. A plaintext file is one row for every entrance that
-- names it, and an entrance's scope sees its own documents alone: it cannot tell that no other entrance still names the
-- file. Both ways a plaintext file goes are now the SYSTEM scope's — the retention delete too, as the purge's already was
-- (V202612280029). The nightly retention pass runs in that scope (NightlyRetention); under an entrance's scope the pass
-- removes no plaintext file, and a statement that reaches the row there is refused. evidence.sealed_blob is unchanged.
CREATE OR REPLACE FUNCTION evidence.blob_deleted_only_when_unnamed_and_logged() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF app.scope_is_system() THEN
    -- Rule: PM-DOC-005 — no document of any entrance names it, and a log row does
    IF NOT EXISTS (SELECT 1 FROM evidence.document d WHERE d.content_hash = OLD.content_hash OR d.display_copy_hash = OLD.content_hash)
       AND EXISTS (SELECT 1 FROM evidence.deletion_log l WHERE l.content_hash = OLD.content_hash OR l.display_copy_hash = OLD.content_hash) THEN
      RETURN OLD;
    END IF;
    -- Rule: PM-SEC-010 — the storage form alone: a sealed copy in every entrance that names the file
    IF EXISTS (SELECT 1 FROM evidence.document d WHERE d.content_hash = OLD.content_hash OR d.display_copy_hash = OLD.content_hash)
       AND NOT EXISTS (SELECT 1 FROM evidence.document d
                        WHERE (d.content_hash = OLD.content_hash OR d.display_copy_hash = OLD.content_hash)
                          AND NOT EXISTS (SELECT 1 FROM evidence.sealed_blob s WHERE s.entrance_id = d.entrance_id AND s.content_hash = OLD.content_hash)) THEN
      RETURN OLD;
    END IF;
  END IF;
  RAISE EXCEPTION 'a stored document is evidence, and is neither changed nor removed while a document names it or before its deletion is logged (PM-DOC-005)'
    USING ERRCODE = 'check_violation';
END $$;
