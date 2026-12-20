-- RLS-01 — the database refuses another entrance's rows (ADR-002 §2, ADR-003 point 4). The money schema first.
-- Rule: PM-PMC-007 — hard isolation per entrance: a scope that does not name an entrance sees none of its rows.
-- Rule: PM-PMC-008, PM-FUND-005 — no row of another entrance is written: WITH CHECK refuses it.
-- Rule: PM-SEC-001 — building-scoped access: a connection with no scope sees nothing (default deny).
--
-- How the scope arrives: the application sets, on every connection it hands out (zues.app.ScopedDataSource),
--   role          domuvai_scoped for a request or any unscoped work; `none` (the login) for a named SYSTEM scope
--   app.entrances the entrances, comma-separated · '' for none · 'SYSTEM' for the deployment's own work
-- The scoped role is not a superuser, owns nothing and bypasses nothing, so the policies bind it even where the login
-- is a superuser (dev, CI). FORCE binds the tables' owner too, where the owner is not a superuser: it then reads a
-- money row only in a SYSTEM scope or for the entrances it names.

DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'domuvai_scoped') THEN
    CREATE ROLE domuvai_scoped NOLOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT;
  END IF;
END $$;
GRANT domuvai_scoped TO CURRENT_USER;   -- the login may become it (SET ROLE); a superuser needs no grant, an owner does

-- What the login may do to the data, the scoped role may do; nothing of the schema. A table a later migration makes
-- is granted by the default privileges below; a schema a later migration makes needs its own lines here.
DO $$
DECLARE s text;
BEGIN
  FOREACH s IN ARRAY ARRAY['registry', 'identity_org', 'assembly', 'money', 'maintenance', 'compliance', 'evidence',
                           'intake', 'app', 'public'] LOOP
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO domuvai_scoped', s);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA %I TO domuvai_scoped', s);
    EXECUTE format('GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA %I TO domuvai_scoped', s);
    EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO domuvai_scoped', s);
    EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO domuvai_scoped', s);
  END LOOP;
END $$;

-- The entrances the connection names; empty for none and for SYSTEM. Never null: `= ANY` of it is false, not unknown.
CREATE FUNCTION app.scope_entrances() RETURNS uuid[] LANGUAGE sql STABLE AS $$
  SELECT CASE WHEN s IN ('', 'SYSTEM') THEN '{}'::uuid[] ELSE string_to_array(s, ',')::uuid[] END
    FROM coalesce(current_setting('app.entrances', true), '') AS s
$$;

-- The deployment's own work, run as the login — never as the scoped role, whatever the setting says.
CREATE FUNCTION app.scope_is_system() RETURNS boolean LANGUAGE sql STABLE AS $$
  SELECT coalesce(current_setting('app.entrances', true), '') = 'SYSTEM' AND current_user <> 'domuvai_scoped'
$$;

-- Every money table carries entrance_id (NOT NULL): each one is under the same policy, for reading and for writing.
-- A table added later without it fails EntranceIsolationIT, which reads the catalogue.
DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT format('%I.%I', c.table_schema, c.table_name)
             FROM information_schema.columns c
             JOIN information_schema.tables b ON b.table_schema = c.table_schema AND b.table_name = c.table_name
            WHERE c.table_schema = 'money' AND c.column_name = 'entrance_id' AND b.table_type = 'BASE TABLE'
  LOOP
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON %s
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
