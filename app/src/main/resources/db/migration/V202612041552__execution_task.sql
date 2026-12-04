-- GA-EXEC-01b. Rule: PM-GA-025 — a decision is executed within the term it states, or within the law's days from its
-- announcement. The term a decision states is a calendar date entered as its item is closed: nullable, as most state
-- none and the decisions stored before it was asked have none; never edited, as the rest of the decision.
ALTER TABLE assembly.decision ADD COLUMN stated_term date;

-- One execution task per adopted decision, opened as its assembly's protocol is posted (the announcement), in the same
-- transaction: its due day and how it was reached (basis, its SHA-256, the catalogue and the engine that computed it).
-- Once per decision; never edited: an UPDATE or a DELETE changes nothing, and a TRUNCATE is refused.
CREATE TABLE assembly.execution_task (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  assembly_id     uuid NOT NULL REFERENCES assembly.assembly(id),
  decision_id     uuid NOT NULL REFERENCES assembly.decision(id),
  posting_id      uuid NOT NULL REFERENCES assembly.protocol_posting(id),
  due_on          date NOT NULL,
  basis           text NOT NULL,
  basis_hash      text NOT NULL,
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  recorded_at     timestamptz NOT NULL,
  CONSTRAINT execution_task_once_per_decision UNIQUE (decision_id)
);
CREATE RULE execution_task_no_update AS ON UPDATE TO assembly.execution_task DO INSTEAD NOTHING;
CREATE RULE execution_task_no_delete AS ON DELETE TO assembly.execution_task DO INSTEAD NOTHING;
CREATE FUNCTION assembly.execution_task_keeps_its_acts() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.execution_task holds what an assembly decided to execute, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER execution_task_no_truncate BEFORE TRUNCATE ON assembly.execution_task
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.execution_task_keeps_its_acts();
