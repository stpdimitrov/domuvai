-- Rule: PM-FEE-005 — a household member's month and year of birth, so a child is not counted for the management and
-- maintenance charges before the period after their sixth birthday. The month and year only, never the day: charges are
-- billed by the calendar month, and the month of the birthday is all the count needs (data minimisation, GDPR art. 5(1)(c)).
-- Stored as the first day of that month.
-- Rule: PM-SEC-004 — append-only, as registry.temporary_occupant is: an UPDATE or a DELETE changes nothing, a TRUNCATE is
-- refused. A correction is a new row naming the one it replaces; a member has one first entry, and an entry is corrected
-- at most once, so the entry in force is the one nothing corrects. Who entered it and when is kept on the row.
-- Rule: PM-SEC-005 — registered in compliance.Register under OCCUPANTS.
ALTER TABLE registry.household_member ADD CONSTRAINT household_member_id_entrance UNIQUE (id, entrance_id);

CREATE TABLE registry.household_member_birth (
  id            uuid PRIMARY KEY,
  entrance_id   uuid NOT NULL REFERENCES registry.entrance(id),
  member_id     uuid NOT NULL,
  born_in       date NOT NULL CONSTRAINT household_member_birth_month_only CHECK (date_trunc('month', born_in)::date = born_in),
  corrects      uuid UNIQUE REFERENCES registry.household_member_birth(id),
  entered_by    uuid REFERENCES registry.party(id),
  entered_at    timestamptz NOT NULL,
  CONSTRAINT household_member_birth_member_in_entrance FOREIGN KEY (member_id, entrance_id) REFERENCES registry.household_member (id, entrance_id),
  CONSTRAINT household_member_birth_not_itself CHECK (corrects <> id)
);
CREATE UNIQUE INDEX household_member_birth_one_first ON registry.household_member_birth (member_id) WHERE corrects IS NULL;
CREATE INDEX household_member_birth_entrance ON registry.household_member_birth (entrance_id, member_id);

CREATE RULE household_member_birth_no_update AS ON UPDATE TO registry.household_member_birth DO INSTEAD NOTHING;
CREATE RULE household_member_birth_no_delete AS ON DELETE TO registry.household_member_birth DO INSTEAD NOTHING;
CREATE FUNCTION registry.household_member_birth_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the book''s entries of a member''s month of birth are not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER household_member_birth_no_truncate BEFORE TRUNCATE ON registry.household_member_birth
  FOR EACH STATEMENT EXECUTE FUNCTION registry.household_member_birth_keeps_its_entries();

-- RLS-02 — under the entrance policy every registry table with entrance_id carries.
ALTER TABLE registry.household_member_birth ENABLE ROW LEVEL SECURITY;
ALTER TABLE registry.household_member_birth FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON registry.household_member_birth
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
