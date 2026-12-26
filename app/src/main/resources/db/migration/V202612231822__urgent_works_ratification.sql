-- MNT-02 — urgent works: the manager takes them under a standing authorisation, and the next general assembly ratifies.
-- Rule: PM-MNT-003 — an urgent order is TAKEN under a standing authorisation in force (PM-VOTE-009), recorded as funded
--   from the repair fund (no money is posted), and an item to ratify it waits for the next assembly's agenda.
-- Rule: PM-PMC-007 — the new table carries entrance_id and sits under the forced row-level security of RLS-03.

-- The assembly's pending agenda items: put forward by another module through the assembly's published port, never
-- written by it here. Added to, never changed; an agenda item says which one it carries.
CREATE TABLE assembly.pending_agenda_item (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  source_ref   text NOT NULL CHECK (btrim(source_ref) <> '' AND char_length(source_ref) <= 200),
  text         text NOT NULL CHECK (btrim(text) <> '' AND char_length(text) <= 4000),
  rule_id      text NOT NULL CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  recorded_at  timestamptz NOT NULL,
  UNIQUE (entrance_id, source_ref),
  UNIQUE (id, entrance_id)
);

-- An agenda item carries at most one pending item, of its own entrance, and a pending item goes on one agenda only.
ALTER TABLE assembly.agenda_item ADD COLUMN pending_item_id uuid UNIQUE;
ALTER TABLE assembly.agenda_item ADD CONSTRAINT agenda_item_pending_item
  FOREIGN KEY (pending_item_id, entrance_id) REFERENCES assembly.pending_agenda_item (id, entrance_id);

CREATE FUNCTION assembly.pending_items_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.% is append-only (PM-MNT-003: what waits for the next assembly is never taken back by an edit)', TG_TABLE_NAME;
END $$;

CREATE TRIGGER pending_agenda_item_kept BEFORE UPDATE OR DELETE ON assembly.pending_agenda_item
  FOR EACH ROW EXECUTE FUNCTION assembly.pending_items_are_kept();
CREATE TRIGGER pending_agenda_item_not_emptied BEFORE TRUNCATE ON assembly.pending_agenda_item
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.pending_items_are_kept();
GRANT SELECT, INSERT ON assembly.pending_agenda_item TO domuvai_scoped;
REVOKE UPDATE, DELETE ON assembly.pending_agenda_item FROM domuvai_scoped;
ALTER TABLE assembly.pending_agenda_item ENABLE ROW LEVEL SECURITY;
ALTER TABLE assembly.pending_agenda_item FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON assembly.pending_agenda_item
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());

-- A work order's history: TAKEN under the standing authorisation its decision_id names, funded from the repair fund;
-- and who recorded each entry from now on.
ALTER TABLE maintenance.work_order_entry DROP CONSTRAINT work_order_entry_status_check;
ALTER TABLE maintenance.work_order_entry ADD CONSTRAINT work_order_entry_status_check
  CHECK (status IN ('RAISED','TAKEN','APPROVED','ESCALATED'));
ALTER TABLE maintenance.work_order_entry ADD COLUMN funded_from text
  CONSTRAINT work_order_entry_funded_from CHECK (funded_from IS NULL OR funded_from = 'REPAIR_FUND');
ALTER TABLE maintenance.work_order_entry ADD CONSTRAINT work_order_entry_taken_is_funded
  CHECK ((status = 'TAKEN') = (funded_from IS NOT NULL));
ALTER TABLE maintenance.work_order_entry ADD COLUMN acted_by uuid REFERENCES registry.party(id);
