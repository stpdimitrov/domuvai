-- MNT-05 — the general assembly adopts a plan for repairs, reconstruction and conversion of the common parts, and amends it.
-- Rule: PM-MNT-015 — a plan version names the passed decision that adopted it (the assembly's text id, as its published
--   port names it), the day, the years it covers and its basis, basis hash, catalogue and engine version; version 1 is the
--   plan, each later one an amendment — one decision adopts one version, and no version is ever changed.
-- Rule: PM-MNT-001 — each item says whether it is repair, reconstruction or conversion (PM-MNT-015) and carries its works' class; its estimate is EUR minor units (ADR-006).
-- Rule: PM-PMC-007 — both tables carry entrance_id and sit under forced row-level security.

CREATE TABLE maintenance.repair_plan (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  version         int  NOT NULL CHECK (version >= 1),
  decision_id     text NOT NULL CHECK (decision_id <> '' AND char_length(decision_id) <= 100),
  adopted_on      date NOT NULL,
  from_year       int  NOT NULL CHECK (from_year BETWEEN 1 AND 9999),
  to_year         int  NOT NULL CHECK (to_year BETWEEN from_year AND 9999),
  recorded_at     timestamptz NOT NULL,
  acted_by        uuid REFERENCES registry.party(id),
  basis           text NOT NULL CHECK (basis <> ''),
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  UNIQUE (entrance_id, version),
  UNIQUE (entrance_id, decision_id),
  UNIQUE (id, entrance_id)
);

CREATE TABLE maintenance.repair_plan_item (
  plan_id         uuid NOT NULL,
  entrance_id     uuid NOT NULL,
  seq             int  NOT NULL CHECK (seq >= 1),
  common_part     text NOT NULL CHECK (btrim(common_part) <> '' AND char_length(common_part) <= 500),
  works           text NOT NULL CHECK (works IN ('REPAIR', 'RECONSTRUCTION', 'CONVERSION')),
  works_class     text NOT NULL CHECK (works_class IN ('NECESSARY', 'URGENT', 'USEFUL', 'LUXURY')),
  planned_year    int  NOT NULL,
  estimate_minor  bigint NOT NULL CHECK (estimate_minor > 0),
  PRIMARY KEY (plan_id, seq),
  FOREIGN KEY (plan_id, entrance_id) REFERENCES maintenance.repair_plan (id, entrance_id)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['repair_plan', 'repair_plan_item'] LOOP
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
