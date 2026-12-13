-- GA-11 — a lawyer's authorisation is accepted without notarisation, and records the lawyer's bar registration as stated.
-- Rule: PM-GA-011 — stated with a LAWYER_AUTHORISATION, and with no other form; never blank.
ALTER TABLE assembly.proxy ADD COLUMN bar_registration text CHECK (btrim(bar_registration) <> '' AND length(bar_registration) <= 64);
-- NOT VALID: a lawyer's authorisation registered before this states none, and stays as it was recorded.
ALTER TABLE assembly.proxy ADD CONSTRAINT proxy_bar_registration_with_a_lawyers_authorisation
  CHECK ((form = 'LAWYER_AUTHORISATION') = (bar_registration IS NOT NULL)) NOT VALID;
