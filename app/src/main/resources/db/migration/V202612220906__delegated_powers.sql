-- PMC-21 — the firm's mandate records the checklist of powers the general assembly delegated (ADR-002 amendment
-- 2026-12-22, §2.3–§2.4). A change is a new checklist from a later day, never an edit.
-- Rule: PM-PMC-005 — the contract defines the delegated powers: a checklist, each power an action of the policy's matrix.
-- Rule: PM-PMC-017 — only an act the law module marks delegable is put on one; the application refuses the rest.
-- Rule: PM-SEC-004 — added, never changed nor removed; the login that recorded it is on the row.
-- Rule: PM-PMC-007 — entrance_id under the forced row-level security of RLS-01.

ALTER TABLE identity_org.management_mandate ADD CONSTRAINT management_mandate_id_entrance UNIQUE (id, entrance_id);

CREATE TABLE identity_org.delegated_powers (
  id             uuid PRIMARY KEY,
  entrance_id    uuid NOT NULL,
  mandate_id     uuid NOT NULL,
  in_force_from  date NOT NULL,
  powers         text[] NOT NULL CHECK (array_position(powers, NULL) IS NULL),
  decision_ref   text NOT NULL CHECK (decision_ref ~ '\S' AND char_length(decision_ref) <= 500),
  by_issuer      text NOT NULL,
  by_subject     text NOT NULL,
  recorded_at    timestamptz NOT NULL,
  FOREIGN KEY (mandate_id, entrance_id) REFERENCES identity_org.management_mandate (id, entrance_id),
  UNIQUE (mandate_id, in_force_from)
);
COMMENT ON COLUMN identity_org.delegated_powers.in_force_from IS 'The checklist is in force from this day until a later checklist of the same mandate.';

CREATE FUNCTION identity_org.delegated_powers_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'identity_org.delegated_powers: a checklist is added, and a change is a new one; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER delegated_powers_kept BEFORE UPDATE OR DELETE ON identity_org.delegated_powers
  FOR EACH ROW EXECUTE FUNCTION identity_org.delegated_powers_are_kept();
CREATE TRIGGER delegated_powers_not_emptied BEFORE TRUNCATE ON identity_org.delegated_powers
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.delegated_powers_are_kept();

GRANT SELECT, INSERT ON identity_org.delegated_powers TO domuvai_scoped;
ALTER TABLE identity_org.delegated_powers ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity_org.delegated_powers FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON identity_org.delegated_powers
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
