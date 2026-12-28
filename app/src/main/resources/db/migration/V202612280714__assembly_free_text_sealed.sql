-- SEC10-16 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). Assembly's free text that may name a person (#1371, #1372) is
-- stored only sealed, under the entrance's own key: a paper decision's text and why it was corrected, why an agenda item
-- is necessary, why a meeting is urgent. New writes leave the plaintext columns NULL; a later slice drops them.
ALTER TABLE assembly.paper_decision ADD COLUMN decision_text_sealed bytea;
ALTER TABLE assembly.paper_decision ALTER COLUMN decision_text DROP NOT NULL;
ALTER TABLE assembly.paper_decision ADD COLUMN correction_reason_sealed bytea;
ALTER TABLE assembly.agenda_item ADD COLUMN necessary_reason_sealed bytea;
ALTER TABLE assembly.assembly ADD COLUMN urgency_reason_sealed bytea;

-- each value is held one way; a sealed one is 33 bytes beside the plaintext's UTF-8 (FieldCipher)
ALTER TABLE assembly.paper_decision
  ADD CONSTRAINT paper_decision_decision_text_one_way CHECK ((decision_text IS NULL) <> (decision_text_sealed IS NULL)),
  ADD CONSTRAINT paper_decision_decision_text_sealed_length CHECK (octet_length(decision_text_sealed) BETWEEN 34 AND 40033),
  ADD CONSTRAINT paper_decision_correction_reason_sealed_length CHECK (octet_length(correction_reason_sealed) BETWEEN 34 AND 40033);
ALTER TABLE assembly.paper_decision DROP CONSTRAINT paper_decision_correction_whole;
ALTER TABLE assembly.paper_decision ADD CONSTRAINT paper_decision_correction_whole CHECK (
  (supersedes IS NULL) = (num_nonnulls(correction_reason, correction_reason_sealed) = 0)
  AND num_nonnulls(correction_reason, correction_reason_sealed) <= 1
  AND (correction_reason IS NULL OR btrim(correction_reason) <> ''));

ALTER TABLE assembly.agenda_item
  ADD CONSTRAINT agenda_item_necessary_reason_one_way CHECK (num_nonnulls(necessary_reason, necessary_reason_sealed) <= 1),
  ADD CONSTRAINT agenda_item_necessary_reason_sealed_length CHECK (octet_length(necessary_reason_sealed) >= 34),
  ADD CONSTRAINT agenda_item_necessary_sealed_works CHECK (necessary_reason_sealed IS NULL OR item_type IN ('MAJOR_REPAIR', 'MAJOR_RENEWAL'));

ALTER TABLE assembly.assembly DROP CONSTRAINT assembly_urgency_recorded;
ALTER TABLE assembly.assembly
  ADD CONSTRAINT assembly_urgency_recorded CHECK (
    urgent = (num_nonnulls(urgency_reason, urgency_reason_sealed) > 0)
    AND num_nonnulls(urgency_reason, urgency_reason_sealed) <= 1
    AND (urgency_reason IS NULL OR urgency_reason ~ '\S')),
  ADD CONSTRAINT assembly_urgency_reason_sealed_length CHECK (octet_length(urgency_reason_sealed) >= 34);

-- Rule: PM-SEC-004, PM-SEC-010 — a paper decision is still append-only. The one change it takes is the one-off sealing,
-- in the SYSTEM scope only: a plaintext value replaced by its sealed one, once, everything else as it was (basis and
-- basis_hash with it). DELETE and TRUNCATE stay refused.
CREATE OR REPLACE FUNCTION assembly.paper_decision_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE kept jsonb; was jsonb; now_ jsonb; col text; changed boolean := false;
BEGIN
  IF TG_OP = 'UPDATE' AND app.scope_is_system() THEN
    kept := to_jsonb(OLD); was := to_jsonb(OLD); now_ := to_jsonb(NEW);
    FOREACH col IN ARRAY ARRAY['custodian', 'decision_text', 'correction_reason'] LOOP
      IF was ->> col IS NOT NULL AND was ->> (col || '_sealed') IS NULL
         AND now_ ->> col IS NULL AND now_ ->> (col || '_sealed') IS NOT NULL THEN
        kept := kept || jsonb_build_object(col, NULL, col || '_sealed', now_ -> (col || '_sealed'));
        changed := true;
      END IF;
    END LOOP;
    IF changed AND now_ = kept THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'assembly.paper_decision: a record is added once; it is not changed, removed or emptied' USING ERRCODE = 'check_violation';
END $$;

-- Rule: PM-SEC-004 — the paper decisions whose hashed basis keeps plaintext written before it was sealed: the run, its
-- time, the row. Ids only, never a value. Insert-only.
CREATE TABLE assembly.plaintext_kept_log (
  id          uuid PRIMARY KEY,
  run_id      uuid NOT NULL,
  run_at      timestamptz NOT NULL,
  entrance_id uuid NOT NULL REFERENCES registry.entrance (id),
  what        text NOT NULL CHECK (what = 'assembly.paper_decision.basis'),
  row_id      uuid NOT NULL,
  CONSTRAINT plaintext_kept_log_once UNIQUE (what, row_id),
  CONSTRAINT plaintext_kept_log_of_its_entrance FOREIGN KEY (row_id, entrance_id) REFERENCES assembly.paper_decision (id, entrance_id)
);
CREATE FUNCTION assembly.plaintext_kept_log_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.plaintext_kept_log is insert-only' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER plaintext_kept_log_no_change BEFORE UPDATE OR DELETE ON assembly.plaintext_kept_log
  FOR EACH ROW EXECUTE FUNCTION assembly.plaintext_kept_log_is_kept();
CREATE TRIGGER plaintext_kept_log_no_truncate BEFORE TRUNCATE ON assembly.plaintext_kept_log
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.plaintext_kept_log_is_kept();
-- Rule: PM-PMC-007, PM-PMC-008 — RLS by entrance_id, as every assembly table that carries it (RLS-03).
ALTER TABLE assembly.plaintext_kept_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE assembly.plaintext_kept_log FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON assembly.plaintext_kept_log
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
GRANT SELECT, INSERT ON assembly.plaintext_kept_log TO domuvai_scoped;
