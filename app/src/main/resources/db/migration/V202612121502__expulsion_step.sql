-- DEBT-05. Rules: PM-DEBT-005, PM-VOTE-006 — the execution of a passed expulsion (чл. 38 ал. 3 ЗУЕС): the written
-- warning under чл. 45 ал. 2 ЗС, given to the person the decision names and evidenced by a stored document, then the
-- court filing (the day, the court, the case reference) that attaches that warning. Each once per decision; a filing
-- names the warning of the same decision. Entered under an Idempotency-Key (PM-SYS-014), never edited: an UPDATE or a
-- DELETE changes nothing, and a TRUNCATE is refused.
ALTER TABLE assembly.vote_request_key DROP CONSTRAINT vote_request_key_operation_check;
ALTER TABLE assembly.vote_request_key ADD CONSTRAINT vote_request_key_operation_check
  CHECK (operation IN ('RECORD_VOTE', 'ENTER_ABSENTEE_BALLOT', 'REGISTER_PROXY', 'RECORD_ATTENDANCE', 'RECORD_PAPER_DECISION',
                       'CLOSE_ITEM', 'MERGE_ABSENTEE', 'POST_PROTOCOL', 'ENTER_COURT_ACT', 'POST_PAPER_PROTOCOL', 'RECORD_NOTICE_SEND',
                       'RECORD_EXPULSION_STEP'));

CREATE TABLE assembly.expulsion_step (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  decision_id      uuid NOT NULL REFERENCES assembly.decision(id),
  kind             text NOT NULL CONSTRAINT expulsion_step_kind CHECK (kind IN ('WARNING', 'FILING')),
  acted_on         date NOT NULL,
  warned_party_id  uuid,
  document_id      uuid,
  document_hash    text CONSTRAINT expulsion_step_document_hash CHECK (document_hash ~ '^[0-9a-f]{64}$'),
  court            text,
  case_reference   text,
  warning_id       uuid,
  basis            text NOT NULL,
  basis_hash       text NOT NULL,
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  entered_by       uuid NOT NULL,
  login_issuer     text NOT NULL,
  login_subject    text NOT NULL,
  recorded_at      timestamptz NOT NULL,
  request_key_id   uuid NOT NULL UNIQUE REFERENCES assembly.vote_request_key(id),
  CONSTRAINT expulsion_step_once UNIQUE (decision_id, kind),
  CONSTRAINT expulsion_step_of_decision UNIQUE (id, decision_id),
  CONSTRAINT expulsion_filing_attaches_its_warning FOREIGN KEY (warning_id, decision_id) REFERENCES assembly.expulsion_step (id, decision_id),
  CONSTRAINT expulsion_warning_complete CHECK (kind <> 'WARNING' OR (warned_party_id IS NOT NULL AND document_id IS NOT NULL
    AND document_hash IS NOT NULL AND court IS NULL AND case_reference IS NULL AND warning_id IS NULL)),
  CONSTRAINT expulsion_filing_complete CHECK (kind <> 'FILING' OR (warning_id IS NOT NULL AND btrim(court) <> ''
    AND btrim(case_reference) <> '' AND warned_party_id IS NULL AND document_id IS NULL AND document_hash IS NULL))
);
CREATE RULE expulsion_step_no_update AS ON UPDATE TO assembly.expulsion_step DO INSTEAD NOTHING;
CREATE RULE expulsion_step_no_delete AS ON DELETE TO assembly.expulsion_step DO INSTEAD NOTHING;
CREATE FUNCTION assembly.expulsion_step_keeps_its_acts() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.expulsion_step holds the execution of an expulsion, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER expulsion_step_no_truncate BEFORE TRUNCATE ON assembly.expulsion_step
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.expulsion_step_keeps_its_acts();
