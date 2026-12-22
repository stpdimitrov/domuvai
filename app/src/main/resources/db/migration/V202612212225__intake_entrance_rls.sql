-- RLS-06 — the database refuses another entrance's intake rows (ADR-002 §2, ADR-003 point 4). The mechanism, the
-- scoped role, its grants and app.scope_entrances() / app.scope_is_system() are V202612200915__money_entrance_rls's.
-- Rule: PM-PMC-007 — hard isolation per entrance: a scope that does not name an entrance sees none of its rows.
-- Rule: PM-PMC-008, PM-FUND-005 — no row of another entrance is written: WITH CHECK refuses it.
-- Rule: PM-SEC-001 — building-scoped access: a connection with no scope sees nothing (default deny).
--
-- The intake tables, and how each is reached:
--   fee_import   carries entrance_id (NOT NULL): the policy on entrance_id, below. It is intake's only table: an
--                import's rows are adopted into the registry (registry.unit, …, stamped with the import id) and are
--                under the registry's own policy (RLS-02).
-- An intake table added later without entrance_id fails IntakeIsolationIT, which reads the catalogue.

DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT format('%I.%I', c.table_schema, c.table_name)
             FROM information_schema.columns c
             JOIN information_schema.tables b ON b.table_schema = c.table_schema AND b.table_name = c.table_name
            WHERE c.table_schema = 'intake' AND c.column_name = 'entrance_id' AND b.table_type = 'BASE TABLE'
  LOOP
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON %s
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
