-- PMC-19 — the handover pack of an entrance (Rule: PM-PMC-010): every pack exported, its archive, its manifest with each
-- file's hash, what pins its basis, who exported it and when — the audit trail of what was handed over. Insert-only.
CREATE TABLE evidence.handover_pack (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  on_date         date NOT NULL,
  exported_by     uuid REFERENCES registry.party(id),
  login_issuer    text,
  login_subject   text,
  exported_at     timestamptz NOT NULL DEFAULT now(),
  manifest        jsonb NOT NULL,
  basis           json NOT NULL,                 -- as written: its hash is of these bytes (PM-SYS-010)
  basis_hash      text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version     text NOT NULL,
  engine_version  text NOT NULL,
  content_hash    text NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  archive         bytea NOT NULL CHECK (octet_length(archive) > 0),
  CONSTRAINT handover_pack_is_its_hash CHECK (content_hash = encode(sha256(archive), 'hex'))
);
CREATE INDEX handover_pack_entrance ON evidence.handover_pack (entrance_id, exported_at);

-- Rule: PM-SEC-004 — what was handed over is kept as it was: never changed, removed or emptied.
CREATE TRIGGER handover_pack_no_change BEFORE UPDATE OR DELETE ON evidence.handover_pack
  FOR EACH ROW EXECUTE FUNCTION evidence.documents_are_kept();
CREATE TRIGGER handover_pack_no_truncate BEFORE TRUNCATE ON evidence.handover_pack
  FOR EACH STATEMENT EXECUTE FUNCTION evidence.documents_are_kept();

-- Rule: PM-PMC-007, PM-PMC-008 — the forced entrance policy of V202612212239__evidence_entrance_rls, on this table too.
ALTER TABLE evidence.handover_pack ENABLE ROW LEVEL SECURITY;
ALTER TABLE evidence.handover_pack FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON evidence.handover_pack
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
GRANT SELECT, INSERT ON evidence.handover_pack TO domuvai_scoped;
