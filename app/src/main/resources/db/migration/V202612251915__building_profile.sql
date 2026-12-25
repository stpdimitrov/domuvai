-- MNT-15 — Rule: PM-MNT-010 — playgrounds, common green areas and parking are in the register where present: the
--   entrance states which it has; the latest statement stands. Added, never changed.
CREATE TABLE maintenance.building_profile (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  playground   boolean NOT NULL,
  green_area   boolean NOT NULL,
  parking      boolean NOT NULL,
  recorded_at  timestamptz NOT NULL,
  acted_by     uuid REFERENCES registry.party(id)
);

GRANT SELECT, INSERT ON maintenance.building_profile TO domuvai_scoped;
REVOKE UPDATE, DELETE ON maintenance.building_profile FROM domuvai_scoped;
CREATE TRIGGER building_profile_kept BEFORE UPDATE OR DELETE ON maintenance.building_profile
  FOR EACH ROW EXECUTE FUNCTION maintenance.entries_are_kept();
CREATE TRIGGER building_profile_not_emptied BEFORE TRUNCATE ON maintenance.building_profile
  FOR EACH STATEMENT EXECUTE FUNCTION maintenance.entries_are_kept();
ALTER TABLE maintenance.building_profile ENABLE ROW LEVEL SECURITY;
ALTER TABLE maintenance.building_profile FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON maintenance.building_profile
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
