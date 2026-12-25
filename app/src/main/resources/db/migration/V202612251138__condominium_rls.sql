-- REG-13 — the building row is reached only through an entrance in scope (audit 2026-12-25 §2, F-3 (d)). Until now
-- registry.condominium had no row-level security: any scope read every building's address and cadastral identifier,
-- and a manager of one entrance could change another building's. The mechanism is V202612200915__money_entrance_rls's.
-- Rule: PM-PMC-007 — hard isolation per entrance: a scope sees a building only where an entrance it names stands in it.
-- Rule: PM-SEC-001 — building-scoped access: a connection with no scope sees no building (default deny).
--
-- The building carries no entrance_id and gets none — the entrance is the one tenant key (ADR-004, ADR-005). It is
-- covered as evidence.blob is (RLS-07), through its children: a row is seen and written only where an entrance the
-- scope names belongs to it. registry.entrance is not under row-level security (V202612210916), so the subquery reads
-- the entrance rows themselves. Two entrances of one building both reach it; the building's cadastral identifier is
-- theirs in common (PM-ORG-001). A SYSTEM scope is as it was.
--
-- A new building and its first entrance are written in the new entrance's scope, the entrance first: the building is
-- then reached through it. The entrance's foreign key to its building is checked at commit, not at its insert.
ALTER TABLE registry.entrance ALTER CONSTRAINT entrance_condominium_id_fkey DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE registry.condominium ENABLE ROW LEVEL SECURITY;
ALTER TABLE registry.condominium FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON registry.condominium
  USING (app.scope_is_system()
         OR EXISTS (SELECT 1 FROM registry.entrance e
                     WHERE e.condominium_id = condominium.id AND e.id = ANY (app.scope_entrances())))
  WITH CHECK (app.scope_is_system()
         OR EXISTS (SELECT 1 FROM registry.entrance e
                     WHERE e.condominium_id = condominium.id AND e.id = ANY (app.scope_entrances())));
