-- FEE-15 (#917) — Rule: PM-SYS-010, PM-LAW-007 — a money row's `basis` is kept as the text its `basis_hash` was taken
-- over. jsonb reorders keys and respaces the text it is given, so the basis read back was not the basis hashed and
-- the hash could not be recomputed from storage (found by BUILD-02, #914). json keeps the text exactly and still
-- refuses one that is not JSON — as evidence.document's QES report (PM-DOC-008, V202612212122).
-- A row stored before keeps what jsonb made of it: readable, but its hash recomputes only after re-canonicalising.
ALTER TABLE money.enforcement_packet DROP CONSTRAINT enforcement_packet_announced;
ALTER TABLE money.annual_accounts ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.budget ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.charge_run ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.dunning_step ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.enforcement_packet ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.fund_handover_statement ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.fund_measure ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.monthly_report ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.obligation_certificate ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.payment ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.remission ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.tariff_version ALTER COLUMN basis TYPE json USING basis::json;
ALTER TABLE money.enforcement_packet ADD CONSTRAINT enforcement_packet_announced
  CHECK (basis::jsonb ? 'announcement' AND jsonb_typeof(basis::jsonb -> 'announcement') = 'object');
