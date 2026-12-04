-- GA-STAY-01. Rule: PM-GA-024 — filing a challenge does not suspend a decision's execution; a court's stay does. What a
-- court did about a decision is entered against its execution task, one row per act: a CHALLENGE filed (the court, the
-- case number, the day it was filed), a STAY ordered (the court, the case number, the day it was ordered), and the
-- LIFTING of a stay, entered later as its own row naming the stay it lifts (the order lifting it, and its day). A stay
-- is lifted once. Never edited: an UPDATE or a DELETE changes nothing, and a TRUNCATE is refused. Each row names the
-- keyed request that entered it (PM-SYS-014), in the assembly's one key space.
ALTER TABLE assembly.vote_request_key DROP CONSTRAINT vote_request_key_operation_check;
ALTER TABLE assembly.vote_request_key ADD CONSTRAINT vote_request_key_operation_check
  CHECK (operation IN ('RECORD_VOTE', 'ENTER_ABSENTEE_BALLOT', 'REGISTER_PROXY', 'RECORD_ATTENDANCE', 'RECORD_PAPER_DECISION',
                       'CLOSE_ITEM', 'MERGE_ABSENTEE', 'POST_PROTOCOL', 'ENTER_COURT_ACT'));

CREATE TABLE assembly.execution_court_act (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  task_id         uuid NOT NULL REFERENCES assembly.execution_task(id),
  kind            text NOT NULL CONSTRAINT execution_court_act_kind CHECK (kind IN ('CHALLENGE', 'STAY', 'LIFTING')),
  court           text NOT NULL CONSTRAINT execution_court_act_court_named CHECK (btrim(court) <> ''),
  case_number     text NOT NULL CONSTRAINT execution_court_act_case_named CHECK (btrim(case_number) <> ''),
  acted_on        date NOT NULL,
  lifts           uuid REFERENCES assembly.execution_court_act(id),
  entered_by      uuid NOT NULL,
  login_issuer    text NOT NULL,
  login_subject   text NOT NULL,
  recorded_at     timestamptz NOT NULL,
  request_key_id  uuid NOT NULL UNIQUE REFERENCES assembly.vote_request_key(id),
  CONSTRAINT execution_court_act_lifting_names_its_stay CHECK ((kind = 'LIFTING') = (lifts IS NOT NULL)),
  CONSTRAINT execution_stay_lifted_once UNIQUE (lifts)
);
CREATE INDEX execution_court_act_by_task ON assembly.execution_court_act (task_id);
CREATE RULE execution_court_act_no_update AS ON UPDATE TO assembly.execution_court_act DO INSTEAD NOTHING;
CREATE RULE execution_court_act_no_delete AS ON DELETE TO assembly.execution_court_act DO INSTEAD NOTHING;
CREATE FUNCTION assembly.execution_court_act_keeps_its_acts() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.execution_court_act holds what a court did about a decision, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER execution_court_act_no_truncate BEFORE TRUNCATE ON assembly.execution_court_act
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.execution_court_act_keeps_its_acts();
