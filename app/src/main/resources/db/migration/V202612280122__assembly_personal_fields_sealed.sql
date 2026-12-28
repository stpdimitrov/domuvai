-- SEC10-08 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). The personal fields of assembly are stored only sealed, through
-- the field cipher, under the entrance's own key: who keeps a paper decision's original and a protocol's original, a
-- lawyer's bar registration, why a vote was corrected, why the controller's report left an agenda. Nothing looks a row up
-- by any of them, so no blind index is kept. New writes leave the plaintext columns NULL; a later slice drops them.
ALTER TABLE assembly.paper_decision ADD COLUMN custodian_sealed bytea;
ALTER TABLE assembly.paper_decision ALTER COLUMN custodian DROP NOT NULL;
ALTER TABLE assembly.protocol_archive ADD COLUMN custodian_sealed bytea;
ALTER TABLE assembly.protocol_archive ALTER COLUMN custodian DROP NOT NULL;
ALTER TABLE assembly.proxy ADD COLUMN bar_registration_sealed bytea;
ALTER TABLE assembly.vote ADD COLUMN correction_sealed bytea;
ALTER TABLE assembly.agenda_removal ADD COLUMN reason_sealed bytea;
ALTER TABLE assembly.agenda_removal ALTER COLUMN reason DROP NOT NULL;

-- each value is held one way, exactly: in plaintext (a row written before this file) or sealed. A sealed value is 33
-- bytes beside the plaintext's UTF-8 (FieldCipher), so 34 is the shortest, and a limit of n characters is 4n + 33.
ALTER TABLE assembly.paper_decision
  ADD CONSTRAINT paper_decision_custodian_one_way CHECK ((custodian IS NULL) <> (custodian_sealed IS NULL)),
  ADD CONSTRAINT paper_decision_custodian_sealed_length CHECK (octet_length(custodian_sealed) BETWEEN 34 AND 2033);
ALTER TABLE assembly.protocol_archive
  ADD CONSTRAINT protocol_archive_custodian_one_way CHECK ((custodian IS NULL) <> (custodian_sealed IS NULL)),
  ADD CONSTRAINT protocol_archive_custodian_sealed_length CHECK (octet_length(custodian_sealed) >= 34);
ALTER TABLE assembly.agenda_removal
  ADD CONSTRAINT agenda_removal_reason_one_way CHECK ((reason IS NULL) <> (reason_sealed IS NULL)),
  ADD CONSTRAINT agenda_removal_reason_sealed_length CHECK (octet_length(reason_sealed) >= 34);

-- a bar registration is stated with a lawyer's authorisation and only with one (PM-GA-011), one way or the other. NOT
-- VALID as before: a lawyer's proxy registered before PM-GA-011 states none.
ALTER TABLE assembly.proxy DROP CONSTRAINT proxy_bar_registration_with_a_lawyers_authorisation;
ALTER TABLE assembly.proxy
  ADD CONSTRAINT proxy_bar_registration_one_way CHECK (num_nonnulls(bar_registration, bar_registration_sealed) <= 1),
  ADD CONSTRAINT proxy_bar_registration_sealed_length CHECK (octet_length(bar_registration_sealed) BETWEEN 34 AND 289);
ALTER TABLE assembly.proxy ADD CONSTRAINT proxy_bar_registration_with_a_lawyers_authorisation
  CHECK ((form = 'LAWYER_AUTHORISATION') = (num_nonnulls(bar_registration, bar_registration_sealed) > 0)) NOT VALID;

-- a correction says why and reverses the vote it corrects (PM-VOTE-014), the why held one way
ALTER TABLE assembly.vote DROP CONSTRAINT vote_correction_says_why;
ALTER TABLE assembly.vote
  ADD CONSTRAINT vote_correction_says_why CHECK (
    (reverses IS NULL) = (num_nonnulls(correction, correction_sealed) = 0)
    AND num_nonnulls(correction, correction_sealed) <= 1
    AND (correction IS NULL OR length(btrim(correction)) > 0)),
  ADD CONSTRAINT vote_correction_sealed_length CHECK (octet_length(correction_sealed) >= 34);

-- Rule: PM-SEC-004 — still append-only. The one change a row takes is the one-off sealing of a row written in plaintext
-- (DOMUVAI_SEAL_EXISTING=1): the value replaced by the sealed one, once, everything else as it was. Every other UPDATE is
-- answered as before, and DELETE and TRUNCATE stay as they were.
CREATE OR REPLACE FUNCTION assembly.paper_decision_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF to_jsonb(NEW) - 'custodian' - 'custodian_sealed' = to_jsonb(OLD) - 'custodian' - 'custodian_sealed'
       AND OLD.custodian IS NOT NULL AND OLD.custodian_sealed IS NULL AND NEW.custodian IS NULL AND NEW.custodian_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'assembly.paper_decision: a record is added once; it is not changed, removed or emptied' USING ERRCODE = 'check_violation';
END $$;

CREATE FUNCTION assembly.protocol_archive_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF to_jsonb(NEW) - 'custodian' - 'custodian_sealed' = to_jsonb(OLD) - 'custodian' - 'custodian_sealed'
       AND OLD.custodian IS NOT NULL AND OLD.custodian_sealed IS NULL AND NEW.custodian IS NULL AND NEW.custodian_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'protocol_archive: a record is added once; it is not changed, removed or emptied' USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER protocol_archive_kept ON assembly.protocol_archive;
CREATE TRIGGER protocol_archive_kept BEFORE UPDATE OR DELETE ON assembly.protocol_archive
  FOR EACH ROW EXECUTE FUNCTION assembly.protocol_archive_sealed_once();

CREATE FUNCTION assembly.agenda_removal_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF to_jsonb(NEW) - 'reason' - 'reason_sealed' = to_jsonb(OLD) - 'reason' - 'reason_sealed'
       AND OLD.reason IS NOT NULL AND OLD.reason_sealed IS NULL AND NEW.reason IS NULL AND NEW.reason_sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'assembly.agenda_removal is append-only (PM-GOV-007: why the controller''s report left an agenda is kept)';
END $$;
DROP TRIGGER agenda_removal_kept ON assembly.agenda_removal;
CREATE TRIGGER agenda_removal_kept BEFORE UPDATE OR DELETE ON assembly.agenda_removal
  FOR EACH ROW EXECUTE FUNCTION assembly.agenda_removal_sealed_once();

-- a vote's UPDATE changed nothing (vote_no_update); it still changes nothing but that one sealing
DROP RULE vote_no_update ON assembly.vote;
CREATE FUNCTION assembly.vote_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF to_jsonb(NEW) - 'correction' - 'correction_sealed' = to_jsonb(OLD) - 'correction' - 'correction_sealed'
     AND OLD.correction IS NOT NULL AND OLD.correction_sealed IS NULL AND NEW.correction IS NULL AND NEW.correction_sealed IS NOT NULL
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER vote_sealed_once BEFORE UPDATE ON assembly.vote
  FOR EACH ROW EXECUTE FUNCTION assembly.vote_sealed_once();
