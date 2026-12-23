-- MNT-04 — the technical passport is tracked, and each measure it prescribes is a scheduled compliance task.
-- Rule: PM-MNT-005 — a passport names the general assembly's decision that commissioned it (the assembly's text id, as its
--   published port names it), the day it was issued, its issuer, its stored document (evidence's id — no foreign key into
--   another module's schema) and the validity the passport itself states, if any; each remedial measure its deadline as
--   stated, its fund estimate in EUR minor units (ADR-006) and the compliance task it became (compliance's id).
-- Rule: PM-PMC-007 — both tables carry entrance_id and sit under the forced row-level security of RLS-03.

CREATE TABLE maintenance.technical_passport (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  decision_id  text NOT NULL CHECK (decision_id <> '' AND char_length(decision_id) <= 100),
  issued_on    date NOT NULL,
  issuer       text NOT NULL CHECK (btrim(issuer) <> '' AND char_length(issuer) <= 200),
  document_id  uuid NOT NULL,
  valid_until  date CHECK (valid_until IS NULL OR valid_until >= issued_on),
  recorded_at  timestamptz NOT NULL,
  acted_by     uuid REFERENCES registry.party(id),
  UNIQUE (id, entrance_id)
);

CREATE TABLE maintenance.passport_measure (
  passport_id          uuid NOT NULL,
  entrance_id          uuid NOT NULL,
  seq                  int  NOT NULL CHECK (seq >= 1),
  description          text NOT NULL CHECK (description <> '' AND char_length(description) <= 2000),
  due_on               date NOT NULL,
  fund_estimate_minor  bigint NOT NULL CHECK (fund_estimate_minor > 0),
  task_id              uuid NOT NULL UNIQUE,
  PRIMARY KEY (passport_id, seq),
  FOREIGN KEY (passport_id, entrance_id) REFERENCES maintenance.technical_passport (id, entrance_id)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['technical_passport', 'passport_measure'] LOOP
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
