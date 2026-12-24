-- CNS-04b — completed works name their category and commissioning day; a refused access goes to the mayor.
-- Rule: PM-MNT-016 — a completion may name the category of its works and the day they were commissioned: the law's
--   minimum warranty for the category, from commissioning, is read against the contract's and shown as a warning only.
-- Rule: PM-MNT-004 — a refusal of access to works the assembly approved is escalated by a refusal record signed by the
--   board and the law's count of owners, then a request to the mayor on its day; the mayor's order is recorded once, with its document.
-- Rule: PM-PMC-007 — the new tables carry entrance_id and sit under the forced row-level security of RLS-03.

ALTER TABLE maintenance.work_completion ADD COLUMN works_category text CHECK (works_category IN
  ('WATERPROOFING_INSULATION', 'WATERPROOFING_INSULATION_AGGRESSIVE', 'CONSTRUCTION_AND_FINISHING', 'LOAD_BEARING_RESTORED', 'LOAD_BEARING_NEW'));
ALTER TABLE maintenance.work_completion ADD COLUMN commissioned_on date CHECK (commissioned_on IS NULL OR commissioned_on >= completed_on);

CREATE TABLE maintenance.access_mayor_request (
  request_id                  uuid PRIMARY KEY,
  entrance_id                 uuid NOT NULL,
  refusal_record_document_id  uuid NOT NULL,
  refusal_recorded_on         date NOT NULL,
  signing_owners              uuid[] NOT NULL CHECK (cardinality(signing_owners) >= 1),
  requested_on                date NOT NULL CHECK (requested_on >= refusal_recorded_on),
  request_document_id         uuid,
  order_due_on                date CHECK (order_due_on IS NULL OR order_due_on > requested_on),
  recorded_at                 timestamptz NOT NULL,
  acted_by                    uuid REFERENCES registry.party(id),
  UNIQUE (request_id, entrance_id),
  FOREIGN KEY (request_id, entrance_id) REFERENCES maintenance.access_request (id, entrance_id)
);

CREATE TABLE maintenance.access_mayor_order (
  request_id   uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL,
  ordered_on   date NOT NULL,
  document_id  uuid NOT NULL,
  recorded_at  timestamptz NOT NULL,
  acted_by     uuid REFERENCES registry.party(id),
  FOREIGN KEY (request_id, entrance_id) REFERENCES maintenance.access_mayor_request (request_id, entrance_id)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['access_mayor_request', 'access_mayor_order'] LOOP
    EXECUTE format('GRANT SELECT, INSERT ON maintenance.%I TO domuvai_scoped', t);
    EXECUTE format('REVOKE UPDATE, DELETE ON maintenance.%I FROM domuvai_scoped', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON maintenance.%I FOR EACH ROW EXECUTE FUNCTION maintenance.entries_are_kept()', t || '_kept', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON maintenance.%I FOR EACH STATEMENT EXECUTE FUNCTION maintenance.entries_are_kept()', t || '_not_emptied', t);
    EXECUTE format('ALTER TABLE maintenance.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE maintenance.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON maintenance.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
