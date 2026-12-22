-- SEC-08 — an entrance's personal-data breaches on their clock. The clock itself (the reportable-by moment) is computed
-- from the law in force on the day of detection, never stored.
-- Rule: PM-SEC-008 — a breach: the moment it was detected — the clock's start — and what it was; once, the moment it was reported.
-- Rule: PM-SEC-004 — every act, every read and every refusal of a login is an entry; nothing here is changed or removed.
-- Rule: PM-PMC-007 — every table carries entrance_id and sits under the forced row-level security of RLS-01.
CREATE TABLE policy.breach_incident (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  detected_at  timestamptz NOT NULL,
  description  text NOT NULL CHECK (description <> '' AND char_length(description) <= 4000),
  recorded_at  timestamptz NOT NULL CHECK (recorded_at >= detected_at),
  UNIQUE (id, entrance_id)
);

CREATE TABLE policy.breach_report (
  incident_id  uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL,
  reported_at  timestamptz NOT NULL,
  recorded_at  timestamptz NOT NULL,
  FOREIGN KEY (incident_id, entrance_id) REFERENCES policy.breach_incident (id, entrance_id)
);

-- The act log names the breach acts too: the constraint is widened, never an existing row changed.
ALTER TABLE policy.personal_data_act DROP CONSTRAINT personal_data_act_act_check;
ALTER TABLE policy.personal_data_act ADD CONSTRAINT personal_data_act_act_check
  CHECK (act IN ('REQUEST_RECORDED','REQUEST_ANSWERED','REQUESTS_READ','BREACH_RECORDED','BREACH_REPORTED','BREACHES_READ','REFUSED'));

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['breach_incident', 'breach_report'] LOOP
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
