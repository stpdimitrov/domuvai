-- ASM-153 — moving an assembly binds its items again to the law in force on the new day.
-- Rule: PM-SYS-002 — the majority and the quorum rows are those in force on the legal date the assembly meets; a move to
--   another day rebinds every item, and each binding keeps its basis, basis_hash, law_version and engine_version.
-- Rule: PM-PMC-007 — the new table carries entrance_id and sits under the forced row-level security of RLS-03.

-- Every binding of an agenda item: as it is put on the agenda (ADDED) and on each move of its assembly to another
-- day (MOVED). Added to, never changed: the item's majority_rule_id is its newest binding, the earlier ones stay here.
CREATE TABLE assembly.agenda_binding (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  assembly_id      uuid NOT NULL REFERENCES assembly.assembly(id),
  agenda_item_id   uuid NOT NULL REFERENCES assembly.agenda_item(id),
  legal_date       date NOT NULL,
  majority_rule_id text NOT NULL CHECK (majority_rule_id ~ '^[A-Z_]+@[0-9]{4}-[0-9]{2}-[0-9]{2}$'),
  cause            text NOT NULL CHECK (cause IN ('ADDED','MOVED')),
  basis            text NOT NULL CHECK (btrim(basis) <> ''),
  basis_hash       text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  bound_at         timestamptz NOT NULL
);
CREATE INDEX agenda_binding_item ON assembly.agenda_binding (agenda_item_id, bound_at);

CREATE FUNCTION assembly.bindings_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.% is append-only (PM-SYS-002: what an item was bound to on a day is never taken back by an edit)', TG_TABLE_NAME;
END $$;

CREATE TRIGGER agenda_binding_kept BEFORE UPDATE OR DELETE ON assembly.agenda_binding
  FOR EACH ROW EXECUTE FUNCTION assembly.bindings_are_kept();
CREATE TRIGGER agenda_binding_not_emptied BEFORE TRUNCATE ON assembly.agenda_binding
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.bindings_are_kept();
GRANT SELECT, INSERT ON assembly.agenda_binding TO domuvai_scoped;
REVOKE UPDATE, DELETE ON assembly.agenda_binding FROM domuvai_scoped;
ALTER TABLE assembly.agenda_binding ENABLE ROW LEVEL SECURITY;
ALTER TABLE assembly.agenda_binding FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON assembly.agenda_binding
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
