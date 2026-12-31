-- REG-CC. Rule: PM-ORG-006 — a clause of a closed complex's stored management contract that sets its own rule, recorded
-- with its clause reference (the owner's assumption A3, released without legal sign-off — not counsel's answer). A clause
-- belongs to one contract record of the same entrance, once per reference. The note is free text that may name a person,
-- so it is sealed under the entrance's key from the start (PM-SEC-010). Append-only (PM-SEC-004): who recorded it and
-- when stand on the row, null logins with sign-in off; an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE TABLE registry.management_contract_clause (
  id             uuid PRIMARY KEY,
  entrance_id    uuid NOT NULL REFERENCES registry.entrance(id),
  contract_id    uuid NOT NULL,
  clause_ref     text NOT NULL CONSTRAINT management_contract_clause_ref CHECK (btrim(clause_ref) <> ''),
  subject        text NOT NULL CONSTRAINT management_contract_clause_subject CHECK (subject IN ('CHARGE_AMOUNT')),
  note_sealed    bytea,
  login_issuer   text,
  login_subject  text,
  recorded_at    timestamptz NOT NULL,
  CONSTRAINT management_contract_clause_once UNIQUE (contract_id, clause_ref),
  CONSTRAINT management_contract_clause_of_its_contract FOREIGN KEY (contract_id, entrance_id)
    REFERENCES registry.management_contract (id, entrance_id),
  CONSTRAINT management_contract_clause_login_whole CHECK ((login_issuer IS NULL) = (login_subject IS NULL))
);
CREATE INDEX management_contract_clause_entrance ON registry.management_contract_clause (entrance_id, contract_id);

-- Under the one registry policy (V202612210916).
ALTER TABLE registry.management_contract_clause ENABLE ROW LEVEL SECURITY;
ALTER TABLE registry.management_contract_clause FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON registry.management_contract_clause
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());

CREATE RULE management_contract_clause_no_update AS ON UPDATE TO registry.management_contract_clause DO INSTEAD NOTHING;
CREATE RULE management_contract_clause_no_delete AS ON DELETE TO registry.management_contract_clause DO INSTEAD NOTHING;
CREATE FUNCTION registry.management_contract_clause_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the clauses of a management contract are not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER management_contract_clause_no_truncate BEFORE TRUNCATE ON registry.management_contract_clause
  FOR EACH STATEMENT EXECUTE FUNCTION registry.management_contract_clause_kept();
