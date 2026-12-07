-- Rule: PM-DEBT-010 — a remission: the general assembly remits what a unit owes, and the write-off cites the protocol
-- that decided it (`decision_id`, a passed decision of the entrance). It is the only way a unit's debt is lowered without
-- money arriving: its journal (journal_id = remission.id) credits the unit's RECEIVABLE, one leg per settled debt naming
-- that debt as a payment's does, and debits the unit's REMITTED — so a remission reads as a remission, never a payment.
-- Its basis (the rule, the decision, the debts it saw) is pinned by `basis_hash`, `law_version` and `engine_version`
-- (ADR-001 amendment); `recorded_by` is the sign-in's party, absent only with sign-in switched off.
CREATE TABLE money.remission (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  unit_id          uuid NOT NULL REFERENCES registry.unit(id),
  amount_minor     money_minor NOT NULL CHECK (amount_minor > 0),
  currency         currency_eur NOT NULL DEFAULT 'EUR',
  value_date       date NOT NULL,
  decision_id      text NOT NULL CHECK (decision_id <> ''),
  basis            jsonb NOT NULL,
  basis_hash       text NOT NULL,
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  idempotency_key  text NOT NULL,
  recorded_by      uuid REFERENCES registry.party(id),
  recorded_at      timestamptz NOT NULL DEFAULT now(),
  -- a retried request records one remission, never two
  UNIQUE (entrance_id, idempotency_key)
);
-- A recorded remission is never rewritten: no manual balance edit, now or later (PM-DEBT-010).
CREATE RULE remission_no_update AS ON UPDATE TO money.remission DO INSTEAD NOTHING;
CREATE RULE remission_no_delete AS ON DELETE TO money.remission DO INSTEAD NOTHING;
CREATE INDEX remission_unit ON money.remission (unit_id);
