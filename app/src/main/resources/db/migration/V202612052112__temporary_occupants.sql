-- Rule: PM-BOOK-002 — temporary occupants (the owner, 2026-12-05: "Record any, no threshold"): a dated entry per unit,
-- a display name and the stay's first and last day. No stay-length cut-off: no rule gives one. No identity number and no
-- address (PM-BOOK-011). That a corrected entry is of the same unit is checked by the application.
-- Rule: PM-SEC-004 — append-only, as registry.owner_user_rights is: an UPDATE or a DELETE changes nothing, a TRUNCATE is
-- refused; a correction is a new row naming the one it corrects, and an entry is corrected at most once.
CREATE TABLE registry.temporary_occupant (
  id            uuid PRIMARY KEY,
  entrance_id   uuid NOT NULL REFERENCES registry.entrance(id),
  unit_id       uuid NOT NULL REFERENCES registry.unit(id),
  display_name  text NOT NULL CHECK (display_name ~ '\S' AND char_length(display_name) <= 200),
  stay_from     date NOT NULL,
  stay_to       date NOT NULL,
  corrects      uuid UNIQUE REFERENCES registry.temporary_occupant(id),
  entered_by    uuid REFERENCES registry.party(id),
  entered_at    timestamptz NOT NULL,
  CONSTRAINT temporary_occupant_stay CHECK (stay_from <= stay_to),
  CONSTRAINT temporary_occupant_not_itself CHECK (corrects <> id)
);
CREATE INDEX temporary_occupant_entrance ON registry.temporary_occupant (entrance_id, unit_id);

CREATE RULE temporary_occupant_no_update AS ON UPDATE TO registry.temporary_occupant DO INSTEAD NOTHING;
CREATE RULE temporary_occupant_no_delete AS ON DELETE TO registry.temporary_occupant DO INSTEAD NOTHING;
CREATE FUNCTION registry.temporary_occupant_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the book''s entries of temporary occupants are not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER temporary_occupant_no_truncate BEFORE TRUNCATE ON registry.temporary_occupant
  FOR EACH STATEMENT EXECUTE FUNCTION registry.temporary_occupant_keeps_its_entries();
