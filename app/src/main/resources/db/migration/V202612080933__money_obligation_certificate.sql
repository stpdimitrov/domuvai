-- DEBT-07. Rule: PM-DEBT-007 — a certificate of a unit's outstanding obligations, for use on sale: issued by the manager
-- or the board, dated (`issued_on`, the Sofia legal date of issue, PM-SYS-004) and signed (`issued_by`, the sign-in's
-- party — absent only with sign-in switched off). Its figure is the unit's arrears read on that date, frozen here at
-- issue: `total_minor` owed, `advance_minor` the credit the unit held, `net_minor` what it still owed after it. Its basis
-- (the whole arrears read) is pinned by `basis_hash`, `law_version` and `engine_version` (ADR-001 amendment).
-- Append-only: a later posting never changes an issued figure.
CREATE TABLE money.obligation_certificate (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  unit_id          uuid NOT NULL REFERENCES registry.unit(id),
  issued_on        date NOT NULL,
  total_minor      bigint NOT NULL,
  advance_minor    bigint NOT NULL CHECK (advance_minor >= 0),
  net_minor        bigint NOT NULL CHECK (net_minor >= 0),
  basis            jsonb NOT NULL,
  basis_hash       text NOT NULL,
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  idempotency_key  text NOT NULL,
  issued_by        uuid REFERENCES registry.party(id),
  issued_at        timestamptz NOT NULL DEFAULT now(),
  -- a retried request issues one certificate, never two
  UNIQUE (entrance_id, idempotency_key)
);
CREATE RULE obligation_certificate_no_update AS ON UPDATE TO money.obligation_certificate DO INSTEAD NOTHING;
CREATE RULE obligation_certificate_no_delete AS ON DELETE TO money.obligation_certificate DO INSTEAD NOTHING;
CREATE INDEX obligation_certificate_unit ON money.obligation_certificate (unit_id);

-- Rule: PM-DEBT-007, PM-SEC-004 — every issue and every read of a unit's certificates is entered: which act, which unit
-- (and certificate, where one), who (the sign-in's party and login), when, and the policy's rule that allowed it — OPEN
-- with sign-in switched off, when nobody is asking. Insert-only: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE TABLE money.obligation_certificate_log (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL,
  unit_id         uuid NOT NULL,
  certificate_id  uuid REFERENCES money.obligation_certificate(id),
  act             text NOT NULL CHECK (act IN ('ISSUE', 'READ')),
  actor           uuid REFERENCES registry.party(id),
  login_issuer    text,
  login_subject   text,
  rule_id         text NOT NULL CHECK (rule_id = 'OPEN' OR rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  at              timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT obligation_certificate_log_issue_names_it CHECK (act <> 'ISSUE' OR certificate_id IS NOT NULL)
);
CREATE INDEX obligation_certificate_log_unit ON money.obligation_certificate_log (unit_id, at);
CREATE RULE obligation_certificate_log_no_update AS ON UPDATE TO money.obligation_certificate_log DO INSTEAD NOTHING;
CREATE RULE obligation_certificate_log_no_delete AS ON DELETE TO money.obligation_certificate_log DO INSTEAD NOTHING;
CREATE FUNCTION money.obligation_certificate_log_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'money.obligation_certificate_log is the record of who issued and read a certificate, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER obligation_certificate_log_no_truncate BEFORE TRUNCATE ON money.obligation_certificate_log
  FOR EACH STATEMENT EXECUTE FUNCTION money.obligation_certificate_log_keeps_its_entries();
