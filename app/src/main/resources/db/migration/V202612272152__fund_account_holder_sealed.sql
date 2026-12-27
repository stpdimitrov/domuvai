-- SEC10-07 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). The name a fund account is held in (PM-FUND-004) — the chair's,
-- the condominium's or the association's — is personal data the processing register marks; one rule per column, a legal
-- entity's name included. From now on it is stored only sealed, through the field cipher, under the key of the account's
-- own entrance. Nothing looks it up or holds it unique, so it has no blind index.
-- The plaintext column stays until a later slice drops it: new writes leave it NULL.
ALTER TABLE money.fund_account ADD COLUMN holder_name_sealed bytea;

ALTER TABLE money.fund_account ALTER COLUMN holder_name DROP NOT NULL;

-- the name is held one way, exactly: in plaintext (a row written before this file) or sealed
ALTER TABLE money.fund_account
  ADD CONSTRAINT fund_account_holder_name_one_way CHECK ((holder_name IS NULL) <> (holder_name_sealed IS NULL));
