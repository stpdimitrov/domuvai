-- RAIL-1b — who initiated an intent, and the key that makes a retry safe (ADR-007, sandbox only).
-- Rule: PM-SEC-001 — the intent is initiated by an owner, user or occupant of the unit, decided by Policy.MATRIX (INITIATE_PAYMENT);
--                    the login that asked is kept beside it, as every append-only act keeps its author (PM-SEC-004).
-- Rule: PM-PMC-007 — the key is unique within the entrance: a retry returns the intent already recorded and initiates nothing.
-- No endpoint wrote this table before this migration, so it holds no row; NOT NULL holds from the first.
ALTER TABLE rail.payment_intent ADD COLUMN initiated_by_issuer text NOT NULL CHECK (initiated_by_issuer ~ '\S');
ALTER TABLE rail.payment_intent ADD COLUMN initiated_by_subject text NOT NULL CHECK (initiated_by_subject ~ '\S');
ALTER TABLE rail.payment_intent ADD COLUMN idempotency_key text NOT NULL CHECK (idempotency_key ~ '\S');
ALTER TABLE rail.payment_intent ADD CONSTRAINT payment_intent_key_once UNIQUE (entrance_id, idempotency_key);
