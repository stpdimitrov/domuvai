-- REG-06 — Rule: PM-REG-003, PM-SEC-004, PM-BOOK-011. The filing names the building's identifier and the management
-- body's members' contacts; until now nothing wrote them. Each write is a row here, never edited: who entered it, when,
-- and from which entrance. The current value is the newest row's, kept beside it in registry.condominium's identifier
-- columns and registry.party.contact by the same transaction, so the filing's reads are unchanged. No format is checked
-- beyond trimmed text with something in it: no rule gives a format for either identifier, a phone or an e-mail.
-- A contact is personal data: it is read through the book's own decision, never in a list other residents read.
CREATE TABLE registry.condominium_identifier_entry (
  id              uuid PRIMARY KEY,
  condominium_id  uuid NOT NULL REFERENCES registry.condominium(id),
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  cadastral_id    text CHECK (cadastral_id ~ '\S' AND cadastral_id = btrim(cadastral_id) AND char_length(cadastral_id) <= 200),
  eis_code        text CHECK (eis_code ~ '\S' AND eis_code = btrim(eis_code) AND char_length(eis_code) <= 200),
  entered_by      uuid REFERENCES registry.party(id),
  entered_at      timestamptz NOT NULL
);
CREATE INDEX condominium_identifier_entry_of ON registry.condominium_identifier_entry (condominium_id, entered_at);

CREATE TABLE registry.party_contact_entry (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  party_id     uuid NOT NULL,
  phone        text CHECK (phone ~ '\S' AND phone = btrim(phone) AND char_length(phone) <= 200),
  email        text CHECK (email ~ '\S' AND email = btrim(email) AND char_length(email) <= 200),
  entered_by   uuid REFERENCES registry.party(id),
  entered_at   timestamptz NOT NULL,
  -- the party is the entrance's own (ADR-005): the key BOOK-02e gave registry.party
  CONSTRAINT party_contact_entry_party_of_its_entrance FOREIGN KEY (party_id, entrance_id) REFERENCES registry.party (id, entrance_id)
);
CREATE INDEX party_contact_entry_of ON registry.party_contact_entry (party_id, entered_at);

-- Rule: PM-SEC-004 — append-only: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE RULE condominium_identifier_entry_no_update AS ON UPDATE TO registry.condominium_identifier_entry DO INSTEAD NOTHING;
CREATE RULE condominium_identifier_entry_no_delete AS ON DELETE TO registry.condominium_identifier_entry DO INSTEAD NOTHING;
CREATE RULE party_contact_entry_no_update AS ON UPDATE TO registry.party_contact_entry DO INSTEAD NOTHING;
CREATE RULE party_contact_entry_no_delete AS ON DELETE TO registry.party_contact_entry DO INSTEAD NOTHING;
CREATE FUNCTION registry.filing_particulars_keep_their_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the entries of the building''s identifiers and the parties'' contacts are not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER condominium_identifier_entry_no_truncate BEFORE TRUNCATE ON registry.condominium_identifier_entry
  FOR EACH STATEMENT EXECUTE FUNCTION registry.filing_particulars_keep_their_entries();
CREATE TRIGGER party_contact_entry_no_truncate BEFORE TRUNCATE ON registry.party_contact_entry
  FOR EACH STATEMENT EXECUTE FUNCTION registry.filing_particulars_keep_their_entries();
