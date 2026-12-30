-- CMP-ASSOC. Rule: PM-REG-012 — an association's yearly declaration of activity: the board's (or sole manager's) one answer for an ended year
-- (did it carry on anything beyond чл. 25 ал. 1), with a document stored for the entrance in evidence; and the task raised
-- where the answer is yes or missing. The task carries no due day: none has been read on a source (TODO(legal): PM-REG-012).
-- Both insert-only (PM-SEC-004), once per entrance and year.
CREATE TABLE compliance.association_activity (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  activity_year   integer NOT NULL CHECK (activity_year BETWEEN 1 AND 9999),
  beyond_primary  boolean NOT NULL,
  document_id     uuid NOT NULL,
  recorded_by     uuid NOT NULL REFERENCES registry.party(id),
  recorded_at     timestamptz NOT NULL,
  basis           text NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  CONSTRAINT association_activity_once UNIQUE (entrance_id, activity_year)
);
CREATE TABLE compliance.association_report_task (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  activity_year   integer NOT NULL CHECK (activity_year BETWEEN 1 AND 9999),
  basis           text NOT NULL,
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  raised_at       timestamptz NOT NULL,
  CONSTRAINT association_report_task_once UNIQUE (entrance_id, activity_year)
);

-- An update changes nothing, as for the other records — by a trigger, not a rule: PostgreSQL refuses ON CONFLICT on a
-- table with an UPDATE rule, and the sweep inserts its task ON CONFLICT DO NOTHING.
CREATE FUNCTION compliance.association_keeps_its_rows() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NULL; END';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['association_activity', 'association_report_task'] LOOP
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE ON compliance.%I FOR EACH ROW EXECUTE FUNCTION compliance.association_keeps_its_rows()', t || '_no_update', t);
    EXECUTE format('CREATE RULE %I AS ON DELETE TO compliance.%I DO INSTEAD NOTHING', t || '_no_delete', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON compliance.%I FOR EACH STATEMENT EXECUTE FUNCTION compliance.sweep_keeps_its_records()', t || '_no_truncate', t);
    -- RLS-05's policy on entrance_id (V202612200948__compliance_entrance_rls), for the tables it did not yet see.
    EXECUTE format('GRANT SELECT, INSERT ON compliance.%I TO domuvai_scoped', t);
    EXECUTE format('REVOKE UPDATE, DELETE ON compliance.%I FROM domuvai_scoped', t);
    EXECUTE format('ALTER TABLE compliance.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE compliance.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON compliance.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
