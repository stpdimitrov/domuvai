-- EVD-03 — the signature validation report, stored with the signed document at upload.
--
-- Rule: PM-DOC-008 — the validator's output file as issued (any format, so bytes and not V202611151332's json), its
-- hash, and the validator, time and result; all of them or none. On the document's own row: under its row-level
-- security, kept as stored by document_changes_only_its_retention, and removed with it by retention alone (PM-DOC-005).
-- The older signature_validation_report column is written no more and left as it is.
ALTER TABLE evidence.document
  ADD COLUMN signature_report bytea,
  ADD COLUMN signature_report_media_type text,
  ADD COLUMN signature_report_hash text,
  ADD COLUMN signature_validator text,
  ADD COLUMN signature_validated_at timestamptz,
  ADD COLUMN signature_result text;
ALTER TABLE evidence.document ADD CONSTRAINT document_signature_report_whole CHECK (
  num_nonnulls(signature_report, signature_report_media_type, signature_report_hash, signature_validator, signature_validated_at, signature_result) IN (0, 6)
  AND (signature_report IS NULL OR (
    signature_report_hash = encode(sha256(signature_report), 'hex') AND signature_validator ~ '\S' AND signature_result ~ '\S'
  ))
);
