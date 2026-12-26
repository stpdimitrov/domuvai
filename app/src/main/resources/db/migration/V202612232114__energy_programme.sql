-- MNT-09 — energy-efficiency renovation under a state or EU programme, gated on an owners' association.
-- Rule: PM-MNT-012 — a programme is opened per entrance only with an owners' association registered on the day of the
--   application (identity_org's agreement id and BULSTAT code, read through its published AssociationReading — no
--   foreign key into its tables), and carries its basis, basis hash, catalogue and engine version. Its stages —
--   APPLICATION, AUDIT, WORKS, MONITORING — are each a new row, once each, with the day and the evidence documents
--   (evidence's ids, at least one); the works may link the entrance's work orders (MNT-01). No grant share, no deadline.
-- Rule: PM-PMC-007 — both tables carry entrance_id and sit under forced row-level security.

CREATE TABLE maintenance.energy_programme (
  id                        uuid PRIMARY KEY,
  entrance_id               uuid NOT NULL REFERENCES registry.entrance(id),
  programme_name            text NOT NULL CHECK (btrim(programme_name) <> '' AND char_length(programme_name) <= 300),
  programme_ref             text NOT NULL CHECK (btrim(programme_ref) <> '' AND char_length(programme_ref) <= 200),
  source                    text NOT NULL CHECK (source IN ('STATE', 'EU')),
  applied_on                date NOT NULL,
  association_agreement_id  uuid NOT NULL,
  association_name          text NOT NULL CHECK (btrim(association_name) <> ''),
  bulstat_code              text NOT NULL CHECK (bulstat_code ~ '^([0-9]{9}|[0-9]{13})$'),
  basis                     text NOT NULL CHECK (basis <> ''),
  basis_hash                text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version               text NOT NULL,
  engine_version            text NOT NULL,
  recorded_at               timestamptz NOT NULL,
  acted_by                  uuid REFERENCES registry.party(id),
  UNIQUE (id, entrance_id)
);

CREATE TABLE maintenance.energy_programme_stage (
  programme_id    uuid NOT NULL,
  entrance_id     uuid NOT NULL,
  stage           text NOT NULL CHECK (stage IN ('APPLICATION', 'AUDIT', 'WORKS', 'MONITORING')),
  on_day          date NOT NULL,
  document_ids    uuid[] NOT NULL CHECK (cardinality(document_ids) >= 1 AND array_position(document_ids, NULL) IS NULL),
  work_order_ids  uuid[] NOT NULL CHECK (array_position(work_order_ids, NULL) IS NULL AND (stage = 'WORKS' OR cardinality(work_order_ids) = 0)),
  note            text CHECK (note IS NULL OR (btrim(note) <> '' AND char_length(note) <= 1000)),
  recorded_at     timestamptz NOT NULL,
  acted_by        uuid REFERENCES registry.party(id),
  PRIMARY KEY (programme_id, stage),
  FOREIGN KEY (programme_id, entrance_id) REFERENCES maintenance.energy_programme (id, entrance_id)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['energy_programme', 'energy_programme_stage'] LOOP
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
