-- GA-20b. Rules: PM-GA-020, PM-SYS-013 — the posting of a paper decision's protocol: the notice that the minutes were
-- drawn up, posted at a visible, publicly accessible place, and the act that starts the time to seek annulment. As a
-- sitting's protocol posting is (assembly.protocol_posting), entered once per paper decision, by the party the sign-in
-- is tied to, under its Idempotency-Key (PM-SYS-014), never edited: an UPDATE or a DELETE changes nothing, and a
-- TRUNCATE is refused. The place is required: there is no row entered before it was asked.
ALTER TABLE assembly.vote_request_key DROP CONSTRAINT vote_request_key_operation_check;
ALTER TABLE assembly.vote_request_key ADD CONSTRAINT vote_request_key_operation_check
  CHECK (operation IN ('RECORD_VOTE', 'ENTER_ABSENTEE_BALLOT', 'REGISTER_PROXY', 'RECORD_ATTENDANCE', 'RECORD_PAPER_DECISION',
                       'CLOSE_ITEM', 'MERGE_ABSENTEE', 'POST_PROTOCOL', 'ENTER_COURT_ACT', 'POST_PAPER_PROTOCOL'));

CREATE TABLE assembly.paper_protocol_posting (
  id                 uuid PRIMARY KEY,
  entrance_id        uuid NOT NULL REFERENCES registry.entrance(id),
  paper_decision_id  uuid NOT NULL REFERENCES assembly.paper_decision(id),
  posted_on          date NOT NULL,
  place              text NOT NULL CONSTRAINT paper_protocol_posting_place_named CHECK (btrim(place) <> ''),
  posted_by          uuid NOT NULL REFERENCES registry.party(id),
  login_issuer       text NOT NULL,
  login_subject      text NOT NULL,
  recorded_at        timestamptz NOT NULL,
  request_key_id     uuid NOT NULL UNIQUE REFERENCES assembly.vote_request_key(id),
  CONSTRAINT paper_protocol_posting_once UNIQUE (paper_decision_id)
);
CREATE RULE paper_protocol_posting_no_update AS ON UPDATE TO assembly.paper_protocol_posting DO INSTEAD NOTHING;
CREATE RULE paper_protocol_posting_no_delete AS ON DELETE TO assembly.paper_protocol_posting DO INSTEAD NOTHING;
CREATE FUNCTION assembly.paper_protocol_posting_keeps_its_acts() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.paper_protocol_posting starts the time to seek annulment, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER paper_protocol_posting_no_truncate BEFORE TRUNCATE ON assembly.paper_protocol_posting
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.paper_protocol_posting_keeps_its_acts();
