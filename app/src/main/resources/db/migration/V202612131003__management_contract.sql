-- ORG-07a. Rules: PM-ORG-006, PM-ORG-007 — a closed complex's management contract (чл. 2 ал. 1–2 ЗУЕС): the notarised
-- contract between developer and owners, the stored copy of it, and the Registry Agency entry that makes it opposable
-- to later buyers. Recorded only for an entrance whose management form is CLOSED_COMPLEX (the service checks; the form
-- is the entrance's). Append-only: a correction or a new contract supersedes the latest record, never edits it — one
-- first record per entrance, each record superseded at most once. An UPDATE or a DELETE changes nothing, and a
-- TRUNCATE is refused.
CREATE TABLE registry.management_contract (
  id                   uuid PRIMARY KEY,
  entrance_id          uuid NOT NULL REFERENCES registry.entrance(id),
  notary_deed          text NOT NULL CONSTRAINT management_contract_deed CHECK (btrim(notary_deed) <> ''),
  deed_date            date NOT NULL,
  entry_reference      text CONSTRAINT management_contract_entry CHECK (btrim(entry_reference) <> ''),
  entry_date           date,
  document_id          uuid NOT NULL,
  document_hash        text NOT NULL CONSTRAINT management_contract_document_hash CHECK (document_hash ~ '^[0-9a-f]{64}$'),
  supersedes           uuid UNIQUE,
  login_issuer         text,
  login_subject        text,
  recorded_at          timestamptz NOT NULL,
  CONSTRAINT management_contract_of_entrance UNIQUE (id, entrance_id),
  CONSTRAINT management_contract_supersedes_its_own FOREIGN KEY (supersedes, entrance_id)
    REFERENCES registry.management_contract (id, entrance_id),
  CONSTRAINT management_contract_entry_whole CHECK ((entry_reference IS NULL) = (entry_date IS NULL)),
  CONSTRAINT management_contract_entry_after_deed CHECK (entry_date IS NULL OR entry_date >= deed_date),
  CONSTRAINT management_contract_login_whole CHECK ((login_issuer IS NULL) = (login_subject IS NULL))
);
CREATE UNIQUE INDEX management_contract_one_first ON registry.management_contract (entrance_id) WHERE supersedes IS NULL;
CREATE RULE management_contract_no_update AS ON UPDATE TO registry.management_contract DO INSTEAD NOTHING;
CREATE RULE management_contract_no_delete AS ON DELETE TO registry.management_contract DO INSTEAD NOTHING;
CREATE FUNCTION registry.management_contract_keeps_its_records() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'registry.management_contract holds a closed complex''s management contracts, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER management_contract_no_truncate BEFORE TRUNCATE ON registry.management_contract
  FOR EACH STATEMENT EXECUTE FUNCTION registry.management_contract_keeps_its_records();
