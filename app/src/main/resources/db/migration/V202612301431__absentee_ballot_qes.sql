-- ASM-QES. Rule: PM-GA-018 — an absentee ballot is a handwritten-signed declaration or signed with a qualified electronic
-- signature (docs/legal/assumptions-2026-12-30.md §A8). A QES ballot keeps the evidence of its validation beside it: the
-- provider, the hash signed — the SHA-256 of the ballot document the platform generated, which is its document_sha256 —
-- the SHA-256 of the signature artefact (the artefact is not kept here: its certificate carries the signer's ЕГН), the
-- provider's three outcomes, the signing time, the name match the enterer confirmed, and the version of the
-- ballot document's template (with the row, its item and its decision it regenerates the document and its hash). A handwritten ballot has none of
-- them. Set at insert; the table is never updated (absentee_ballot_no_update).
ALTER TABLE assembly.absentee_ballot DROP CONSTRAINT absentee_ballot_signature_check;
ALTER TABLE assembly.absentee_ballot ADD CONSTRAINT absentee_ballot_signature_check CHECK (signature IN ('HANDWRITTEN','QES'));
ALTER TABLE assembly.absentee_ballot ADD COLUMN qes_provider text;
ALTER TABLE assembly.absentee_ballot ADD COLUMN qes_signed_hash text;
ALTER TABLE assembly.absentee_ballot ADD COLUMN qes_signature_sha256 text;
ALTER TABLE assembly.absentee_ballot ADD COLUMN qes_qualified boolean;
ALTER TABLE assembly.absentee_ballot ADD COLUMN qes_trusted_list_issuer boolean;
ALTER TABLE assembly.absentee_ballot ADD COLUMN qes_certificate_valid boolean;
ALTER TABLE assembly.absentee_ballot ADD COLUMN qes_signed_at timestamptz;
ALTER TABLE assembly.absentee_ballot ADD COLUMN qes_name_matched boolean;
ALTER TABLE assembly.absentee_ballot ADD COLUMN qes_document_version text;
-- A CHECK passes on NULL, so the QES branch is folded to false wherever any of its evidence is missing.
ALTER TABLE assembly.absentee_ballot ADD CONSTRAINT absentee_ballot_qes_evidence CHECK (
  CASE WHEN signature = 'QES' THEN COALESCE(
    qes_provider ~ '\S' AND qes_signed_hash = document_sha256 AND qes_signature_sha256 ~ '^[0-9a-f]{64}$'
    AND qes_qualified AND qes_trusted_list_issuer AND qes_certificate_valid AND qes_signed_at IS NOT NULL AND qes_name_matched
    AND qes_document_version ~ '\S', false)
  ELSE
    qes_provider IS NULL AND qes_signed_hash IS NULL AND qes_signature_sha256 IS NULL AND qes_qualified IS NULL
    AND qes_trusted_list_issuer IS NULL AND qes_certificate_valid IS NULL AND qes_signed_at IS NULL AND qes_name_matched IS NULL
    AND qes_document_version IS NULL
  END
);
