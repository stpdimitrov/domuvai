-- SEC-07 — data subjects' requests of an entrance, each on its clock. The clock itself (the due day) is computed from
-- the law in force on the day of receipt, never stored.
-- Rule: PM-SEC-007 — a request: the right it invokes, the day it was received, its reference; once, the day it was answered.
-- Rule: PM-SEC-004 — every act, every read and every refusal of a login is an entry; nothing here is changed or removed.
-- Rule: PM-PMC-007 — every table carries entrance_id and sits under the forced row-level security of RLS-01.
CREATE SCHEMA IF NOT EXISTS policy;
GRANT USAGE ON SCHEMA policy TO domuvai_scoped;

CREATE TABLE policy.subject_request (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  kind         text NOT NULL CHECK (kind IN ('ACCESS','RECTIFICATION','ERASURE','OBJECTION')),
  received_on  date NOT NULL,
  reference    text NOT NULL CHECK (reference <> '' AND char_length(reference) <= 500),
  recorded_at  timestamptz NOT NULL,
  UNIQUE (id, entrance_id)
);

CREATE TABLE policy.subject_request_answer (
  request_id   uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL,
  answered_on  date NOT NULL,
  recorded_at  timestamptz NOT NULL,
  FOREIGN KEY (request_id, entrance_id) REFERENCES policy.subject_request (id, entrance_id)
);

CREATE TABLE policy.personal_data_act (
  id           uuid PRIMARY KEY,
  act          text NOT NULL CHECK (act IN ('REQUEST_RECORDED','REQUEST_ANSWERED','REQUESTS_READ','REFUSED')),
  entrance_id  uuid NOT NULL,
  record_id    uuid,
  by_issuer    text NOT NULL,
  by_subject   text NOT NULL,
  rule_id      text NOT NULL CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  at           timestamptz NOT NULL
);
CREATE INDEX personal_data_act_entrance ON policy.personal_data_act (entrance_id, at);

CREATE FUNCTION policy.entries_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'policy.%: an entry is added, and never changed or removed', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['subject_request', 'subject_request_answer', 'personal_data_act'] LOOP
    EXECUTE format('GRANT SELECT, INSERT ON policy.%I TO domuvai_scoped', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON policy.%I FOR EACH ROW EXECUTE FUNCTION policy.entries_are_kept()', t || '_kept', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON policy.%I FOR EACH STATEMENT EXECUTE FUNCTION policy.entries_are_kept()', t || '_not_emptied', t);
    EXECUTE format('ALTER TABLE policy.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE policy.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON policy.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
