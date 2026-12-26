-- REG-ORPHAN (#451 item 1, the owner's decision of 2026-12-26: "Link them, list the rest").
-- Rule: PM-BOOK-002, PM-BOOK-011 — a party belongs to one entrance, and only that entrance's book may name it.
--
-- V202611081620 tied each party to the entrance whose book names it and left the rest with a NULL entrance, under a
-- NOT VALID check. The rest are tied by the application at start (registry's PartyEntranceTie), not here: the entrance
-- a party is shown in is read from its mandates, which are identity_org's, and a query naming another module's schema
-- is refused (ADR-003 point 2). Each tie is written here, insert-only: which party, to which entrance, on which
-- mandates, when. Nothing is deleted; a party with no entrance shown, or several, stays NULL and is listed.
CREATE TABLE registry.party_entrance_tie (
  id           uuid PRIMARY KEY,
  party_id     uuid NOT NULL REFERENCES registry.party(id),
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  mandate_ids  uuid[] NOT NULL CHECK (cardinality(mandate_ids) > 0),
  at           timestamptz NOT NULL,
  CONSTRAINT party_entrance_tie_once UNIQUE (party_id)
);
CREATE RULE party_entrance_tie_no_update AS ON UPDATE TO registry.party_entrance_tie DO INSTEAD NOTHING;
CREATE RULE party_entrance_tie_no_delete AS ON DELETE TO registry.party_entrance_tie DO INSTEAD NOTHING;
CREATE FUNCTION registry.party_entrance_tie_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'registry.party_entrance_tie is the record of how a party came to its entrance, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER party_entrance_tie_no_truncate BEFORE TRUNCATE ON registry.party_entrance_tie
  FOR EACH STATEMENT EXECUTE FUNCTION registry.party_entrance_tie_keeps_its_entries();

-- Under the one registry policy (V202612210916): a tie is seen and written only in its entrance's scope or SYSTEM's.
ALTER TABLE registry.party_entrance_tie ENABLE ROW LEVEL SECURITY;
ALTER TABLE registry.party_entrance_tie FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON registry.party_entrance_tie
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());

-- The check is validated where no party is left without an entrance: a database with none (a new deployment, every
-- test) holds it from here on. Where some remain the database refuses to validate it, so it stays NOT VALID — new
-- parties are still held to it — until a later migration validates it once the tie and the administrator have
-- resolved them. (SYSTEM: under FORCE RLS a non-superuser owner sees no row without it.)
DO $$
BEGIN
  PERFORM set_config('app.entrances', 'SYSTEM', true);
  IF NOT EXISTS (SELECT 1 FROM registry.party WHERE entrance_id IS NULL) THEN
    ALTER TABLE registry.party VALIDATE CONSTRAINT party_registered_in_an_entrance;
  END IF;
  PERFORM set_config('app.entrances', '', true);
END $$;
