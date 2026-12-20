-- RLS-05 — the database refuses another entrance's compliance rows (ADR-002 §2, ADR-003 point 4). The mechanism, the
-- scoped role, its grants and app.scope_entrances() / app.scope_is_system() are V202612200915__money_entrance_rls's.
-- Rule: PM-PMC-007 — hard isolation per entrance: a scope that does not name an entrance sees none of its rows.
-- Rule: PM-PMC-008, PM-FUND-005 — no row of another entrance is written: WITH CHECK refuses it.
-- Rule: PM-SEC-001 — building-scoped access: a connection with no scope sees nothing (default deny).
--
-- The compliance tables, and how each is reached:
--   task, registry_filing, precondition_deviation, statutory_task, filing_acknowledgement, filing_contact_read
--       carry entrance_id (NOT NULL): the policy on entrance_id, below.
--   statutory_task_met   no entrance_id; one row per statutory_task (task_id): covered through its parent — a row is seen
--                        and written only where its task is (the parent's own policy decides), never a second tenant key.
--   sweep_run            no entrance: the night's own record (a date and four counts across every entrance) — not
--                        tenant-scoped, left without a policy.
-- A compliance table added later without entrance_id fails ComplianceIsolationIT, which reads the catalogue.

DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT format('%I.%I', c.table_schema, c.table_name)
             FROM information_schema.columns c
             JOIN information_schema.tables b ON b.table_schema = c.table_schema AND b.table_name = c.table_name
            WHERE c.table_schema = 'compliance' AND c.column_name = 'entrance_id' AND b.table_type = 'BASE TABLE'
  LOOP
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON %s
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;

-- Through its parent: the subquery reads compliance.statutory_task under that table's own policy, as the same role.
ALTER TABLE compliance.statutory_task_met ENABLE ROW LEVEL SECURITY;
ALTER TABLE compliance.statutory_task_met FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON compliance.statutory_task_met
  USING (EXISTS (SELECT 1 FROM compliance.statutory_task t WHERE t.id = task_id))
  WITH CHECK (EXISTS (SELECT 1 FROM compliance.statutory_task t WHERE t.id = task_id));
