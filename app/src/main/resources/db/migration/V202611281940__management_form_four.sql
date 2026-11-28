-- Rule: PM-GOV-001 — the fourth management form, a general assembly and an owners' association together.
-- V1's CHECK listed three. It is replaced here; every row already stored satisfies the wider list.
ALTER TABLE registry.entrance
  DROP CONSTRAINT entrance_management_form_check,
  ADD CONSTRAINT entrance_management_form_check
    CHECK (management_form IN ('GA', 'ASSOCIATION', 'GA+ASSOCIATION', 'CLOSED_COMPLEX'));
