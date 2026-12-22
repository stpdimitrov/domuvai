-- RLS-07 — the database refuses another entrance's evidence rows (ADR-002 §2, ADR-003 point 4). The mechanism, the
-- scoped role, its grants and app.scope_entrances() / app.scope_is_system() are V202612200915__money_entrance_rls's.
-- Rule: PM-PMC-007 — hard isolation per entrance: a scope that does not name an entrance sees none of its rows.
-- Rule: PM-PMC-008, PM-FUND-005 — no row of another entrance is written: WITH CHECK refuses it.
-- Rule: PM-SEC-001 — building-scoped access: a connection with no scope sees nothing (default deny).
--
-- The evidence tables, and how each is reached:
--   document, deletion_log   carry entrance_id (NOT NULL): the policy on entrance_id, below.
--   blob                     no entrance_id: the bytes, content-addressed — a file two entrances both hold is one row
--                            (PM-DOC-001), so it has no one entrance. Covered through its parents: a row is seen and
--                            written only where a document the scope reaches names it (its content or its display copy) —
--                            the document's own policy decides, never a second tenant key (ADR-004).
-- An evidence table added later without entrance_id fails EvidenceIsolationIT, which reads the catalogue.

DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT format('%I.%I', c.table_schema, c.table_name)
             FROM information_schema.columns c
             JOIN information_schema.tables b ON b.table_schema = c.table_schema AND b.table_name = c.table_name
            WHERE c.table_schema = 'evidence' AND c.column_name = 'entrance_id' AND b.table_type = 'BASE TABLE'
  LOOP
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON %s
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;

-- Through its parents: the subqueries read evidence.document under that table's own policy, as the same role.
-- `INSERT … ON CONFLICT DO NOTHING` checks the new row against this policy's USING too, so the bytes are written after
-- the document that names them: the document's foreign key to its bytes is checked at commit, not at its insert.
ALTER TABLE evidence.document ALTER CONSTRAINT document_names_its_bytes DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE evidence.blob ENABLE ROW LEVEL SECURITY;
ALTER TABLE evidence.blob FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON evidence.blob
  USING (app.scope_is_system()
         OR EXISTS (SELECT 1 FROM evidence.document d WHERE d.content_hash = blob.content_hash)
         OR EXISTS (SELECT 1 FROM evidence.document d WHERE d.display_copy_hash = blob.content_hash))
  WITH CHECK (app.scope_is_system()
         OR EXISTS (SELECT 1 FROM evidence.document d WHERE d.content_hash = blob.content_hash)
         OR EXISTS (SELECT 1 FROM evidence.document d WHERE d.display_copy_hash = blob.content_hash));
