-- DEBT-03b. Rule: PM-DEBT-003, PM-DEBT-004 — a чл. 410 ал. 1 т. 1 ГПК application packet for a unit: issued by the
-- manager or the board on the Sofia legal date (`issued_on`, PM-SYS-004) under one passed decision of the entrance's
-- general assembly. Its contents — the decision and its tally, the act of its announcement, the debtors (the unit's
-- owners that day, by party and share) and the itemised claim — are its `basis`, frozen here at issue and pinned by
-- `basis_hash`, `law_version` and `engine_version` (ADR-001 amendment). `claim_minor` is the claim in EUR cents.
-- Append-only: a later posting never changes an issued packet.
CREATE TABLE money.enforcement_packet (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  unit_id          uuid NOT NULL REFERENCES registry.unit(id),
  decision_id      text NOT NULL,
  issued_on        date NOT NULL,
  claim_minor      bigint NOT NULL CHECK (claim_minor > 0),
  basis            jsonb NOT NULL,
  basis_hash       text NOT NULL,
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  idempotency_key  text NOT NULL,
  issued_by        uuid REFERENCES registry.party(id),
  issued_at        timestamptz NOT NULL DEFAULT now(),
  -- a packet with no act of the decision's announcement is never stored (PM-DEBT-004)
  CONSTRAINT enforcement_packet_announced CHECK (basis ? 'announcement' AND jsonb_typeof(basis -> 'announcement') = 'object'),
  -- a retried request issues one packet, never two
  UNIQUE (entrance_id, idempotency_key)
);
CREATE RULE enforcement_packet_no_update AS ON UPDATE TO money.enforcement_packet DO INSTEAD NOTHING;
CREATE RULE enforcement_packet_no_delete AS ON DELETE TO money.enforcement_packet DO INSTEAD NOTHING;
CREATE INDEX enforcement_packet_unit ON money.enforcement_packet (unit_id);

-- Rule: PM-DEBT-003, PM-SEC-004 — every issue and every read of a unit's packets is entered: which act, which unit (and
-- packet, where one), who (the sign-in's party and login), when, and the policy's rule that allowed it — OPEN with
-- sign-in switched off. Insert-only: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE TABLE money.enforcement_packet_log (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL,
  unit_id         uuid NOT NULL,
  packet_id       uuid REFERENCES money.enforcement_packet(id),
  act             text NOT NULL CHECK (act IN ('ISSUE', 'READ')),
  actor           uuid REFERENCES registry.party(id),
  login_issuer    text,
  login_subject   text,
  rule_id         text NOT NULL CHECK (rule_id = 'OPEN' OR rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  at              timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT enforcement_packet_log_issue_names_it CHECK (act <> 'ISSUE' OR packet_id IS NOT NULL)
);
CREATE INDEX enforcement_packet_log_unit ON money.enforcement_packet_log (unit_id, at);
CREATE RULE enforcement_packet_log_no_update AS ON UPDATE TO money.enforcement_packet_log DO INSTEAD NOTHING;
CREATE RULE enforcement_packet_log_no_delete AS ON DELETE TO money.enforcement_packet_log DO INSTEAD NOTHING;
CREATE FUNCTION money.enforcement_packet_log_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'money.enforcement_packet_log is the record of who issued and read a packet, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER enforcement_packet_log_no_truncate BEFORE TRUNCATE ON money.enforcement_packet_log
  FOR EACH STATEMENT EXECUTE FUNCTION money.enforcement_packet_log_keeps_its_entries();
