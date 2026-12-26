-- EVD-05 — the constative protocol of a breach, as generated (Rule: PM-DOC-003): the document it is, the violation it
-- records, and who must sign it, fixed on the day it was drawn by the governance then in office — every member of the
-- management board, or, with no board, the manager and the law's number of owners or users (zues.law, held here as
-- read that day). Its signatures are recorded beside it,
-- each over the document's own hash, one per person; neither table is ever changed or emptied (PM-SEC-004). No foreign
-- key to evidence.document: the retention pass may remove the document in its time (PM-DOC-005), and the record of
-- who signed it stays, as the case-file export log does.
CREATE TABLE evidence.constative_protocol (
  document_id    uuid PRIMARY KEY,
  content_hash   text NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  entrance_id    uuid NOT NULL REFERENCES registry.entrance(id),
  violation_id   uuid NOT NULL,
  executive      text NOT NULL CHECK (executive IN ('BOARD', 'MANAGER')),
  board_members  uuid[] NOT NULL,
  manager_party  uuid REFERENCES registry.party(id),
  owners_or_users integer NOT NULL CHECK (owners_or_users >= 0),
  drawn_on       date NOT NULL,
  drawn_by       uuid NOT NULL REFERENCES registry.party(id),
  recorded_at    timestamptz NOT NULL,
  CONSTRAINT constative_protocol_signatories CHECK (
    (executive = 'BOARD' AND cardinality(board_members) > 0 AND manager_party IS NULL AND owners_or_users = 0)
    OR (executive = 'MANAGER' AND cardinality(board_members) = 0 AND manager_party IS NOT NULL)),
  CONSTRAINT constative_protocol_signable UNIQUE (document_id, entrance_id, content_hash)
);
CREATE INDEX constative_protocol_violation ON evidence.constative_protocol (entrance_id, violation_id);

CREATE TABLE evidence.constative_protocol_signature (
  document_id  uuid NOT NULL,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  party_id     uuid NOT NULL REFERENCES registry.party(id),
  capacity     text NOT NULL CHECK (capacity IN ('BOARD_MEMBER', 'MANAGER', 'OWNER_OR_USER')),
  signed_hash  text NOT NULL,
  signed_at    timestamptz NOT NULL,
  PRIMARY KEY (document_id, party_id),
  CONSTRAINT constative_protocol_signature_of_its_hash FOREIGN KEY (document_id, entrance_id, signed_hash)
    REFERENCES evidence.constative_protocol (document_id, entrance_id, content_hash)
);

-- Rule: PM-SEC-004 — a protocol and its signatures are kept as they were.
CREATE TRIGGER constative_protocol_no_change BEFORE UPDATE OR DELETE ON evidence.constative_protocol
  FOR EACH ROW EXECUTE FUNCTION evidence.documents_are_kept();
CREATE TRIGGER constative_protocol_no_truncate BEFORE TRUNCATE ON evidence.constative_protocol
  FOR EACH STATEMENT EXECUTE FUNCTION evidence.documents_are_kept();
CREATE TRIGGER constative_protocol_signature_no_change BEFORE UPDATE OR DELETE ON evidence.constative_protocol_signature
  FOR EACH ROW EXECUTE FUNCTION evidence.documents_are_kept();
CREATE TRIGGER constative_protocol_signature_no_truncate BEFORE TRUNCATE ON evidence.constative_protocol_signature
  FOR EACH STATEMENT EXECUTE FUNCTION evidence.documents_are_kept();

-- Rule: PM-PMC-007, PM-PMC-008 — the forced entrance policy of V202612212239__evidence_entrance_rls, on these tables too.
ALTER TABLE evidence.constative_protocol ENABLE ROW LEVEL SECURITY;
ALTER TABLE evidence.constative_protocol FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON evidence.constative_protocol
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
GRANT SELECT, INSERT ON evidence.constative_protocol TO domuvai_scoped;
ALTER TABLE evidence.constative_protocol_signature ENABLE ROW LEVEL SECURITY;
ALTER TABLE evidence.constative_protocol_signature FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON evidence.constative_protocol_signature
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
GRANT SELECT, INSERT ON evidence.constative_protocol_signature TO domuvai_scoped;
