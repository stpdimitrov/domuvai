-- SEC10-18 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). What a management-fee invoice is for is free text that may
-- name a person: stored only sealed, through the field cipher, under the billed entrance's key. Nothing looks a row up
-- by it, so no blind index is kept. New writes leave the plaintext column NULL; a later slice drops it.
ALTER TABLE money.firm_invoice ADD COLUMN description_sealed bytea;
ALTER TABLE money.firm_invoice ALTER COLUMN description DROP NOT NULL;
ALTER TABLE money.firm_invoice
  ADD CONSTRAINT firm_invoice_description_one_way CHECK ((description IS NULL) <> (description_sealed IS NULL)),
  ADD CONSTRAINT firm_invoice_description_sealed_length CHECK (octet_length(description_sealed) >= 34);

-- Rule: PM-SEC-004 — still append-only. The one change a row takes is the one-off sealing of a row written in plaintext
-- (DOMUVAI_SEAL_EXISTING=1), in a SYSTEM scope only: the description replaced by the sealed one, once, and at most the
-- same replacement inside the basis (`description` → `descriptionSealed`, the very bytes of the column). basis_hash and
-- everything else stay as they were. Every other UPDATE changes nothing, as before; DELETE and TRUNCATE are untouched.
DROP RULE firm_invoice_no_update ON money.firm_invoice;
CREATE FUNCTION money.firm_invoice_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  cols constant text[] := ARRAY['description', 'description_sealed', 'basis'];
BEGIN
  IF app.scope_is_system()
     AND to_jsonb(NEW) - cols = to_jsonb(OLD) - cols
     AND OLD.description IS NOT NULL AND OLD.description_sealed IS NULL AND NEW.description IS NULL AND NEW.description_sealed IS NOT NULL
     AND (NEW.basis::text = OLD.basis::text
          OR (OLD.basis::jsonb ->> 'description' = OLD.description
              AND NOT NEW.basis::jsonb ? 'description'
              AND NEW.basis::jsonb ->> 'descriptionSealed' = replace(encode(NEW.description_sealed, 'base64'), E'\n', '')
              AND NEW.basis::jsonb - 'descriptionSealed' = OLD.basis::jsonb - 'description'
              -- jsonb forgets spacing and key order: with that one member cut out of each, the stored text is the same
              AND regexp_replace(NEW.basis::text, '"descriptionSealed":"[A-Za-z0-9+/=]*",?', '')
                  = regexp_replace(OLD.basis::text, '"description":"(?:[^"\\]|\\.)*",?', '')))
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER firm_invoice_sealed_once BEFORE UPDATE ON money.firm_invoice
  FOR EACH ROW EXECUTE FUNCTION money.firm_invoice_sealed_once();

-- The rows whose basis the sealing left as written, because its hash could not be verified from the sealed form: ids, never
-- a value. Added to, never changed, removed or emptied; a SYSTEM scope only, as the firm's ledger is.
CREATE TABLE money.plaintext_left_log (
  id          uuid PRIMARY KEY,
  -- the entrance billed, not an owner of the row: the firm's, as the invoice is
  billed_entrance_id uuid NOT NULL REFERENCES registry.entrance(id),
  what        text NOT NULL CHECK (what = 'money.firm_invoice.basis'),
  row_id      uuid NOT NULL,
  left_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (what, row_id)
);
CREATE FUNCTION money.plaintext_left_log_is_kept() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'money.plaintext_left_log is added to, never changed (PM-SEC-004)';
END $$;
CREATE TRIGGER plaintext_left_log_no_change BEFORE UPDATE OR DELETE ON money.plaintext_left_log
  FOR EACH ROW EXECUTE FUNCTION money.plaintext_left_log_is_kept();
CREATE TRIGGER plaintext_left_log_no_truncate BEFORE TRUNCATE ON money.plaintext_left_log
  FOR EACH STATEMENT EXECUTE FUNCTION money.plaintext_left_log_is_kept();
REVOKE ALL ON money.plaintext_left_log FROM domuvai_scoped;
ALTER TABLE money.plaintext_left_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE money.plaintext_left_log FORCE ROW LEVEL SECURITY;
CREATE POLICY left_log_system_only ON money.plaintext_left_log
  USING (app.scope_is_system()) WITH CHECK (app.scope_is_system());
