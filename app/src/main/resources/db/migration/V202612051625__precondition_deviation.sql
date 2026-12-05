-- Rule: PM-SYS-006 — a statutory precondition passed by a documented deviation: which precondition, why, who recorded
-- it and when, kept with the act it let through (the module that took it, the act, its id). Compliance keeps it and
-- lists it for the entrance; the acting module never writes here — it publishes compliance's DeviationTaken event.
-- Rule: PM-SEC-004 — append-only, as registry.book_disclosure is: an UPDATE or a DELETE changes nothing, a TRUNCATE is
-- refused. The same limit as there: the database's owner can still drop these guards, until the application connects
-- as a role of its own.
CREATE TABLE compliance.precondition_deviation (
  id            uuid PRIMARY KEY,
  entrance_id   uuid NOT NULL REFERENCES registry.entrance(id),
  module        text NOT NULL CHECK (module ~ '\S' AND char_length(module) <= 500),
  act           text NOT NULL CHECK (act ~ '\S' AND char_length(act) <= 500),
  act_id        uuid NOT NULL,
  precondition  text NOT NULL CHECK (precondition ~ '\S' AND char_length(precondition) <= 500),
  reason        text NOT NULL CHECK (reason ~ '\S' AND char_length(reason) <= 2000),
  recorded_by   uuid NOT NULL REFERENCES registry.party(id),
  recorded_at   timestamptz NOT NULL
);
CREATE INDEX precondition_deviation_entrance ON compliance.precondition_deviation (entrance_id, recorded_at);

CREATE RULE precondition_deviation_no_update AS ON UPDATE TO compliance.precondition_deviation DO INSTEAD NOTHING;
CREATE RULE precondition_deviation_no_delete AS ON DELETE TO compliance.precondition_deviation DO INSTEAD NOTHING;
CREATE FUNCTION compliance.precondition_deviation_keeps_its_records() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'a documented deviation is evidence and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER precondition_deviation_no_truncate BEFORE TRUNCATE ON compliance.precondition_deviation
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.precondition_deviation_keeps_its_records();
