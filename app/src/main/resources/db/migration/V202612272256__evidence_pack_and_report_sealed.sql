-- EVD-PACK-SEAL — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). The handover pack's archive (PM-PMC-010) carries the names
-- its parts carry, and a signature validation report (PM-DOC-008) names a signer. From now on both are stored only
-- sealed, through the field cipher, under the key of their own entrance. Rows written before this file keep their bytes:
-- both tables are insert-only (PM-SEC-004), so they are never rewritten.
ALTER TABLE evidence.handover_pack ADD COLUMN archive_sealed bytea;
ALTER TABLE evidence.handover_pack ADD COLUMN stored_hash text;
ALTER TABLE evidence.handover_pack ALTER COLUMN archive DROP NOT NULL;
ALTER TABLE evidence.handover_pack ADD CONSTRAINT handover_pack_archive_one_way CHECK (num_nonnulls(archive, archive_sealed) = 1);
-- content_hash stays the hash of the ZIP the recipient downloads (PM-PMC-010): the database checks it of a plaintext
-- row, and cannot of a sealed one, whose bytes as stored have their own hash beside it
ALTER TABLE evidence.handover_pack DROP CONSTRAINT handover_pack_is_its_hash;
ALTER TABLE evidence.handover_pack
  ADD CONSTRAINT handover_pack_is_its_hash CHECK (archive IS NULL OR content_hash = encode(sha256(archive), 'hex'));
ALTER TABLE evidence.handover_pack ADD CONSTRAINT handover_pack_stored_is_its_hash CHECK (
  (archive_sealed IS NULL) = (stored_hash IS NULL) AND (archive_sealed IS NULL OR stored_hash = encode(sha256(archive_sealed), 'hex'))
);
-- no new row holds the archive in plaintext; the rows written before are not checked
ALTER TABLE evidence.handover_pack ADD CONSTRAINT handover_pack_no_new_plaintext CHECK (archive IS NULL) NOT VALID;

-- The report's hash stays that of the report as issued (PM-DOC-008): the database checks it of a plaintext row, and the
-- application of a sealed one when it opens it.
ALTER TABLE evidence.document ADD COLUMN signature_report_sealed bytea;
ALTER TABLE evidence.document DROP CONSTRAINT document_signature_report_whole;
ALTER TABLE evidence.document ADD CONSTRAINT document_signature_report_whole CHECK (
  num_nonnulls(signature_report, signature_report_sealed) <= 1
  AND num_nonnulls(coalesce(signature_report, signature_report_sealed), signature_report_media_type, signature_report_hash,
                   signature_validator, signature_validated_at, signature_result) IN (0, 6)
  AND (signature_report_hash IS NULL OR (
    signature_report_hash ~ '^[0-9a-f]{64}$' AND signature_validator ~ '\S' AND signature_result ~ '\S'
    AND (signature_report IS NULL OR signature_report_hash = encode(sha256(signature_report), 'hex'))
  ))
);
-- No new row holds the report in plaintext. A trigger on insert, not a NOT VALID check: a check would also refuse the
-- retention mark (PM-DOC-005), an update, of a row written before, which keeps its plaintext.
CREATE FUNCTION evidence.report_is_sealed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'a signature validation report is stored only sealed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER document_report_is_sealed BEFORE INSERT ON evidence.document
  FOR EACH ROW WHEN (NEW.signature_report IS NOT NULL) EXECUTE FUNCTION evidence.report_is_sealed();
