-- SEC10-11 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). The personal fields of maintenance are stored only sealed,
-- through the field cipher, under the entrance's own key: a joint meeting's representatives, contractors, inspectors and a
-- passport's issuer, and the free text about a defect, a violation, a refused access or a programme stage. Nothing looks a
-- row up by any of them, so no blind index is kept. New writes leave the plaintext columns NULL; a later slice drops them.
ALTER TABLE maintenance.joint_meeting_representative ADD COLUMN name_sealed bytea;
ALTER TABLE maintenance.joint_meeting_representative ALTER COLUMN name DROP NOT NULL;
ALTER TABLE maintenance.asset_contract ADD COLUMN contractor_sealed bytea;
ALTER TABLE maintenance.asset_contract ALTER COLUMN contractor DROP NOT NULL;
ALTER TABLE maintenance.asset_inspection ADD COLUMN inspector_sealed bytea;
ALTER TABLE maintenance.asset_inspection ALTER COLUMN inspector DROP NOT NULL;
ALTER TABLE maintenance.work_quote ADD COLUMN contractor_sealed bytea;
ALTER TABLE maintenance.work_quote ALTER COLUMN contractor DROP NOT NULL;
ALTER TABLE maintenance.work_completion ADD COLUMN contractor_sealed bytea;
ALTER TABLE maintenance.work_completion ALTER COLUMN contractor DROP NOT NULL;
ALTER TABLE maintenance.defect_report ADD COLUMN description_sealed bytea;
ALTER TABLE maintenance.defect_report ALTER COLUMN description DROP NOT NULL;
ALTER TABLE maintenance.violation ADD COLUMN description_sealed bytea;
ALTER TABLE maintenance.violation ALTER COLUMN description DROP NOT NULL;
ALTER TABLE maintenance.violation_step ADD COLUMN note_sealed bytea;
ALTER TABLE maintenance.access_answer ADD COLUMN refusal_reason_sealed bytea;
ALTER TABLE maintenance.access_escalation ADD COLUMN note_sealed bytea;
ALTER TABLE maintenance.access_escalation ALTER COLUMN note DROP NOT NULL;
ALTER TABLE maintenance.energy_programme_stage ADD COLUMN note_sealed bytea;
ALTER TABLE maintenance.technical_passport ADD COLUMN issuer_sealed bytea;
ALTER TABLE maintenance.technical_passport ALTER COLUMN issuer DROP NOT NULL;

-- each value is held one way, exactly: in plaintext (a row written before this file) or sealed; an optional one at most
-- one way. A sealed value is 33 bytes beside the plaintext's UTF-8 (FieldCipher), so 34 is the shortest, and a limit of n
-- characters is 4n + 33.
ALTER TABLE maintenance.joint_meeting_representative
  ADD CONSTRAINT joint_meeting_representative_name_one_way CHECK (num_nonnulls(name, name_sealed) = 1),
  ADD CONSTRAINT joint_meeting_representative_name_sealed_length CHECK (octet_length(name_sealed) BETWEEN 34 AND 833);
ALTER TABLE maintenance.asset_contract
  ADD CONSTRAINT asset_contract_contractor_one_way CHECK (num_nonnulls(contractor, contractor_sealed) = 1),
  ADD CONSTRAINT asset_contract_contractor_sealed_length CHECK (octet_length(contractor_sealed) BETWEEN 34 AND 833);
ALTER TABLE maintenance.asset_inspection
  ADD CONSTRAINT asset_inspection_inspector_one_way CHECK (num_nonnulls(inspector, inspector_sealed) = 1),
  ADD CONSTRAINT asset_inspection_inspector_sealed_length CHECK (octet_length(inspector_sealed) BETWEEN 34 AND 833);
ALTER TABLE maintenance.work_quote
  ADD CONSTRAINT work_quote_contractor_one_way CHECK (num_nonnulls(contractor, contractor_sealed) = 1),
  ADD CONSTRAINT work_quote_contractor_sealed_length CHECK (octet_length(contractor_sealed) BETWEEN 34 AND 833);
ALTER TABLE maintenance.work_completion
  ADD CONSTRAINT work_completion_contractor_one_way CHECK (num_nonnulls(contractor, contractor_sealed) = 1),
  ADD CONSTRAINT work_completion_contractor_sealed_length CHECK (octet_length(contractor_sealed) BETWEEN 34 AND 833);
