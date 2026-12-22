-- REG-10. Rule: PM-REG-006 — the statement of the number of users of properties in the condominium under ЗМДТ чл. 67
-- ал. 15, generated from the book in force on its as-of day and stored as the GA adopted it: by the decision it names,
-- for the year it is for. The lines (unit, designation, users) are in `basis`, the exact canonical text `basis_hash`
-- covers, with `law_version` and `engine_version` (ADR-001 amendment) — kept as text, so it reads back byte for byte.
-- Rule: PM-REG-007 — an application to the municipality for waste containers, decided by the GA (the decision it
-- names), with the number requested and the day it was filed; the municipality's acknowledgement is a slot filled
-- later, a row of its own, one per application.
-- Append-only (PM-SEC-004): an UPDATE or a DELETE changes nothing, and a TRUNCATE is refused. Every table carries
-- entrance_id under the forced entrance policy of V202612210916__registry_entrance_rls.
CREATE TABLE registry.zmdt_statement (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  statement_year   int  NOT NULL CONSTRAINT zmdt_statement_year CHECK (statement_year > 0),
  as_of            date NOT NULL,
  decision_id      uuid NOT NULL,
  basis            text NOT NULL,
  basis_hash       text NOT NULL CONSTRAINT zmdt_statement_basis_hash CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  recorded_by      uuid,
  recorded_at      timestamptz NOT NULL
);
CREATE INDEX zmdt_statement_entrance ON registry.zmdt_statement (entrance_id, statement_year);

CREATE TABLE registry.container_application (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  decision_id      uuid NOT NULL,
  containers       int  NOT NULL CONSTRAINT container_application_containers CHECK (containers > 0),
  submitted_on     date NOT NULL,
  recorded_by      uuid,
  recorded_at      timestamptz NOT NULL,
  CONSTRAINT container_application_of_entrance UNIQUE (id, entrance_id)
);
CREATE INDEX container_application_entrance ON registry.container_application (entrance_id);

CREATE TABLE registry.container_acknowledgement (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL,
  application_id   uuid NOT NULL UNIQUE,
  reference        text NOT NULL CONSTRAINT container_acknowledgement_reference CHECK (btrim(reference) <> ''),
  acknowledged_on  date NOT NULL,
  recorded_by      uuid,
  recorded_at      timestamptz NOT NULL,
  CONSTRAINT container_acknowledgement_of_its_application FOREIGN KEY (application_id, entrance_id)
    REFERENCES registry.container_application (id, entrance_id)
);

CREATE FUNCTION registry.reg10_keeps_its_records() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only, and is not emptied', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['zmdt_statement', 'container_application', 'container_acknowledgement'] LOOP
    EXECUTE format('CREATE RULE %I AS ON UPDATE TO registry.%I DO INSTEAD NOTHING', t || '_no_update', t);
    EXECUTE format('CREATE RULE %I AS ON DELETE TO registry.%I DO INSTEAD NOTHING', t || '_no_delete', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON registry.%I FOR EACH STATEMENT EXECUTE FUNCTION registry.reg10_keeps_its_records()', t || '_no_truncate', t);
    EXECUTE format('ALTER TABLE registry.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE registry.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON registry.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
