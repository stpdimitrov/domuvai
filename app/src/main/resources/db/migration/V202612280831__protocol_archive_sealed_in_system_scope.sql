-- SEC10-16 — Rule: PM-SEC-004, PM-SEC-010 — a protocol archive record takes its one sealing update in the SYSTEM scope
-- only, as a paper decision does. Every other UPDATE and every DELETE stay refused.
CREATE OR REPLACE FUNCTION assembly.protocol_archive_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND app.scope_is_system() THEN
    IF to_jsonb(NEW) - 'custodian' - 'custodian_sealed' = to_jsonb(OLD) - 'custodian' - 'custodian_sealed'
       AND OLD.custodian IS NOT NULL AND OLD.custodian_sealed IS NULL AND NEW.custodian IS NULL AND NEW.custodian_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'protocol_archive: a record is added once; it is not changed, removed or emptied' USING ERRCODE = 'check_violation';
END $$;
