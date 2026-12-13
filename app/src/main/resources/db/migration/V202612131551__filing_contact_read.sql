-- REG-03d. Rule: PM-REG-003, PM-SEC-004 — every serving of a management-body member's contacts in a municipal filing
-- packet is entered: which entrance and filing task, whose contacts (the party), who read them (the sign-in's party and
-- login), when, and the policy's rule that allowed it — OPEN with sign-in switched off. Insert-only: an UPDATE or a
-- DELETE changes nothing, a TRUNCATE is refused.
CREATE TABLE compliance.filing_contact_read (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  task_id         uuid NOT NULL REFERENCES compliance.statutory_task(id),
  party_id        uuid NOT NULL REFERENCES registry.party(id),
  actor           uuid REFERENCES registry.party(id),
  login_issuer    text,
  login_subject   text,
  rule_id         text NOT NULL CHECK (rule_id = 'OPEN' OR rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  at              timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX filing_contact_read_entrance ON compliance.filing_contact_read (entrance_id, at);
CREATE RULE filing_contact_read_no_update AS ON UPDATE TO compliance.filing_contact_read DO INSTEAD NOTHING;
CREATE RULE filing_contact_read_no_delete AS ON DELETE TO compliance.filing_contact_read DO INSTEAD NOTHING;
CREATE FUNCTION compliance.filing_contact_read_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'compliance.filing_contact_read is the record of who read a member''s contacts, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER filing_contact_read_no_truncate BEFORE TRUNCATE ON compliance.filing_contact_read
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.filing_contact_read_keeps_its_entries();
