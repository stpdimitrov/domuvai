-- SYS-11. Rule: PM-SYS-011 — a nightly sweep materialises the statutory tasks of each entrance. Each run is recorded:
-- the input the staleness watchdog reads (STAGE1-ADDENDUM §3).
CREATE TABLE compliance.sweep_run (
  id           uuid PRIMARY KEY,
  swept_on     date NOT NULL,
  started_at   timestamptz NOT NULL,
  finished_at  timestamptz NOT NULL,
  entrances    integer NOT NULL CHECK (entrances >= 0),
  raised       integer NOT NULL CHECK (raised >= 0),
  met          integer NOT NULL CHECK (met >= 0),
  failed       integer NOT NULL CHECK (failed >= 0)
);

-- A statutory task, raised once per entrance, rule and subject (Rule: PM-GA-001 — the calendar year), with its due day
-- and how it was reached (basis, its SHA-256, the catalogue and the engine). Its state is derived on the day asked.
CREATE TABLE compliance.statutory_task (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  rule_id         text NOT NULL CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  subject         text NOT NULL CHECK (subject ~ '\S' AND char_length(subject) <= 200),
  due_on          date NOT NULL,
  basis           text NOT NULL,
  basis_hash      text NOT NULL,
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  raised_at       timestamptz NOT NULL,
  CONSTRAINT statutory_task_once UNIQUE (entrance_id, rule_id, subject)
);

-- A task found met by a later sweep, once, with what showed it.
CREATE TABLE compliance.statutory_task_met (
  task_id      uuid PRIMARY KEY REFERENCES compliance.statutory_task(id),
  met_on       date NOT NULL,
  basis        text NOT NULL,
  recorded_at  timestamptz NOT NULL
);

-- Append-only, as compliance.precondition_deviation is: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE RULE sweep_run_no_update AS ON UPDATE TO compliance.sweep_run DO INSTEAD NOTHING;
CREATE RULE sweep_run_no_delete AS ON DELETE TO compliance.sweep_run DO INSTEAD NOTHING;
CREATE RULE statutory_task_no_update AS ON UPDATE TO compliance.statutory_task DO INSTEAD NOTHING;
CREATE RULE statutory_task_no_delete AS ON DELETE TO compliance.statutory_task DO INSTEAD NOTHING;
CREATE RULE statutory_task_met_no_update AS ON UPDATE TO compliance.statutory_task_met DO INSTEAD NOTHING;
CREATE RULE statutory_task_met_no_delete AS ON DELETE TO compliance.statutory_task_met DO INSTEAD NOTHING;
CREATE FUNCTION compliance.sweep_keeps_its_records() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'what the compliance sweep raised is a record and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER sweep_run_no_truncate BEFORE TRUNCATE ON compliance.sweep_run
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.sweep_keeps_its_records();
CREATE TRIGGER statutory_task_no_truncate BEFORE TRUNCATE ON compliance.statutory_task
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.sweep_keeps_its_records();
CREATE TRIGGER statutory_task_met_no_truncate BEFORE TRUNCATE ON compliance.statutory_task_met
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.sweep_keeps_its_records();
