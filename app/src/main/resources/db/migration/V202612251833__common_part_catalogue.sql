-- Rule: PM-ORG-008 — the entrance's catalogue of common parts, each marked common by nature (общи по предназначение,
-- ЗС чл. 38) or by agreement, and attached to a cost centre where one is named. Kept per entrance, the isolation unit
-- (ADR-005): each entrance is its own condominium (чл. 2 ЗУЕС, PM-ORG-001); a building of several entrances lists its
-- roof in each.
-- Rule: PM-SEC-004 — append-only, as registry.household_member_birth is: an UPDATE or a DELETE changes nothing, a
-- TRUNCATE is refused. A part is the chain of its entries: the first names itself as the part (part_id = id), each
-- later one corrects the entry in force and may withdraw the part from the catalogue. Who entered it and when is kept.
-- Rule: PM-SEC-005 — registered in compliance.Register under MANAGEMENT_BODIES (it names who entered it).
CREATE TABLE registry.common_part_entry (
  id            uuid PRIMARY KEY,
  entrance_id   uuid NOT NULL REFERENCES registry.entrance(id),
  part_id       uuid NOT NULL,
  name          text NOT NULL CONSTRAINT common_part_entry_named CHECK (btrim(name) <> ''),
  nature        text NOT NULL CONSTRAINT common_part_entry_nature CHECK (nature IN ('BY_NATURE','BY_AGREEMENT')),
  cost_centre   text CONSTRAINT common_part_entry_cost_centre_named CHECK (cost_centre IS NULL OR btrim(cost_centre) <> ''),
  withdrawn     boolean NOT NULL DEFAULT false,
  seeded        boolean NOT NULL DEFAULT false,
  corrects      uuid UNIQUE REFERENCES registry.common_part_entry(id),
  entered_by    uuid REFERENCES registry.party(id),
  entered_at    timestamptz NOT NULL,
  CONSTRAINT common_part_entry_id_entrance UNIQUE (id, entrance_id),
  -- a part and all its entries stand in one entrance
  CONSTRAINT common_part_entry_part_in_entrance FOREIGN KEY (part_id, entrance_id) REFERENCES registry.common_part_entry (id, entrance_id),
  CONSTRAINT common_part_entry_not_itself CHECK (corrects <> id),
  -- a part's first entry is the part; a correction is of a part already there
  CONSTRAINT common_part_entry_first_is_the_part CHECK ((corrects IS NULL) = (part_id = id))
);
CREATE UNIQUE INDEX common_part_entry_one_first ON registry.common_part_entry (part_id) WHERE corrects IS NULL;
CREATE INDEX common_part_entry_entrance ON registry.common_part_entry (entrance_id, part_id);

CREATE RULE common_part_entry_no_update AS ON UPDATE TO registry.common_part_entry DO INSTEAD NOTHING;
CREATE RULE common_part_entry_no_delete AS ON DELETE TO registry.common_part_entry DO INSTEAD NOTHING;
CREATE FUNCTION registry.common_part_entry_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the catalogue of common parts is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER common_part_entry_no_truncate BEFORE TRUNCATE ON registry.common_part_entry
  FOR EACH STATEMENT EXECUTE FUNCTION registry.common_part_entry_keeps_its_entries();

-- RLS-02 — under the entrance policy every registry table with entrance_id carries.
ALTER TABLE registry.common_part_entry ENABLE ROW LEVEL SECURITY;
ALTER TABLE registry.common_part_entry FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON registry.common_part_entry
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