ALTER TABLE maintenance.defect_report
  ADD CONSTRAINT defect_report_description_one_way CHECK (num_nonnulls(description, description_sealed) = 1),
  ADD CONSTRAINT defect_report_description_sealed_length CHECK (octet_length(description_sealed) BETWEEN 34 AND 8033);
ALTER TABLE maintenance.violation
  ADD CONSTRAINT violation_description_one_way CHECK (num_nonnulls(description, description_sealed) = 1),
  ADD CONSTRAINT violation_description_sealed_length CHECK (octet_length(description_sealed) BETWEEN 34 AND 8033);
ALTER TABLE maintenance.violation_step
  ADD CONSTRAINT violation_step_note_one_way CHECK (num_nonnulls(note, note_sealed) <= 1),
  ADD CONSTRAINT violation_step_note_sealed_length CHECK (octet_length(note_sealed) BETWEEN 34 AND 4033);
ALTER TABLE maintenance.access_answer
  ADD CONSTRAINT access_answer_refusal_reason_sealed_length CHECK (octet_length(refusal_reason_sealed) BETWEEN 34 AND 4033);
ALTER TABLE maintenance.access_escalation
  ADD CONSTRAINT access_escalation_note_one_way CHECK (num_nonnulls(note, note_sealed) = 1),
  ADD CONSTRAINT access_escalation_note_sealed_length CHECK (octet_length(note_sealed) BETWEEN 34 AND 4033);
ALTER TABLE maintenance.energy_programme_stage
  ADD CONSTRAINT energy_programme_stage_note_one_way CHECK (num_nonnulls(note, note_sealed) <= 1),
  ADD CONSTRAINT energy_programme_stage_note_sealed_length CHECK (octet_length(note_sealed) BETWEEN 34 AND 4033);
ALTER TABLE maintenance.technical_passport
  ADD CONSTRAINT technical_passport_issuer_one_way CHECK (num_nonnulls(issuer, issuer_sealed) = 1),
  ADD CONSTRAINT technical_passport_issuer_sealed_length CHECK (octet_length(issuer_sealed) BETWEEN 34 AND 833);

-- a refusal states its reason, and only a refusal does (PM-MNT-004), the reason held one way
ALTER TABLE maintenance.access_answer DROP CONSTRAINT access_answer_check;
ALTER TABLE maintenance.access_answer ADD CONSTRAINT access_answer_refusal_says_why CHECK (
  (answer = 'REFUSED') = (num_nonnulls(refusal_reason, refusal_reason_sealed) > 0)
  AND num_nonnulls(refusal_reason, refusal_reason_sealed) <= 1
  AND (refusal_reason IS NULL OR (btrim(refusal_reason) <> '' AND char_length(refusal_reason) <= 1000)));

-- Rule: PM-SEC-004 — still append-only. The one change a row takes is the one-off sealing of a row written in plaintext
-- (DOMUVAI_SEAL_EXISTING=1): the value replaced by the sealed one, once, everything else as it was. Every other UPDATE is
-- answered as before, and DELETE and TRUNCATE stay as they were. The scoped role of a request never held UPDATE here.
CREATE FUNCTION maintenance.sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE plain text := TG_ARGV[0]; sealed text := TG_ARGV[0] || '_sealed';
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF to_jsonb(NEW) - plain - sealed = to_jsonb(OLD) - plain - sealed
       AND to_jsonb(OLD) ->> plain IS NOT NULL AND to_jsonb(OLD) ->> sealed IS NULL
       AND to_jsonb(NEW) ->> plain IS NULL AND to_jsonb(NEW) ->> sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'maintenance.%: append-only — a record is added once; it is not changed, removed or emptied', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;

DO $$
DECLARE t text; c text;
BEGIN
  FOR t, c IN SELECT * FROM (VALUES
    ('joint_meeting_representative', 'name'), ('asset_contract', 'contractor'), ('asset_inspection', 'inspector'),
    ('work_quote', 'contractor'), ('work_completion', 'contractor'), ('defect_report', 'description'),
    ('violation', 'description'), ('violation_step', 'note'), ('access_answer', 'refusal_reason'),
    ('access_escalation', 'note'), ('energy_programme_stage', 'note'), ('technical_passport', 'issuer')) AS sealed_fields
  LOOP
    EXECUTE format('DROP TRIGGER %I ON maintenance.%I', t || '_kept', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON maintenance.%I FOR EACH ROW EXECUTE FUNCTION maintenance.sealed_once(%L)', t || '_kept', t, c);
  END LOOP;
END $$;
