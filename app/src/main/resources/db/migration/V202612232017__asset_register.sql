-- MNT-06 — the asset register: each installation of the common parts, its service contracts and its inspections.
-- Rule: PM-MNT-009 — an asset of a type (lift, boiler, gas, electrical, water, fire safety, other) and what it is; each
--   inspection its day, the inspector or body, the certificate (evidence's id — no foreign key into another module's
--   schema), its outcome and the next-due day as the certificate states it, and the compliance task that next obligation
--   became (compliance's id).
-- Rule: PM-MNT-007 — a service contract names its contractor and, for a lift, the licensed body's reference; from when,
--   and until when if it states an end.
-- Rule: PM-PMC-007 — every table carries entrance_id and sits under the forced row-level security of RLS-03.

CREATE TABLE maintenance.asset (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  asset_type   text NOT NULL CHECK (asset_type IN ('LIFT', 'BOILER', 'GAS', 'ELECTRICAL', 'WATER', 'FIRE_SAFETY', 'OTHER')),
  description  text NOT NULL CHECK (btrim(description) <> '' AND char_length(description) <= 500),
  recorded_at  timestamptz NOT NULL,
  acted_by     uuid REFERENCES registry.party(id),
  UNIQUE (id, entrance_id)
);

CREATE TABLE maintenance.asset_contract (
  id           uuid PRIMARY KEY,
  asset_id     uuid NOT NULL,
  entrance_id  uuid NOT NULL,
  contractor   text NOT NULL CHECK (btrim(contractor) <> '' AND char_length(contractor) <= 200),
  licence_ref  text CHECK (licence_ref IS NULL OR (btrim(licence_ref) <> '' AND char_length(licence_ref) <= 100)),
  valid_from   date NOT NULL,
  valid_until  date CHECK (valid_until IS NULL OR valid_until >= valid_from),
  recorded_at  timestamptz NOT NULL,
  acted_by     uuid REFERENCES registry.party(id),
  FOREIGN KEY (asset_id, entrance_id) REFERENCES maintenance.asset (id, entrance_id)
);

CREATE TABLE maintenance.asset_inspection (
  id            uuid PRIMARY KEY,
  asset_id      uuid NOT NULL,
  entrance_id   uuid NOT NULL,
  inspected_on  date NOT NULL,
  inspector     text NOT NULL CHECK (btrim(inspector) <> '' AND char_length(inspector) <= 200),
  document_id   uuid NOT NULL,
  outcome       text NOT NULL CHECK (outcome IN ('PASSED', 'FAILED')),
  next_due_on   date NOT NULL CHECK (next_due_on >= inspected_on),
  task_id       uuid NOT NULL UNIQUE,
  recorded_at   timestamptz NOT NULL,
  acted_by      uuid REFERENCES registry.party(id),
  FOREIGN KEY (asset_id, entrance_id) REFERENCES maintenance.asset (id, entrance_id)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['asset', 'asset_contract', 'asset_inspection'] LOOP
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
