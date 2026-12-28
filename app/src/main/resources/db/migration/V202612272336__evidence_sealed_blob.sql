-- EVD-BLOB-SEAL (#1354) — Rule: PM-SEC-010, PM-SEC-005, PM-DOC-001, PM-DOC-005 (ADR-017 §2.3: "uploaded personal
-- documents"; "the key is the entrance's", ADR-005). An uploaded file is stored from now on only sealed, through the
-- field cipher, under the key of the entrance whose document names it. evidence.blob keeps the rows written before:
-- they are evidence (PM-DOC-001), never rewritten, and go only by the retention delete (PM-DOC-005), as before.

-- The bytes, once per file per entrance: two entrances holding the same file hold two rows, each sealed under its own
-- key, so one entrance's key, once destroyed, takes its copy with it. content_hash stays the sha256 of the file as
-- uploaded — the hash the document names and a recipient checks (PM-DOC-001); the application checks it when it opens
-- the bytes. stored_hash is the sha256 of the sealed bytes, which the database checks.
CREATE TABLE evidence.sealed_blob (
  entrance_id   uuid NOT NULL REFERENCES registry.entrance (id),
  content_hash  text NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  bytes_sealed  bytea NOT NULL CHECK (octet_length(bytes_sealed) > 0),
  stored_hash   text NOT NULL,
  created_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (entrance_id, content_hash),
  CONSTRAINT sealed_blob_stored_is_its_hash CHECK (stored_hash = encode(sha256(bytes_sealed), 'hex'))
);
CREATE TRIGGER sealed_blob_no_change BEFORE UPDATE ON evidence.sealed_blob
  FOR EACH ROW EXECUTE FUNCTION evidence.documents_are_kept();
CREATE TRIGGER sealed_blob_no_truncate BEFORE TRUNCATE ON evidence.sealed_blob
  FOR EACH STATEMENT EXECUTE FUNCTION evidence.documents_are_kept();

-- Rule: PM-DOC-005 — the bytes go only once no document of their entrance names them and a log row of it does.
CREATE FUNCTION evidence.sealed_blob_deleted_only_when_unnamed_and_logged() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM evidence.document d WHERE d.entrance_id = OLD.entrance_id
               AND (d.content_hash = OLD.content_hash OR d.display_copy_hash = OLD.content_hash))
     OR NOT EXISTS (SELECT 1 FROM evidence.deletion_log l WHERE l.entrance_id = OLD.entrance_id
               AND (l.content_hash = OLD.content_hash OR l.display_copy_hash = OLD.content_hash)) THEN
    RAISE EXCEPTION 'a stored document is evidence, and is neither changed nor removed while a document names it or before its deletion is logged (PM-DOC-005)'
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN OLD;
END $$;
CREATE TRIGGER sealed_blob_deleted_only_when_unnamed_and_logged BEFORE DELETE ON evidence.sealed_blob
  FOR EACH ROW EXECUTE FUNCTION evidence.sealed_blob_deleted_only_when_unnamed_and_logged();

-- Rule: PM-PMC-007, PM-PMC-008 — RLS by entrance_id, as every evidence table that carries it (RLS-07).
GRANT SELECT, INSERT, DELETE ON evidence.sealed_blob TO domuvai_scoped;
ALTER TABLE evidence.sealed_blob ENABLE ROW LEVEL SECURITY;
ALTER TABLE evidence.sealed_blob FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON evidence.sealed_blob
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());

