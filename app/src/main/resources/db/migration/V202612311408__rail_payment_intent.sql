-- RAIL-1 — the rail module's one table: a payment intent into the entrance's own fund account (ADR-007, sandbox only).
-- Rule: PM-FUND-004 — the destination is the entrance's fund account as money stores it; rail keeps only which account it
--                    was and the IBAN's last four characters. The full IBAN and the holder's name stay in money.
-- Rule: PM-FUND-005, PM-PMC-008 — rail has no account of its own and no balance: an intent names one entrance and one
--                    unit, and forced row-level security admits a row only into the one entrance the scope names.
-- Rule: PM-AI-008 — the agent's role gets nothing in this schema: no write credential on the rail exists for it.
-- Rule: PM-FEE-016 — the amount is integer euro cents, more than nothing.
-- Added, never changed nor removed (PM-SEC-004): no UPDATE or DELETE is granted, and a trigger refuses either for the owner.
CREATE SCHEMA IF NOT EXISTS rail;

CREATE TABLE rail.payment_intent (
  id                      uuid PRIMARY KEY,
  entrance_id             uuid NOT NULL,
  unit_id                 uuid NOT NULL,
  amount_minor            bigint NOT NULL CHECK (amount_minor > 0),
  currency                text NOT NULL CHECK (currency = 'EUR'),
  fund_account_id         uuid NOT NULL,   -- money's fund account, read through its published API; no FK across modules
  destination_iban_last4  text NOT NULL CHECK (destination_iban_last4 ~ '^[A-Z0-9]{4}$'),
  -- Only the sandbox exists until counsel's answer on ADR-007 §2 is recorded: a live intent cannot be stored at all.
  provider                text NOT NULL CHECK (provider = 'sandbox'),   -- what the provider answers is RAIL-2's, in a table of its own
  initiated_at            timestamptz NOT NULL,
  basis                   json NOT NULL,   -- json keeps the bytes as written; jsonb would rewrite them (PM-LAW-007)
  basis_hash              text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version             text NOT NULL CHECK (law_version ~ '\S'),
  engine_version          text NOT NULL CHECK (engine_version ~ '\S')
);
CREATE INDEX payment_intent_by_entrance_unit ON rail.payment_intent (entrance_id, unit_id);
COMMENT ON TABLE rail.payment_intent IS 'A payment initiated into the entrance''s own fund account (ADR-007, PM-FUND-004); added, never changed.';

CREATE FUNCTION rail.payment_intent_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'rail.payment_intent: an intent is added; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER payment_intent_kept BEFORE UPDATE OR DELETE ON rail.payment_intent
  FOR EACH ROW EXECUTE FUNCTION rail.payment_intent_is_kept();
CREATE TRIGGER payment_intent_not_emptied BEFORE TRUNCATE ON rail.payment_intent
  FOR EACH STATEMENT EXECUTE FUNCTION rail.payment_intent_is_kept();

GRANT USAGE ON SCHEMA rail TO domuvai_scoped;
GRANT SELECT, INSERT ON rail.payment_intent TO domuvai_scoped;

ALTER TABLE rail.payment_intent ENABLE ROW LEVEL SECURITY;
ALTER TABLE rail.payment_intent FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON rail.payment_intent
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) AND cardinality(app.scope_entrances()) = 1);
