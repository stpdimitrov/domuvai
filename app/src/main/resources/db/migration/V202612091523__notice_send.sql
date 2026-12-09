-- GA-08. Rules: PM-GA-008, PM-SYS-007 — an electronic send of an assembly's notice (email, portal, SMS): delivery evidence
-- beside the posting act, never instead of it. A send names the posting act it accompanies, so none exists before the
-- notice is posted; it never changes the assembly's state. Entered by the party the sign-in is tied to, under its
-- Idempotency-Key (PM-SYS-014), never edited: an UPDATE or a DELETE changes nothing, and a TRUNCATE is refused.
ALTER TABLE assembly.vote_request_key DROP CONSTRAINT vote_request_key_operation_check;
ALTER TABLE assembly.vote_request_key ADD CONSTRAINT vote_request_key_operation_check
  CHECK (operation IN ('RECORD_VOTE', 'ENTER_ABSENTEE_BALLOT', 'REGISTER_PROXY', 'RECORD_ATTENDANCE', 'RECORD_PAPER_DECISION',
                       'CLOSE_ITEM', 'MERGE_ABSENTEE', 'POST_PROTOCOL', 'ENTER_COURT_ACT', 'POST_PAPER_PROTOCOL', 'RECORD_NOTICE_SEND'));

CREATE TABLE assembly.notice_send (
  id                 uuid PRIMARY KEY,
  entrance_id        uuid NOT NULL REFERENCES registry.entrance(id),
  assembly_id        uuid NOT NULL REFERENCES assembly.assembly(id),
  notice_posting_id  uuid NOT NULL REFERENCES assembly.notice_posting(id),
  channel            text NOT NULL CHECK (channel IN ('EMAIL', 'PORTAL', 'SMS')),
  sent_at            timestamptz NOT NULL,
  recipient_count    integer NOT NULL CONSTRAINT notice_send_reaches_somebody CHECK (recipient_count > 0),
  recorded_by        uuid NOT NULL REFERENCES registry.party(id),
  login_issuer       text NOT NULL,
  login_subject      text NOT NULL,
  recorded_at        timestamptz NOT NULL,
  request_key_id     uuid NOT NULL UNIQUE REFERENCES assembly.vote_request_key(id),
  CONSTRAINT notice_send_not_in_advance CHECK (sent_at <= recorded_at)
);
CREATE INDEX notice_send_by_posting ON assembly.notice_send (notice_posting_id);
CREATE RULE notice_send_no_update AS ON UPDATE TO assembly.notice_send DO INSTEAD NOTHING;
CREATE RULE notice_send_no_delete AS ON DELETE TO assembly.notice_send DO INSTEAD NOTHING;
CREATE FUNCTION assembly.notice_send_keeps_its_evidence() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.notice_send is evidence of delivery, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER notice_send_no_truncate BEFORE TRUNCATE ON assembly.notice_send
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.notice_send_keeps_its_evidence();
