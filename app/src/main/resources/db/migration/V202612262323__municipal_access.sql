-- SEC-MUN — the municipality's read-only export of the ЗМДТ users statement (PM-SEC-001 MUN, PM-REG-006).
-- Rule: PM-SEC-001 — MUN is derived, never copied (ADR-002 amendment): from a dated record the entrance's manager or
--   board records, naming a party, one entrance, a first day and an optional last day. The record carries no permission.
-- Rule: PM-SEC-004 — the record and its end are insert-only, each with the login that recorded it; ending access is a
--   row of its own, once, never an edit of the record; a refused attempt is an insert-only entry.

CREATE TABLE identity_org.municipal_access (
  id                 uuid PRIMARY KEY,
  entrance_id        uuid NOT NULL REFERENCES registry.entrance(id),
  party_id           uuid NOT NULL REFERENCES registry.party(id),
  valid_from         date NOT NULL,
  last_day           date,
  recorded_by_issuer text NOT NULL,
  recorded_by_subject text NOT NULL,
  recorded_at        timestamptz NOT NULL,
  CONSTRAINT municipal_access_runs_forward CHECK (last_day IS NULL OR last_day >= valid_from),
  CONSTRAINT municipal_access_id_entrance UNIQUE (id, entrance_id)
);
CREATE INDEX municipal_access_party ON identity_org.municipal_access (entrance_id, party_id);
COMMENT ON COLUMN identity_org.municipal_access.last_day IS 'The last day the access runs, included: [valid_from, last_day]; none — until an end is recorded.';

CREATE TABLE identity_org.municipal_access_end (
  access_id          uuid PRIMARY KEY,
  entrance_id        uuid NOT NULL,
  last_day           date NOT NULL,
  recorded_by_issuer text NOT NULL,
  recorded_by_subject text NOT NULL,
  recorded_at        timestamptz NOT NULL,
  FOREIGN KEY (access_id, entrance_id) REFERENCES identity_org.municipal_access (id, entrance_id)
);
COMMENT ON COLUMN identity_org.municipal_access_end.last_day IS 'The last day the access runs, included; from the next day the party holds no MUN. Recorded once.';

-- Every refused attempt of a signed-in login to record or end an access. Values are kept, not references.
CREATE TABLE identity_org.municipal_access_act (
  id          uuid PRIMARY KEY,
  act         text NOT NULL CHECK (act IN ('RECORD_REFUSED','END_REFUSED')),
  entrance_id uuid NOT NULL,
  access_id   uuid,
  party_id    uuid,
  by_issuer   text NOT NULL,
  by_subject  text NOT NULL,
  rule_id     text NOT NULL CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  at          timestamptz NOT NULL
);
CREATE INDEX municipal_access_act_entrance ON identity_org.municipal_access_act (entrance_id, at);

CREATE FUNCTION identity_org.municipal_access_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '%: a municipal access record and its end are added, never changed, never removed', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['municipal_access', 'municipal_access_end', 'municipal_access_act'] LOOP
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON identity_org.%I FOR EACH ROW EXECUTE FUNCTION identity_org.municipal_access_is_kept()', t || '_kept', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON identity_org.%I FOR EACH STATEMENT EXECUTE FUNCTION identity_org.municipal_access_is_kept()', t || '_not_emptied', t);
    EXECUTE format('GRANT SELECT, INSERT ON identity_org.%I TO domuvai_scoped', t);
    EXECUTE format('ALTER TABLE identity_org.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE identity_org.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON identity_org.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
