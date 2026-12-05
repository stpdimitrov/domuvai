-- GA-STAY-02. Rules: PM-GA-024, PM-GA-025 — once a court's stay is lifted, the execution term resumes: the due day is
-- the task's due day plus the days the stays were in force (the owner's answer on #611, option 1). It is stored as its
-- own row, beside the task and never as an edit of it, by the lifting that left no stay of the task in force: the new
-- day, the stayed days added, how it was reached (basis, its SHA-256, the catalogue and the engine that computed it).
-- Once per lifting; never edited: an UPDATE or a DELETE changes nothing, and a TRUNCATE is refused.
CREATE TABLE assembly.execution_due_recomputed (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  task_id         uuid NOT NULL REFERENCES assembly.execution_task(id),
  lifting_id      uuid NOT NULL UNIQUE REFERENCES assembly.execution_court_act(id),
  due_on          date NOT NULL,
  stayed_days     integer NOT NULL CONSTRAINT execution_due_recomputed_days CHECK (stayed_days >= 0),
  basis           text NOT NULL,
  basis_hash      text NOT NULL,
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  recorded_at     timestamptz NOT NULL
);
CREATE INDEX execution_due_recomputed_by_entrance ON assembly.execution_due_recomputed (entrance_id);
CREATE RULE execution_due_recomputed_no_update AS ON UPDATE TO assembly.execution_due_recomputed DO INSTEAD NOTHING;
CREATE RULE execution_due_recomputed_no_delete AS ON DELETE TO assembly.execution_due_recomputed DO INSTEAD NOTHING;
CREATE FUNCTION assembly.execution_due_recomputed_keeps_its_days() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.execution_due_recomputed holds the day a decision is due once its stays were lifted, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER execution_due_recomputed_no_truncate BEFORE TRUNCATE ON assembly.execution_due_recomputed
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.execution_due_recomputed_keeps_its_days();
