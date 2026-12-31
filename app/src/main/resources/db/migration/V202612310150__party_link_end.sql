-- REG-UNLINKDATE — Rule: PM-BOOK-010. A retention pass removes the party from a past household row, and with it the only
-- thing that dated the party's contacts. It now records, per unlinked row, the day that stay ended for the retention (the
-- later of valid_to and end_recorded_on), so a later pass can still date them. Rows unlinked before this have no such
-- record and none is made up for them. Append-only: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE TABLE registry.party_link_end (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  party_id     uuid NOT NULL,
  ended_on     date NOT NULL,
  recorded_on  date NOT NULL,
  CONSTRAINT party_link_end_party_of_entrance FOREIGN KEY (party_id, entrance_id) REFERENCES registry.party (id, entrance_id)
);
CREATE INDEX party_link_end_entrance ON registry.party_link_end (entrance_id, party_id);

-- Under the one registry policy (V202612210916).
ALTER TABLE registry.party_link_end ENABLE ROW LEVEL SECURITY;
ALTER TABLE registry.party_link_end FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON registry.party_link_end
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());

CREATE RULE party_link_end_no_update AS ON UPDATE TO registry.party_link_end DO INSTEAD NOTHING;
CREATE RULE party_link_end_no_delete AS ON DELETE TO registry.party_link_end DO INSTEAD NOTHING;
CREATE FUNCTION registry.party_link_end_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the recorded ends of unlinked household rows are not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER party_link_end_no_truncate BEFORE TRUNCATE ON registry.party_link_end
  FOR EACH STATEMENT EXECUTE FUNCTION registry.party_link_end_kept();
