-- FUND-INC — Rule: PM-FEE-020 — revenue from advertising or letting of common parts is credited to the condominium, and
-- its use follows a GA decision (чл. 11 ал. 1 т. 10 ЗУЕС).
-- Rule: PM-PMC-007 — both tables carry entrance_id and sit under the forced row-level security of RLS-01.
--
-- An income is recorded against the entrance — never a firm or a manager: its journal (journal_id = common_income.id)
-- debits the entrance's own account it landed in and credits INCOME:COMMON_PARTS, no unit. It cites its source: the
-- letting or advertising contract (`contract_ref`), the GA decision that let the part (`decision_id`), or both.
-- A use of that income cites the passed GA decision that decided it (`decision_id`, required) and its purpose; its
-- journal debits EXPENSE:COMMON_PARTS and credits the account it was paid from. Neither is ever rewritten.

-- Rule: PM-FEE-020
CREATE TABLE money.common_income (
  id               uuid PRIMARY KEY,                 -- the id of its journal
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  kind             text NOT NULL CHECK (kind IN ('LETTING','ADVERTISING')),
  amount_minor     money_minor NOT NULL CHECK (amount_minor > 0),
  currency         currency_eur NOT NULL DEFAULT 'EUR',
  value_date       date NOT NULL,
  received_into    text NOT NULL CHECK (received_into IN ('OPERATING','REPAIR_RENEWAL','CASH')),
  contract_ref     text CHECK (btrim(contract_ref) <> ''),
  decision_id      text CHECK (btrim(decision_id) <> ''),
  basis            json NOT NULL,
  basis_hash       text NOT NULL,
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  idempotency_key  text NOT NULL,
  recorded_by      uuid REFERENCES registry.party(id),
  recorded_at      timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT common_income_cites_source CHECK (contract_ref IS NOT NULL OR decision_id IS NOT NULL),
  UNIQUE (entrance_id, idempotency_key)              -- a retried request records one income, never two
);

-- Rule: PM-FEE-020
CREATE TABLE money.common_income_use (
  id               uuid PRIMARY KEY,                 -- the id of its journal
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  amount_minor     money_minor NOT NULL CHECK (amount_minor > 0),
  currency         currency_eur NOT NULL DEFAULT 'EUR',
  value_date       date NOT NULL,
  paid_from        text NOT NULL CHECK (paid_from IN ('OPERATING','REPAIR_RENEWAL','CASH')),
  decision_id      text NOT NULL CHECK (btrim(decision_id) <> ''),
  purpose          text NOT NULL CHECK (btrim(purpose) <> ''),
  basis            json NOT NULL,
  basis_hash       text NOT NULL,
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  idempotency_key  text NOT NULL,
  recorded_by      uuid REFERENCES registry.party(id),
  recorded_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (entrance_id, idempotency_key)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['common_income', 'common_income_use'] LOOP
    EXECUTE format('CREATE RULE %s_no_update AS ON UPDATE TO money.%I DO INSTEAD NOTHING', t, t);
    EXECUTE format('CREATE RULE %s_no_delete AS ON DELETE TO money.%I DO INSTEAD NOTHING', t, t);
    EXECUTE format('GRANT SELECT, INSERT ON money.%I TO domuvai_scoped', t);
    EXECUTE format('REVOKE UPDATE, DELETE ON money.%I FROM domuvai_scoped', t);
    EXECUTE format('ALTER TABLE money.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE money.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON money.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
