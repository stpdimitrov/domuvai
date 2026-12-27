-- EVD-PACK-SEAL — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). The handover pack's archive (PM-PMC-010) carries the names
-- its parts carry, and a signature validation report (PM-DOC-008) names a signer. From now on both are stored only
-- sealed, through the field cipher, under the key of their own entrance. Rows written before this file keep their bytes:
-- both tables are insert-only (PM-SEC-004), so they are never rewritten.
ALTER TABLE evidence.handover_pack ADD COLUMN archive_sealed bytea;
ALTER TABLE evidence.handover_pack ALTER COLUMN archive DROP NOT NULL;
ALTER TABLE evidence.handover_pack ADD CONSTRAINT handover_pack_archive_one_way CHECK (num_nonnulls(archive, archive_sealed) = 1);
-- the hash is of the bytes as stored, sealed or not
ALTER TABLE evidence.handover_pack DROP CONSTRAINT handover_pack_is_its_hash;
ALTER TABLE evidence.handover_pack
  ADD CONSTRAINT handover_pack_is_its_hash CHECK (content_hash = encode(sha256(coalesce(archive, archive_sealed)), 'hex'));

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
