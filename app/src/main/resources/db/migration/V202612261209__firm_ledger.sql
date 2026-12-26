-- MON-FIRM — Rule: PM-PMC-009 — the company's own revenue (management fee) is a distinct ledger from the buildings'
-- funds, invoiced to the condominium or association: two ledgers, two document series. PROFESSIONAL deployments only
-- (PM-PMC-014) — the application refuses the write in a self-managed one; the tables simply stay empty there.
--
-- The firm is not an entrance (ADR-005: the entrance is the isolation unit, its account belongs to it, not to the firm).
-- So these rows are keyed to the firm (`firm_party_id`), never to an entrance: the entrance invoiced is named
-- (`billed_entrance_id`) as the recipient, not as the owner of the row. An entrance's scope never reads them, by two
-- independent locks: the scoped role holds no privilege on them at all, and under forced row-level security only a
-- named SYSTEM scope sees or writes a row. No entrance's journal (money.posting) can hold a leg of the firm's: the
-- firm's legs live here, balance here, and each journal is one invoice of one firm. No transfer joins the two
-- (PM-PMC-008), and payment of an invoice is not built (ADR-007).

-- The firm's management-fee invoices: one gapless series per firm, numbered from 1, never altered or removed.
-- TODO(legal): PM-PMC-009 — the amount is as entered; no VAT rate or tax treatment is applied (ЗДДС): an accountant
-- must confirm before a real invoice is issued from here.
CREATE TABLE money.firm_invoice (
  id                 uuid PRIMARY KEY,
  firm_party_id      uuid NOT NULL REFERENCES registry.party(id),
  seq                bigint NOT NULL CHECK (seq >= 1),
  billed_entrance_id uuid NOT NULL REFERENCES registry.entrance(id),
  billed_to          text NOT NULL CHECK (billed_to IN ('CONDOMINIUM', 'ASSOCIATION')),
  mandate_id         uuid NOT NULL,          -- the firm's own mandate in force in that entrance on the day of issue
  period             text NOT NULL CHECK (period ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
  description        text NOT NULL CHECK (btrim(description) <> ''),
  amount_minor       money_minor NOT NULL CHECK (amount_minor > 0),
  currency           currency_eur NOT NULL DEFAULT 'EUR',
  issued_on          date NOT NULL,
  basis              json NOT NULL,
  basis_hash         text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version        text NOT NULL,
  engine_version     text NOT NULL,
  idempotency_key    text NOT NULL CHECK (btrim(idempotency_key) <> ''),
  by_issuer          text,
  by_subject         text,
  issued_at          timestamptz NOT NULL DEFAULT now(),
  UNIQUE (firm_party_id, seq),
  UNIQUE (firm_party_id, idempotency_key),
  UNIQUE (id, firm_party_id)
);

-- Gapless and in order: an invoice takes the next number of its firm's series, and is dated no earlier than the one
-- before it. With UNIQUE (firm_party_id, seq) two concurrent issues cannot both take one number, and neither can skip one.
CREATE FUNCTION money.firm_invoice_is_next() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE last_seq bigint; last_day date;
BEGIN
  SELECT seq, issued_on INTO last_seq, last_day FROM money.firm_invoice
   WHERE firm_party_id = NEW.firm_party_id ORDER BY seq DESC LIMIT 1;
  IF NEW.seq <> COALESCE(last_seq, 0) + 1 THEN
    RAISE EXCEPTION 'firm invoice % is not the next of the firm''s series (%): the series is gapless (PM-PMC-009)', NEW.seq, COALESCE(last_seq, 0) + 1;
  END IF;
  IF last_day IS NOT NULL AND NEW.issued_on < last_day THEN
    RAISE EXCEPTION 'firm invoice % is dated % before the one before it (%) (PM-PMC-009)', NEW.seq, NEW.issued_on, last_day;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER firm_invoice_next BEFORE INSERT ON money.firm_invoice FOR EACH ROW EXECUTE FUNCTION money.firm_invoice_is_next();

-- The firm's double entry: debit its receivable from the condominium, credit its management-fee revenue. A journal is
-- one invoice (journal_id = the invoice's id) of the same firm, and balances to zero. No entrance column: no leg here
-- is an entrance's, and no leg of an entrance's is here.
CREATE TABLE money.firm_posting (
  id             uuid PRIMARY KEY,
  firm_party_id  uuid NOT NULL,
  journal_id     uuid NOT NULL,
  account        text NOT NULL CHECK (account IN ('FIRM_RECEIVABLE', 'FIRM_MANAGEMENT_FEE_REVENUE')),
  amount_minor   money_minor NOT NULL CHECK (amount_minor <> 0),
  currency       currency_eur NOT NULL DEFAULT 'EUR',
  value_date     date NOT NULL,
  posted_at      timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (journal_id, firm_party_id) REFERENCES money.firm_invoice (id, firm_party_id)
);

CREATE FUNCTION money.assert_firm_journal_balances() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE s bigint;
BEGIN
  SELECT COALESCE(sum(amount_minor), 0) INTO s FROM money.firm_posting WHERE journal_id = NEW.journal_id;
  IF s <> 0 THEN
    RAISE EXCEPTION 'firm journal % does not balance: % minor units (ADR-006)', NEW.journal_id, s;
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER firm_posting_balances AFTER INSERT ON money.firm_posting
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION money.assert_firm_journal_balances();

-- Append-only (PM-VOTE-014): never altered, removed or emptied.
CREATE FUNCTION money.firm_ledger_is_kept() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the firm''s ledger is not emptied (PM-PMC-009)';
END $$;
CREATE RULE firm_invoice_no_update AS ON UPDATE TO money.firm_invoice DO INSTEAD NOTHING;
CREATE RULE firm_invoice_no_delete AS ON DELETE TO money.firm_invoice DO INSTEAD NOTHING;
CREATE RULE firm_posting_no_update AS ON UPDATE TO money.firm_posting DO INSTEAD NOTHING;
CREATE RULE firm_posting_no_delete AS ON DELETE TO money.firm_posting DO INSTEAD NOTHING;
CREATE TRIGGER firm_invoice_no_truncate BEFORE TRUNCATE ON money.firm_invoice FOR EACH STATEMENT EXECUTE FUNCTION money.firm_ledger_is_kept();
CREATE TRIGGER firm_posting_no_truncate BEFORE TRUNCATE ON money.firm_posting FOR EACH STATEMENT EXECUTE FUNCTION money.firm_ledger_is_kept();

-- Rule: PM-PMC-007, PM-PMC-008 — never an entrance's: the scoped role (every request's connection) holds nothing here,
-- and the forced policy admits only a named SYSTEM scope — so an entrance scope reads no row even if a grant appeared.
REVOKE ALL ON money.firm_invoice, money.firm_posting FROM domuvai_scoped;
ALTER TABLE money.firm_invoice ENABLE ROW LEVEL SECURITY;
ALTER TABLE money.firm_invoice FORCE ROW LEVEL SECURITY;
ALTER TABLE money.firm_posting ENABLE ROW LEVEL SECURITY;
ALTER TABLE money.firm_posting FORCE ROW LEVEL SECURITY;
CREATE POLICY firm_ledger_never_an_entrance ON money.firm_invoice
  USING (app.scope_is_system()) WITH CHECK (app.scope_is_system());
CREATE POLICY firm_ledger_never_an_entrance ON money.firm_posting
  USING (app.scope_is_system()) WITH CHECK (app.scope_is_system());
