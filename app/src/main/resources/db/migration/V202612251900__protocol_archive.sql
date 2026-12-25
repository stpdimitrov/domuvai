-- ASM-154. Rules: PM-GA-022, PM-DOC-007, PM-SEC-004 — where the paper original of a sitting's protocol is kept, and who
-- keeps it. A record per move: the latest stands, the earlier ones are the history; never changed, never removed. And
-- every read that served a custodian (a person's name), one row each. Both insert-only, as assembly.minutes_read is.
CREATE TABLE assembly.protocol_archive (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  assembly_id     uuid NOT NULL REFERENCES assembly.assembly(id),
  location        text NOT NULL CHECK (btrim(location) <> ''),
  custodian       text NOT NULL CHECK (btrim(custodian) <> ''),
  recorded_by     uuid NOT NULL REFERENCES registry.party(id),
  login_issuer    text NOT NULL,
  login_subject   text NOT NULL,
  recorded_at     timestamptz NOT NULL,
  request_key_id  uuid NOT NULL UNIQUE REFERENCES assembly.vote_request_key(id)
);
CREATE INDEX protocol_archive_of_assembly ON assembly.protocol_archive (assembly_id, recorded_at);

CREATE TABLE assembly.protocol_archive_read (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL,
  assembly_id     uuid NOT NULL,
  actor           uuid REFERENCES registry.party(id),
  login_issuer    text,
  login_subject   text,
  at              timestamptz NOT NULL,
  outcome         text NOT NULL CHECK (outcome IN ('SERVED','OPEN')),
  rule_id         text CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  CONSTRAINT protocol_archive_read_served_has_a_reader CHECK (outcome <> 'SERVED' OR actor IS NOT NULL OR login_subject IS NOT NULL),
  CONSTRAINT protocol_archive_read_open_is_nobody CHECK (outcome <> 'OPEN' OR (actor IS NULL AND login_subject IS NULL))
);
CREATE INDEX protocol_archive_read_entrance ON assembly.protocol_archive_read (entrance_id, at);

CREATE FUNCTION assembly.protocol_archive_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '%: a record is added once; it is not changed, removed or emptied', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER protocol_archive_kept BEFORE UPDATE OR DELETE ON assembly.protocol_archive
  FOR EACH ROW EXECUTE FUNCTION assembly.protocol_archive_is_kept();
CREATE TRIGGER protocol_archive_not_emptied BEFORE TRUNCATE ON assembly.protocol_archive
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.protocol_archive_is_kept();
CREATE TRIGGER protocol_archive_read_kept BEFORE UPDATE OR DELETE ON assembly.protocol_archive_read
  FOR EACH ROW EXECUTE FUNCTION assembly.protocol_archive_is_kept();
CREATE TRIGGER protocol_archive_read_not_emptied BEFORE TRUNCATE ON assembly.protocol_archive_read
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.protocol_archive_is_kept();

ALTER TABLE assembly.vote_request_key DROP CONSTRAINT vote_request_key_operation_check;
ALTER TABLE assembly.vote_request_key ADD CONSTRAINT vote_request_key_operation_check
  CHECK (operation IN ('RECORD_VOTE', 'ENTER_ABSENTEE_BALLOT', 'REGISTER_PROXY', 'RECORD_ATTENDANCE', 'RECORD_PAPER_DECISION',
                       'CLOSE_ITEM', 'MERGE_ABSENTEE', 'POST_PROTOCOL', 'ENTER_COURT_ACT', 'POST_PAPER_PROTOCOL', 'RECORD_NOTICE_SEND',
                       'RECORD_EXPULSION_STEP', 'RECORD_PROTOCOL_ARCHIVE'));

GRANT SELECT, INSERT ON assembly.protocol_archive TO domuvai_scoped;
REVOKE UPDATE, DELETE ON assembly.protocol_archive FROM domuvai_scoped;
ALTER TABLE assembly.protocol_archive ENABLE ROW LEVEL SECURITY;
ALTER TABLE assembly.protocol_archive FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON assembly.protocol_archive
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
GRANT SELECT, INSERT ON assembly.protocol_archive_read TO domuvai_scoped;
REVOKE UPDATE, DELETE ON assembly.protocol_archive_read FROM domuvai_scoped;
ALTER TABLE assembly.protocol_archive_read ENABLE ROW LEVEL SECURITY;
ALTER TABLE assembly.protocol_archive_read FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON assembly.protocol_archive_read
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
