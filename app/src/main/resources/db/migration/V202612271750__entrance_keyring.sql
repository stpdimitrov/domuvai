-- SEC10-02 — the per-entrance keyring (ADR-017 §2.3, §2.4).
-- Rule: PM-SEC-010 — each entrance's data-encryption key (DEK), stored only wrapped by the entrance's own key-encryption
-- key (KEK), which never leaves the KMS: a row holds the KEK's id, never a key. Added to, never changed: a rotation
-- adds a version. A wrapped DEK is longer than the 32-byte DEK itself, so a key stored in the clear does not fit.
-- Rule: PM-PMC-007 — under the forced row-level security of RLS-01, by entrance_id.
CREATE TABLE app.entrance_key (
  entrance_id    uuid NOT NULL REFERENCES registry.entrance(id),
  key_version    int  NOT NULL CHECK (key_version >= 1),
  kms_key_id     text NOT NULL CHECK (kms_key_id <> '' AND char_length(kms_key_id) <= 400),
  wrapped_dek    bytea NOT NULL CHECK (octet_length(wrapped_dek) > 32 AND octet_length(wrapped_dek) <= 8192),
  algorithm      text NOT NULL CHECK (algorithm = 'AES-256-GCM'),
  created_at     timestamptz NOT NULL,
  -- the build that wrote the key: no computed basis here, so not PM-SYS-010's engine_version
  software_version text NOT NULL CHECK (software_version <> ''),
  PRIMARY KEY (entrance_id, key_version)
);

CREATE FUNCTION app.entrance_key_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'app.entrance_key is append-only (PM-SEC-010, ADR-017 §2.3: a rotation adds a version, nothing is changed)';
END $$;

GRANT SELECT, INSERT ON app.entrance_key TO domuvai_scoped;
REVOKE UPDATE, DELETE, TRUNCATE ON app.entrance_key FROM domuvai_scoped;
CREATE TRIGGER entrance_key_kept BEFORE UPDATE OR DELETE ON app.entrance_key FOR EACH ROW EXECUTE FUNCTION app.entrance_key_is_kept();
CREATE TRIGGER entrance_key_not_emptied BEFORE TRUNCATE ON app.entrance_key FOR EACH STATEMENT EXECUTE FUNCTION app.entrance_key_is_kept();
ALTER TABLE app.entrance_key ENABLE ROW LEVEL SECURITY;
ALTER TABLE app.entrance_key FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON app.entrance_key
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
