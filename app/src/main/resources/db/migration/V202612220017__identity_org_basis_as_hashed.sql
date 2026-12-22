-- ORG-13 (#919, #925) — Rule: PM-SYS-010, PM-LAW-007 — the association agreement's `basis` is kept as the text its
-- `basis_hash` was taken over, as money's is (FEE-15, V202612212226): jsonb reorders keys and respaces what it is
-- given, so the hash could not be recomputed from storage. json keeps the text exactly and still refuses non-JSON.
-- A row stored before keeps what jsonb made of it: readable, but its hash recomputes only after re-canonicalising.
ALTER TABLE identity_org.association_agreement ALTER COLUMN basis TYPE json USING basis::json;
