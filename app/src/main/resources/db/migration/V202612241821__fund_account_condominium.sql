-- Rule: PM-FUND-004 — from 29.09.2023 the fund's account is opened in the name of the condominium or the association
-- (чл. 50 ал. 3), not of the chair. CONDOMINIUM joins the holder kinds; MANAGER stays for the rows already recorded so
-- and for an operating account. The condominium's fund account stores the mandate of whoever opened it for it.
-- TODO(legal): PM-FUND-004 — recommended answer of 2026-12-24, not confirmed by counsel.
ALTER TABLE money.fund_account DROP CONSTRAINT fund_account_holder_kind_check;
ALTER TABLE money.fund_account ADD CONSTRAINT fund_account_holder_kind_check
  CHECK (holder_kind IN ('MANAGER','ASSOCIATION','CONDOMINIUM'));
ALTER TABLE money.fund_account DROP CONSTRAINT fund_account_mandate_is_the_managers_of_the_fund;
ALTER TABLE money.fund_account ADD CONSTRAINT fund_account_mandate_is_the_managers_of_the_fund
  CHECK (mandate_id IS NULL OR (purpose = 'REPAIR_RENEWAL' AND holder_kind IN ('MANAGER','CONDOMINIUM')));
