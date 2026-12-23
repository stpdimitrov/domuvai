-- MNT-01 — a work order carries its class, and the class decides its route (ADR-004 Accepted 2026-12-23).
-- Rule: PM-MNT-001 — the class is mandatory on every work order: NECESSARY, URGENT, USEFUL or LUXURY.
-- Rule: PM-MNT-002 — a necessary work the general assembly votes against is escalated, never closed: the history says so.
-- Rule: PM-PMC-007 — every table carries entrance_id and sits under the forced row-level security of RLS-01.
--
-- V1's maintenance.work_order was never written by any code (no module held it until now): it is replaced, not altered —
-- its category, budget source and money columns belong to later slices (funding, tendering, defects), and a decision is
-- named the way the assembly's published port names it (a text id), not by a foreign key into another module's schema.
DROP TABLE maintenance.work_order;

CREATE TABLE maintenance.work_order (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  description  text NOT NULL CHECK (description <> '' AND char_length(description) <= 2000),
  work_class   text NOT NULL CHECK (work_class IN ('NECESSARY','URGENT','USEFUL','LUXURY')),
  raised_on    date NOT NULL,
  recorded_at  timestamptz NOT NULL,
  UNIQUE (id, entrance_id)
);

-- What happened to an order, in order: its status is its last entry. Added to, never changed.
CREATE TABLE maintenance.work_order_entry (
  work_order_id uuid NOT NULL,
  entrance_id   uuid NOT NULL,
  seq           int  NOT NULL CHECK (seq >= 1),
  status        text NOT NULL CHECK (status IN ('RAISED','APPROVED','ESCALATED')),
  decision_id   text CHECK (decision_id IS NULL OR (decision_id <> '' AND char_length(decision_id) <= 100)),
  rule_id       text NOT NULL CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  recorded_at   timestamptz NOT NULL,
  PRIMARY KEY (work_order_id, seq),
  FOREIGN KEY (work_order_id, entrance_id) REFERENCES maintenance.work_order (id, entrance_id),
  CHECK ((status = 'RAISED') = (decision_id IS NULL))
);

CREATE FUNCTION maintenance.entries_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'maintenance.% is append-only (PM-MNT-002: an order is escalated, never closed by an edit)', TG_TABLE_NAME;
END $$;

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['work_order', 'work_order_entry'] LOOP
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
