-- Rule: PM-FUND-010 — both parties sign the fund handover statement (ADR-015). Each side's signature is recorded beside
-- the statement, never written into its basis: the party it names on that side, the hash signed, the provider and its
-- own signature artefact exactly as returned, and when it was signed. At most one per side; a signature over any other
-- hash than the statement's is refused by the foreign key; never changed or deleted (PM-SEC-004).
ALTER TABLE money.fund_handover_statement
  ADD CONSTRAINT fund_handover_statement_signable UNIQUE (id, entrance_id, basis_hash);
CREATE TABLE money.fund_handover_signature (
  id            uuid PRIMARY KEY,
  statement_id  uuid NOT NULL,
  entrance_id   uuid NOT NULL REFERENCES registry.entrance(id),
  side          text NOT NULL CONSTRAINT fund_handover_signature_side CHECK (side IN ('OUTGOING', 'INCOMING')),
  signer_party  uuid NOT NULL REFERENCES registry.party(id),
  signed_hash   text NOT NULL,
  provider      text NOT NULL CONSTRAINT fund_handover_signature_provider CHECK (provider <> ''),
  signature     text NOT NULL CONSTRAINT fund_handover_signature_artefact CHECK (signature <> ''),
  signed_at     timestamptz NOT NULL,
  recorded_at   timestamptz NOT NULL,
  CONSTRAINT fund_handover_signature_of_its_hash FOREIGN KEY (statement_id, entrance_id, signed_hash)
    REFERENCES money.fund_handover_statement (id, entrance_id, basis_hash),
  CONSTRAINT fund_handover_signature_one_per_side UNIQUE (statement_id, side)
);
CREATE RULE fund_handover_signature_no_update AS ON UPDATE TO money.fund_handover_signature DO INSTEAD NOTHING;
CREATE RULE fund_handover_signature_no_delete AS ON DELETE TO money.fund_handover_signature DO INSTEAD NOTHING;
-- Each side is signed by the party the statement names on it, and by nobody else.
CREATE FUNCTION money.fund_handover_signature_by_the_named_party() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM money.fund_handover_statement s
     WHERE s.id = NEW.statement_id
       AND NEW.signer_party = CASE NEW.side WHEN 'OUTGOING' THEN s.outgoing_party ELSE s.incoming_party END
  ) THEN
    RAISE EXCEPTION 'the % side of handover statement % is signed by the party it names', NEW.side, NEW.statement_id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER fund_handover_signature_by_the_named_party BEFORE INSERT ON money.fund_handover_signature
  FOR EACH ROW EXECUTE FUNCTION money.fund_handover_signature_by_the_named_party();
