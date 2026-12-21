-- RLS-04 — the database refuses another entrance's identity_org rows (ADR-002 §2, ADR-003 point 4), by the mechanism
-- RLS-01 made (V202612200915__money_entrance_rls: the scoped role, app.scope_entrances(), app.scope_is_system()).
-- Rule: PM-PMC-007 — hard isolation per entrance: a scope that does not name an entrance sees none of its rows.
-- Rule: PM-PMC-008, PM-FUND-005 — no row of another entrance is written: WITH CHECK refuses it.
-- Rule: PM-SEC-001 — building-scoped access: a connection with no scope sees nothing (default deny).
--
-- The schema's tables, and how each is reached:
--   carries entrance_id    management_mandate, mandate_act, house_rules_version, house_rules_act, board_service_refusal,
--                          pm_registration, pm_insurance, association_agreement, association_bulstat — the policy below
--   through its parent     association_body, association_founder — a row is seen, and written, only where its
--                          agreement is (the agreement's own policy decides; no second isolation key, ADR-004)
--   not entrance-scoped     login, login_act — a sign-in is the deployment's: it is read before any entrance is known
--                          and names a party, not an entrance; it stays outside row-level security
-- A table added later with entrance_id and no policy fails IdentityOrgIsolationIT, which reads the catalogue.

DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT format('%I.%I', c.table_schema, c.table_name)
             FROM information_schema.columns c
             JOIN information_schema.tables b ON b.table_schema = c.table_schema AND b.table_name = c.table_name
            WHERE c.table_schema = 'identity_org' AND c.column_name = 'entrance_id' AND b.table_type = 'BASE TABLE'
  LOOP
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON %s
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;

-- The agreement's parts: visible and writable exactly where the agreement is. The subquery reads the agreement under its
-- own policy, as the connection's scope allows.
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['identity_org.association_body', 'identity_org.association_founder'] LOOP
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON %s
                      USING (EXISTS (SELECT 1 FROM identity_org.association_agreement a WHERE a.id = agreement_id))
                      WITH CHECK (EXISTS (SELECT 1 FROM identity_org.association_agreement a WHERE a.id = agreement_id))', t);
  END LOOP;
END $$;
