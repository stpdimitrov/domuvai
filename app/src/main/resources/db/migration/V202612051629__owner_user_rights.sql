-- Rule: PM-BOOK-002 — agreed owner–user rights (the owner's answer on #437 Q2, 2026-12-05): a dated entry per unit naming
-- the owner and the user, the agreed terms as a short text and an optional document reference. No split of charges.
-- That both parties, and a corrected entry, are the unit's own entrance's is checked by the application.
-- Rule: PM-SEC-004 — append-only, as registry.book_disclosure is: an UPDATE or a DELETE changes nothing, a TRUNCATE is
-- refused; a correction is a new row naming the one it corrects, and an entry is corrected at most once.
CREATE TABLE registry.owner_user_rights (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  unit_id         uuid NOT NULL REFERENCES registry.unit(id),
  owner_party_id  uuid NOT NULL REFERENCES registry.party(id),
  user_party_id   uuid NOT NULL REFERENCES registry.party(id),
  agreed_on       date NOT NULL,
  terms           text NOT NULL CHECK (terms ~ '\S' AND char_length(terms) <= 500),
  document_ref    text CHECK (document_ref ~ '\S' AND char_length(document_ref) <= 500),
  corrects        uuid UNIQUE REFERENCES registry.owner_user_rights(id),
  entered_by      uuid REFERENCES registry.party(id),
  entered_at      timestamptz NOT NULL,
  CONSTRAINT owner_user_rights_two_parties CHECK (owner_party_id <> user_party_id),
  CONSTRAINT owner_user_rights_not_itself CHECK (corrects <> id)
);
CREATE INDEX owner_user_rights_entrance ON registry.owner_user_rights (entrance_id, unit_id);

CREATE RULE owner_user_rights_no_update AS ON UPDATE TO registry.owner_user_rights DO INSTEAD NOTHING;
CREATE RULE owner_user_rights_no_delete AS ON DELETE TO registry.owner_user_rights DO INSTEAD NOTHING;
CREATE FUNCTION registry.owner_user_rights_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the book''s entries of agreed owner–user rights are not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER owner_user_rights_no_truncate BEFORE TRUNCATE ON registry.owner_user_rights
  FOR EACH STATEMENT EXECUTE FUNCTION registry.owner_user_rights_keeps_its_entries();
