-- MNT-08 — a register of works that harm the load-bearing structure or the architectural appearance, or seize common parts.
-- Rule: PM-MNT-011 — a violation is recorded per entrance: the unit, if known (registry's id, read through its published
--   API — no foreign key into its tables), its kind, what was seen and on what day, the photos (evidence's ids, at least
--   one), and the version of the internal rules in force on that day (identity_org's id and number, read through its
--   published HouseRulesReading; both absent when none was in force). Each change of its status is a new row: CONFIRMED
--   with the constative protocol (evidence's id), then REMEDIED or REFERRED — once each, never both.
-- Rule: PM-PMC-007 — every table carries entrance_id and sits under the forced row-level security of RLS-03.

CREATE TABLE maintenance.violation (
  id                   uuid PRIMARY KEY,
  entrance_id          uuid NOT NULL REFERENCES registry.entrance(id),
  unit_id              uuid,
  kind                 text NOT NULL CHECK (kind IN ('LOAD_BEARING_STRUCTURE', 'ARCHITECTURAL_APPEARANCE', 'SEIZURE_OF_COMMON_PARTS')),
  description          text NOT NULL CHECK (btrim(description) <> '' AND char_length(description) <= 2000),
  observed_on          date NOT NULL,
  photo_document_ids   uuid[] NOT NULL CHECK (cardinality(photo_document_ids) >= 1 AND array_position(photo_document_ids, NULL) IS NULL),
  house_rules_version_id uuid,
  house_rules_number   integer CHECK (house_rules_number IS NULL OR house_rules_number >= 1),
  recorded_at          timestamptz NOT NULL,
  acted_by             uuid REFERENCES registry.party(id),
  CHECK ((house_rules_version_id IS NULL) = (house_rules_number IS NULL)),
  UNIQUE (id, entrance_id)
);

CREATE TABLE maintenance.violation_step (
  violation_id          uuid NOT NULL,
  entrance_id           uuid NOT NULL,
  status                text NOT NULL CHECK (status IN ('CONFIRMED', 'REMEDIED', 'REFERRED')),
  on_day                date NOT NULL,
  protocol_document_id  uuid,
  note                  text CHECK (note IS NULL OR (btrim(note) <> '' AND char_length(note) <= 1000)),
  recorded_at           timestamptz NOT NULL,
  acted_by              uuid REFERENCES registry.party(id),
  CHECK (status <> 'CONFIRMED' OR protocol_document_id IS NOT NULL),
  PRIMARY KEY (violation_id, status),
  FOREIGN KEY (violation_id, entrance_id) REFERENCES maintenance.violation (id, entrance_id)
);

-- a violation is closed once: remedied or referred, not both
CREATE UNIQUE INDEX violation_step_closed_once ON maintenance.violation_step (violation_id) WHERE status IN ('REMEDIED', 'REFERRED');

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['violation', 'violation_step'] LOOP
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
