-- SEC10-09 (#1364) — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). evidence.document.signed_by (V1, json) says who signed
-- a document: names. It is stored from now on only sealed, under the document's entrance. No code writes it; a row
-- written outside the application before this file is sealed in place by DOMUVAI_SEAL_EXISTING=1. Optional, so at most
-- one of the two forms, not exactly one.
ALTER TABLE evidence.document ADD COLUMN signed_by_sealed bytea;
ALTER TABLE evidence.document ADD CONSTRAINT document_signed_by_one_way CHECK (num_nonnulls(signed_by, signed_by_sealed) <= 1);

-- A trigger on insert, not a check: the retention mark (an update) still reaches a row of before.
CREATE FUNCTION evidence.signed_by_is_sealed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'who signed a document is stored only sealed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER document_signed_by_is_sealed BEFORE INSERT ON evidence.document
  FOR EACH ROW WHEN (NEW.signed_by IS NOT NULL) EXECUTE FUNCTION evidence.signed_by_is_sealed();

-- Rule: PM-DOC-001, PM-SEC-004 — as V202612280029, and now also, once, signed_by for its sealed copy.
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
  IF OLD.signed_by IS NOT NULL AND NEW.signed_by IS NULL AND NEW.signed_by_sealed IS NOT NULL THEN
    kept.signed_by := NULL; kept.signed_by_sealed := NEW.signed_by_sealed; changed := true;
  END IF;
  IF NOT changed THEN
    RETURN NULL;
  END IF;
  RETURN kept;
END $$;
