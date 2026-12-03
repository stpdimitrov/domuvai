-- GA-MIN-02b. Rule: PM-SEC-004 — every read of an assembly's minutes, one row per attempt. The minutes carry each person's
-- holding and how each item was voted, so their read is entered as a read of the votes is (`assembly.vote_read`): who
-- asked (the party the sign-in is tied to, and the login), which assembly of which entrance, when, and how it was
-- decided — SERVED, REFUSED citing its rule, or OPEN (sign-in switched off: given to nobody, and entered so). A table of
-- its own, so `vote_read` — one row per item — keeps every constraint it has. The entrance and assembly are what was
-- asked: a refused reader may ask under any id, so neither is a reference. Insert-only for the application: an UPDATE or
-- a DELETE changes nothing, and a TRUNCATE is refused.
CREATE TABLE assembly.minutes_read (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL,
  assembly_id     uuid NOT NULL,
  actor           uuid REFERENCES registry.party(id),
  login_issuer    text,
  login_subject   text,
  at              timestamptz NOT NULL,
  outcome         text NOT NULL CHECK (outcome IN ('SERVED','REFUSED','OPEN')),
  rule_id         text CONSTRAINT minutes_read_rule_id CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  CONSTRAINT minutes_read_served_has_a_reader CHECK (outcome <> 'SERVED' OR actor IS NOT NULL OR login_subject IS NOT NULL),
  CONSTRAINT minutes_read_refusal_cites_its_rule CHECK (outcome <> 'REFUSED' OR rule_id IS NOT NULL),
  CONSTRAINT minutes_read_open_is_nobody CHECK (outcome <> 'OPEN' OR (actor IS NULL AND login_subject IS NULL))
);
CREATE INDEX minutes_read_entrance ON assembly.minutes_read (entrance_id, at);
CREATE RULE minutes_read_no_update AS ON UPDATE TO assembly.minutes_read DO INSTEAD NOTHING;
CREATE RULE minutes_read_no_delete AS ON DELETE TO assembly.minutes_read DO INSTEAD NOTHING;
CREATE FUNCTION assembly.minutes_read_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.minutes_read is the record of who read the minutes, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER minutes_read_no_truncate BEFORE TRUNCATE ON assembly.minutes_read
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.minutes_read_keeps_its_entries();