-- Rule: PM-PMC-007 — which entrance held a plaintext file is what its documents written before this file say. They are
-- marked here (a new column's default fills every row there is, past the update trigger) and no row written after can
-- claim it (a trigger below). evidence.blob is then seen only through those documents: an entrance that writes a
-- document naming another entrance's hash reaches no plaintext file.
ALTER TABLE evidence.document ADD COLUMN legacy_plaintext boolean NOT NULL DEFAULT true;
ALTER TABLE evidence.document ALTER COLUMN legacy_plaintext SET DEFAULT false;
CREATE FUNCTION evidence.document_is_not_legacy() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'a document written now names sealed bytes, never a plaintext file of before' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER document_is_not_legacy BEFORE INSERT ON evidence.document
  FOR EACH ROW WHEN (NEW.legacy_plaintext) EXECUTE FUNCTION evidence.document_is_not_legacy();
DROP POLICY entrance_scope ON evidence.blob;
CREATE POLICY entrance_scope ON evidence.blob
  USING (app.scope_is_system()
         OR EXISTS (SELECT 1 FROM evidence.document d WHERE d.legacy_plaintext
                      AND (d.content_hash = blob.content_hash OR d.display_copy_hash = blob.content_hash)))
  WITH CHECK (app.scope_is_system());

-- Rule: PM-DOC-001 — a document names its bytes. A foreign key reaches one table only: a document's bytes are now its
-- entrance's sealed row, or a plaintext row written before this file that a document of the same entrance, written
-- before it too, names. Checked at commit, as the key was. The writers serialise on the file with an advisory lock
-- (DocumentStore.lockFile): the key locked the bytes' row, a trigger does not.
ALTER TABLE evidence.document DROP CONSTRAINT document_names_its_bytes;
ALTER TABLE evidence.document DROP CONSTRAINT document_display_copy_hash_fkey;
CREATE FUNCTION evidence.document_names_its_bytes() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE hash text;
BEGIN
  FOREACH hash IN ARRAY array_remove(ARRAY[NEW.content_hash, NEW.display_copy_hash], NULL) LOOP
    IF NOT EXISTS (SELECT 1 FROM evidence.sealed_blob s WHERE s.entrance_id = NEW.entrance_id AND s.content_hash = hash)
       AND NOT (EXISTS (SELECT 1 FROM evidence.blob b WHERE b.content_hash = hash)
                AND EXISTS (SELECT 1 FROM evidence.document d WHERE d.entrance_id = NEW.entrance_id AND d.legacy_plaintext
                              AND (d.content_hash = hash OR d.display_copy_hash = hash))) THEN
      RAISE EXCEPTION 'document % names bytes % its entrance does not hold (document_names_its_bytes)', NEW.id, hash
        USING ERRCODE = 'foreign_key_violation';
    END IF;
  END LOOP;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER document_names_its_bytes AFTER INSERT ON evidence.document
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION evidence.document_names_its_bytes();

-- Rule: PM-SEC-010 — no new file is kept in plaintext. A trigger, as for the signature report (V202612272256).
CREATE FUNCTION evidence.blob_is_sealed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'an uploaded document is stored only sealed, under its entrance''s key (evidence.sealed_blob)' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER blob_is_sealed BEFORE INSERT ON evidence.blob FOR EACH ROW EXECUTE FUNCTION evidence.blob_is_sealed();

-- Rule: PM-SEC-010 — who keeps a paper original (PM-DOC-007) is a person's name, and what a breach was (PM-DOC-004)
-- describes what a named person did: both are stored only sealed from now on. Where the paper is and where the breach
-- occurred name a place, not a person, and stay as they are. A row written before keeps its plaintext and is read as
-- it is; the retention mark (an update) still reaches it, so a trigger on insert refuses new plaintext, not a check.
ALTER TABLE evidence.document ADD COLUMN paper_custodian_sealed bytea;
ALTER TABLE evidence.document ADD COLUMN breach_description_sealed bytea;
ALTER TABLE evidence.document DROP CONSTRAINT document_paper_whole;
ALTER TABLE evidence.document ADD CONSTRAINT document_paper_whole CHECK (
  num_nonnulls(paper_custodian, paper_custodian_sealed) <= 1
  AND (paper_location IS NULL) = (paper_custodian IS NULL AND paper_custodian_sealed IS NULL)
);
ALTER TABLE evidence.document DROP CONSTRAINT document_constative_complete;
ALTER TABLE evidence.document ADD CONSTRAINT document_constative_complete CHECK (
  num_nonnulls(breach_description, breach_description_sealed) <= 1 AND (
    kind <> 'CONSTATIVE_PROTOCOL' OR (
      breach_party_id IS NOT NULL AND
      (breach_description ~ '\S' OR breach_description_sealed IS NOT NULL) AND
      breach_occurred_at IS NOT NULL AND
      breach_location IS NOT NULL AND breach_location ~ '\S'
    )
  )
);
CREATE FUNCTION evidence.document_names_are_sealed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'who keeps the paper and what the breach was are stored only sealed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER document_names_are_sealed BEFORE INSERT ON evidence.document
  FOR EACH ROW WHEN (NEW.paper_custodian IS NOT NULL OR NEW.breach_description IS NOT NULL)
  EXECUTE FUNCTION evidence.document_names_are_sealed();
