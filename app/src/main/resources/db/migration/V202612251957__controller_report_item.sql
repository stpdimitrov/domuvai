-- ASM-155 — the agenda template puts the controller's report on an ordinary general assembly's agenda.
-- Rule: PM-GOV-007 — "GA agenda template includes the controller's report"; the item leaves an agenda only with a
--   reason, which is kept.
-- Rule: PM-PMC-007 — the new table carries entrance_id and sits under the forced row-level security of RLS-03.
ALTER TABLE assembly.agenda_item ADD COLUMN template_ref text
  CONSTRAINT agenda_item_template CHECK (template_ref IN ('CONTROLLER_REPORT'));
ALTER TABLE assembly.agenda_item ADD COLUMN cited_report_id uuid;   -- compliance's report, by reference
CREATE UNIQUE INDEX agenda_item_template_once ON assembly.agenda_item (assembly_id, template_ref);

-- A template item taken off is gone from the agenda; what it was bound to stays in agenda_binding (PM-SYS-002), which
-- therefore no longer requires the item's row to be there.
ALTER TABLE assembly.agenda_binding DROP CONSTRAINT agenda_binding_agenda_item_id_fkey;

CREATE TABLE assembly.agenda_removal (
  agenda_item_id uuid PRIMARY KEY,
  entrance_id    uuid NOT NULL REFERENCES registry.entrance(id),
  assembly_id    uuid NOT NULL REFERENCES assembly.assembly(id),
  ordinal        integer NOT NULL,
  text           text NOT NULL,
  template_ref   text NOT NULL,
  reason         text NOT NULL CHECK (btrim(reason) <> ''),
  removed_by     uuid NOT NULL REFERENCES registry.party(id),
  login_issuer   text NOT NULL,
  login_subject  text NOT NULL,
  removed_at     timestamptz NOT NULL
);
CREATE INDEX agenda_removal_assembly ON assembly.agenda_removal (assembly_id);

CREATE FUNCTION assembly.removals_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.% is append-only (PM-GOV-007: why the controller''s report left an agenda is kept)', TG_TABLE_NAME;
END $$;
CREATE TRIGGER agenda_removal_kept BEFORE UPDATE OR DELETE ON assembly.agenda_removal
  FOR EACH ROW EXECUTE FUNCTION assembly.removals_are_kept();
CREATE TRIGGER agenda_removal_not_emptied BEFORE TRUNCATE ON assembly.agenda_removal
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.removals_are_kept();
GRANT SELECT, INSERT ON assembly.agenda_removal TO domuvai_scoped;
REVOKE UPDATE, DELETE ON assembly.agenda_removal FROM domuvai_scoped;
ALTER TABLE assembly.agenda_removal ENABLE ROW LEVEL SECURITY;
ALTER TABLE assembly.agenda_removal FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON assembly.agenda_removal
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
