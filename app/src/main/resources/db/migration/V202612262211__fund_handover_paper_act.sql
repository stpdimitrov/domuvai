-- Rule: PM-GOV-018 — the outgoing side's signature of a fund handover act given on paper, beside the qualified path
-- (fund_handover_signature): recorded by the incoming keeper or the administrator, with the reference of the document
-- that evidences it and the statement's hash it covers (a foreign key refuses any other hash). One per statement;
-- never changed or deleted (PM-SEC-004): who recorded it, as which, and when, is its audit.
CREATE TABLE money.fund_handover_paper_act (
  id                uuid PRIMARY KEY,
  statement_id      uuid NOT NULL,
  entrance_id       uuid NOT NULL REFERENCES registry.entrance(id),
  signed_hash       text NOT NULL,
  evidence_ref      text NOT NULL CONSTRAINT fund_handover_paper_act_evidence CHECK (btrim(evidence_ref) <> ''),
  signed_on         date NOT NULL,
  recorded_as       text NOT NULL CONSTRAINT fund_handover_paper_act_recorded_as CHECK (recorded_as IN ('INCOMING', 'ADMINISTRATOR')),
  recorded_by_party uuid REFERENCES registry.party(id),
  login_issuer      text,
  login_subject     text,
  recorded_on       date NOT NULL,
  recorded_at       timestamptz NOT NULL,
  CONSTRAINT fund_handover_paper_act_of_its_hash FOREIGN KEY (statement_id, entrance_id, signed_hash)
    REFERENCES money.fund_handover_statement (id, entrance_id, basis_hash),
  CONSTRAINT fund_handover_paper_act_one_per_statement UNIQUE (statement_id),
  CONSTRAINT fund_handover_paper_act_signed_by_then CHECK (signed_on <= recorded_on),
  CONSTRAINT fund_handover_paper_act_incoming_named CHECK (recorded_as <> 'INCOMING' OR recorded_by_party IS NOT NULL)
);
CREATE RULE fund_handover_paper_act_no_update AS ON UPDATE TO money.fund_handover_paper_act DO INSTEAD NOTHING;
CREATE RULE fund_handover_paper_act_no_delete AS ON DELETE TO money.fund_handover_paper_act DO INSTEAD NOTHING;

GRANT SELECT, INSERT ON money.fund_handover_paper_act TO domuvai_scoped;
REVOKE UPDATE, DELETE ON money.fund_handover_paper_act FROM domuvai_scoped;
ALTER TABLE money.fund_handover_paper_act ENABLE ROW LEVEL SECURITY;
ALTER TABLE money.fund_handover_paper_act FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON money.fund_handover_paper_act
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
