-- RLS-02 — the database refuses another entrance's registry rows (ADR-002 §2, ADR-003 point 4), on the mechanism
-- V202612200915__money_entrance_rls built: the scoped role, app.scope_entrances(), app.scope_is_system().
-- Rule: PM-PMC-007 — hard isolation per entrance: a scope that does not name an entrance sees none of its rows.
-- Rule: PM-PMC-008, PM-FUND-005 — no row of another entrance is written: WITH CHECK refuses it.
-- Rule: PM-SEC-001 — building-scoped access: a connection with no scope sees nothing (default deny).
--
-- Every registry table that carries entrance_id is under the one policy, for reading and for writing (party's is
-- nullable: a party registered before BOOK-02e and named in no book has none, and is seen in a SYSTEM scope only).
-- The tables that carry none, and how each is reached — never through a second tenant key (ADR-004):
--   entrance             the isolation unit itself; its row is found by the id a path names, and listed to each
--                        person only where the policy finds a role of theirs (Registrations.entrances)
--   condominium          the building above its entrances: an address, shared by them, no book entry of anybody's
--   book_disclosure_unit a line of its disclosure: under a policy of its own that reaches it through the parent's
--   reverted_import      intake's mark that an import was reverted: an import id and a time, nothing of a person
-- A registry table added later without entrance_id fails RegistryIsolationIT, which reads the catalogue.
DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT format('%I.%I', c.table_schema, c.table_name)
             FROM information_schema.columns c
             JOIN information_schema.tables b ON b.table_schema = c.table_schema AND b.table_name = c.table_name
            WHERE c.table_schema = 'registry' AND c.column_name = 'entrance_id' AND b.table_type = 'BASE TABLE'
  LOOP
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON %s
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;

-- A disclosure's line is seen and written only where its disclosure is: the subquery reads book_disclosure under
-- that table's own policy, so the line follows its parent's entrance without a column of its own.
ALTER TABLE registry.book_disclosure_unit ENABLE ROW LEVEL SECURITY;
ALTER TABLE registry.book_disclosure_unit FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON registry.book_disclosure_unit
  USING (EXISTS (SELECT 1 FROM registry.book_disclosure d WHERE d.id = book_disclosure_unit.book_disclosure))
  WITH CHECK (EXISTS (SELECT 1 FROM registry.book_disclosure d WHERE d.id = book_disclosure_unit.book_disclosure));
