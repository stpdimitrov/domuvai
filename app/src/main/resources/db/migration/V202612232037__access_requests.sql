-- MNT-07 — an owner is asked for access to their unit for works on the common parts; an asset never inspected owes one.
-- Rule: PM-MNT-004 — a request ties to a work order and names the unit (registry's id, read through its published API —
--   no foreign key into its tables), the purpose of the works, the day the notice was given (and its document, evidence's
--   id), the day the answer is due and the day access is needed; the notice period the due day was reached by, if the law
--   module held one. Its answer — granted, or refused with a reason — once; its escalation, once, when refused or unanswered.
-- Rule: PM-MNT-009 — an asset registered owes its first inspection: the compliance task raised at registration (compliance's id).
-- Rule: PM-PMC-007 — every table carries entrance_id and sits under the forced row-level security of RLS-03.

ALTER TABLE maintenance.asset ADD COLUMN first_inspection_task_id uuid UNIQUE;

CREATE TABLE maintenance.access_request (
  id                  uuid PRIMARY KEY,
  entrance_id         uuid NOT NULL REFERENCES registry.entrance(id),
  work_order_id       uuid NOT NULL,
  unit_id             uuid NOT NULL,
  purpose             text NOT NULL CHECK (purpose IN ('SURVEY', 'DESIGN', 'MEASUREMENT', 'CONSTRUCTION', 'INSTALLATION')),
  notice_given_on     date NOT NULL,
  notice_document_id  uuid,
  answer_due_on       date NOT NULL CHECK (answer_due_on >= notice_given_on),
  access_on           date NOT NULL CHECK (access_on >= answer_due_on),
  notice_period_days  integer CHECK (notice_period_days IS NULL OR notice_period_days >= 0),
  recorded_at         timestamptz NOT NULL,
  acted_by            uuid REFERENCES registry.party(id),
  UNIQUE (id, entrance_id),
  FOREIGN KEY (work_order_id, entrance_id) REFERENCES maintenance.work_order (id, entrance_id)
);

CREATE TABLE maintenance.access_answer (
  request_id      uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL,
  answer          text NOT NULL CHECK (answer IN ('GRANTED', 'REFUSED')),
  refusal_reason  text CHECK ((answer = 'REFUSED') = (refusal_reason IS NOT NULL) AND (refusal_reason IS NULL OR (btrim(refusal_reason) <> '' AND char_length(refusal_reason) <= 1000))),
  answered_on     date NOT NULL,
  recorded_at     timestamptz NOT NULL,
  acted_by        uuid REFERENCES registry.party(id),
  FOREIGN KEY (request_id, entrance_id) REFERENCES maintenance.access_request (id, entrance_id)
);

CREATE TABLE maintenance.access_escalation (
  request_id    uuid PRIMARY KEY,
  entrance_id   uuid NOT NULL,
  escalated_on  date NOT NULL,
  note          text NOT NULL CHECK (btrim(note) <> '' AND char_length(note) <= 1000),
  document_id   uuid,
  recorded_at   timestamptz NOT NULL,
  acted_by      uuid REFERENCES registry.party(id),
  FOREIGN KEY (request_id, entrance_id) REFERENCES maintenance.access_request (id, entrance_id)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['access_request', 'access_answer', 'access_escalation'] LOOP
    EXECUTE format('GRANT SELECT, INSERT ON maintenance.%I TO domuvai_scoped', t);
    EXECUTE format('REVOKE UPDATE, DELETE ON maintenance.%I FROM domuvai_scoped', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON maintenance.%I FOR EACH ROW EXECUTE FUNCTION maintenance.entries_are_kept()', t || '_kept', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON maintenance.%I FOR EACH STATEMENT EXECUTE FUNCTION maintenance.entries_are_kept()', t || '_not_emptied', t);
    EXECUTE format('ALTER TABLE maintenance.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE maintenance.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON maintenance.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
