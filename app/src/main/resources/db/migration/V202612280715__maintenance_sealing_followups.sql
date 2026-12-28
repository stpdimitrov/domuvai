-- SEC10-17 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3), #1378: the plaintext copies SEC10-11 left in maintenance.
-- A work order's description is free text that may name a person, a defect report's copy included: stored only sealed.
ALTER TABLE maintenance.work_order ADD COLUMN description_sealed bytea;
ALTER TABLE maintenance.work_order ALTER COLUMN description DROP NOT NULL;
ALTER TABLE maintenance.work_order
  ADD CONSTRAINT work_order_description_one_way CHECK (num_nonnulls(description, description_sealed) = 1),
  ADD CONSTRAINT work_order_description_sealed_length CHECK (octet_length(description_sealed) BETWEEN 34 AND 8033);

-- Rule: PM-SEC-004 — still append-only. As before, and now the one sealing update is the SYSTEM scope's alone.
CREATE OR REPLACE FUNCTION maintenance.sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE plain text := TG_ARGV[0]; sealed text := TG_ARGV[0] || '_sealed';
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF app.scope_is_system()
       AND to_jsonb(NEW) - plain - sealed = to_jsonb(OLD) - plain - sealed
       AND to_jsonb(OLD) ->> plain IS NOT NULL AND to_jsonb(OLD) ->> sealed IS NULL
       AND to_jsonb(NEW) ->> plain IS NULL AND to_jsonb(NEW) ->> sealed IS NOT NULL
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'maintenance.%: append-only — a record is added once; it is not changed, removed or emptied', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER work_order_kept ON maintenance.work_order;
CREATE TRIGGER work_order_kept BEFORE UPDATE OR DELETE ON maintenance.work_order
  FOR EACH ROW EXECUTE FUNCTION maintenance.sealed_once('description');

-- A share agreement's basis of before SEC10-11 names its representatives. The one-off command re-stores it with each name
-- sealed where basis_hash still verifies: a row so re-stored is marked by basis_restored_at, and its basis_hash is of the
-- basis with each `sealed:` token opened. A row written since is hashed as stored, and has no mark.
ALTER TABLE maintenance.share_agreement ADD COLUMN basis_restored_at timestamptz;

-- Rule: PM-SEC-004 — still append-only: the one change is that re-storing, once, in the SYSTEM scope, the basis alone.
CREATE FUNCTION maintenance.basis_restored_once() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF app.scope_is_system()
       AND to_jsonb(NEW) - 'basis' - 'basis_restored_at' = to_jsonb(OLD) - 'basis' - 'basis_restored_at'
       AND OLD.basis_kind = 'JOINT_MEETING' AND OLD.basis_restored_at IS NULL AND NEW.basis_restored_at IS NOT NULL
       AND NEW.basis <> OLD.basis AND strpos(OLD.basis, '[sealed:') = 0 AND strpos(NEW.basis, '[sealed:') > 0
       -- nothing but the representatives' " [...]" segments differs
       AND regexp_replace(NEW.basis, ' \[.*?\](?=; |$)', '', 'g') = regexp_replace(OLD.basis, ' \[.*?\](?=; |$)', '', 'g')
    THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'maintenance.%: append-only — a record is added once; it is not changed, removed or emptied', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;
DROP TRIGGER share_agreement_kept ON maintenance.share_agreement;
CREATE TRIGGER share_agreement_kept BEFORE UPDATE OR DELETE ON maintenance.share_agreement
  FOR EACH ROW EXECUTE FUNCTION maintenance.basis_restored_once();

-- Rule: PM-SEC-004 — the rows left holding a personal value in plaintext, because no basis_hash could be verified over a
-- sealed form, or nothing verifies them at all: ids and column names only, never a value. Insert-only.
CREATE TABLE maintenance.plaintext_left_log (
  id          uuid PRIMARY KEY,
  logged_at   timestamptz NOT NULL DEFAULT now(),
  entrance_id uuid NOT NULL REFERENCES registry.entrance (id),
  what        text NOT NULL CHECK (what IN ('maintenance.share_agreement', 'compliance.statutory_task', 'compliance.statutory_task_met')),
  row_id      uuid NOT NULL,
  columns     text[] NOT NULL CHECK (cardinality(columns) > 0 AND columns <@ ARRAY['basis']),
  UNIQUE (what, row_id)
);
CREATE TRIGGER plaintext_left_log_kept BEFORE UPDATE OR DELETE ON maintenance.plaintext_left_log
  FOR EACH ROW EXECUTE FUNCTION maintenance.entries_are_kept();
CREATE TRIGGER plaintext_left_log_not_emptied BEFORE TRUNCATE ON maintenance.plaintext_left_log
  FOR EACH STATEMENT EXECUTE FUNCTION maintenance.entries_are_kept();
-- Rule: PM-PMC-007 — RLS by entrance_id, as every maintenance table.
ALTER TABLE maintenance.plaintext_left_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE maintenance.plaintext_left_log FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON maintenance.plaintext_left_log
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
GRANT SELECT, INSERT ON maintenance.plaintext_left_log TO domuvai_scoped;

-- Rule: PM-SEC-010 — the calendar tasks raised or met before SEC10-11 that name an inspector or a passport's issuer. They
-- are compliance's rows, returned by its API as stored (statutory_task_met has no hash at all), so none is re-stored: the
-- ids are recorded here, once, by this file. A one-off read across schemas, made by the migration, never by the module.
CREATE FUNCTION maintenance.log_named_calendar_rows() RETURNS integer LANGUAGE sql SET app.entrances = 'SYSTEM' AS $$
  WITH named (what, row_id, entrance_id) AS (
    SELECT 'compliance.statutory_task', t.id, t.entrance_id FROM compliance.statutory_task t
     WHERE t.basis ~ '^next .*owed by the entrance''s manager: the inspection of \d{4}-\d{2}-\d{2} by '
        OR t.basis ~ '^remedial measure \d+ of the technical passport [0-9a-f-]+ \(issued on \d{4}-\d{2}-\d{2} by '
    UNION ALL
    SELECT 'compliance.statutory_task_met', m.task_id, t.entrance_id FROM compliance.statutory_task_met m
      JOIN compliance.statutory_task t ON t.id = m.task_id
     WHERE m.basis ~ '^met by the inspection of \d{4}-\d{2}-\d{2} by '
  ), logged AS (
    INSERT INTO maintenance.plaintext_left_log (id, entrance_id, what, row_id, columns)
    SELECT gen_random_uuid(), entrance_id, what, row_id, ARRAY['basis'] FROM named
    ON CONFLICT (what, row_id) DO NOTHING RETURNING 1
  )
  SELECT count(*)::int FROM logged
$$;
SELECT maintenance.log_named_calendar_rows();
-- the one use: no function that reads another schema stays behind
DROP FUNCTION maintenance.log_named_calendar_rows();
