-- RLS-03 — the database refuses another entrance's assembly rows (ADR-002 §2, ADR-003 point 4). The mechanism, the
-- scoped role, its grants and app.scope_entrances() / app.scope_is_system() are V202612200915__money_entrance_rls's.
-- Rule: PM-PMC-007 — hard isolation per entrance: a scope that does not name an entrance sees none of its rows.
-- Rule: PM-PMC-008, PM-FUND-005 — no row of another entrance is written: WITH CHECK refuses it (a decision carries the
--   spending, remission and standing-authorisation marks money acts on).
-- Rule: PM-SEC-001 — building-scoped access: a connection with no scope sees nothing (default deny).
--
-- The assembly tables, and how each is reached:
--   every table that carries entrance_id (all NOT NULL — assembly, agenda_item, decision, vote, paper_decision, …)
--       the policy on entrance_id, below.
--   remission_mark, standing_authorisation   no entrance_id; each row is a line of one decision — a sitting's
--       (decision_id) or a paper one (paper_decision_id): covered through its parent — seen and written only where its
--       decision is (the parent's own policy decides), never a second tenant key (ADR-004).
-- An assembly table added later that is neither fails AssemblyIsolationIT, which reads the catalogue.

-- Every assembly table that carries entrance_id (all NOT NULL): one policy, for reading and for writing.
DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT format('%I.%I', c.table_schema, c.table_name)
             FROM information_schema.columns c
             JOIN information_schema.tables b ON b.table_schema = c.table_schema AND b.table_name = c.table_name
            WHERE c.table_schema = 'assembly' AND c.column_name = 'entrance_id' AND b.table_type = 'BASE TABLE'
  LOOP
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON %s
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;

-- Through its parent: the subqueries read assembly.decision and assembly.paper_decision under their own policies, as the
-- same role.
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['assembly.remission_mark', 'assembly.standing_authorisation'] LOOP
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON %s
                      USING (EXISTS (SELECT 1 FROM assembly.decision d WHERE d.id = decision_id)
                          OR EXISTS (SELECT 1 FROM assembly.paper_decision p WHERE p.id = paper_decision_id))
                      WITH CHECK (EXISTS (SELECT 1 FROM assembly.decision d WHERE d.id = decision_id)
                          OR EXISTS (SELECT 1 FROM assembly.paper_decision p WHERE p.id = paper_decision_id))', t);
  END LOOP;
END $$;
