-- CMP-DEMOTE-NOTICE (#1236). Rule: PM-AI-014 — "A capability whose correction rate crosses the threshold is demoted
-- automatically and the owner is notified." The notice to the entrance's holder, from the agent's CapabilityDemoted
-- event: not a statutory task — no due date, on no calendar and no penalty register. One per demotion, however often the
-- event is delivered. It names no person; its holder is whoever the policy derives on the day of reading (ADR-002).
-- Rule: PM-SEC-004 — added, never changed nor removed.
-- Rule: PM-PMC-007 — entrance_id under forced row-level security.
CREATE TABLE compliance.demotion_notice (
  id                    uuid PRIMARY KEY,
  class_log_id          uuid NOT NULL,                       -- the agent's row; another module's, so no foreign key (ADR-003)
  entrance_id           uuid NOT NULL REFERENCES registry.entrance(id),
  capability            text NOT NULL,
  previous_class        text NOT NULL,
  new_class             text NOT NULL,
  demoted_on            date NOT NULL,
  model_provider        text NOT NULL,
  model_id              text NOT NULL,
  model_version         text NOT NULL,
  released              integer NOT NULL CHECK (released > 0),
  corrected             integer NOT NULL CHECK (corrected >= 0 AND corrected <= released),
  correction_threshold  text NOT NULL,
  measured_over         text NOT NULL,                       -- the window, an ISO duration
  basis                 text NOT NULL,
  basis_hash            text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version           text NOT NULL,
  engine_version        text NOT NULL,
  created_at            timestamptz NOT NULL,
  CONSTRAINT demotion_notice_once UNIQUE (class_log_id, entrance_id),
  CONSTRAINT demotion_notice_in_entrance UNIQUE (id, entrance_id)
);
COMMENT ON TABLE compliance.demotion_notice IS 'The notice that an assistant capability was demoted in an entrance (PM-AI-014); added, never changed.';

-- Who has seen a notice: one row per notice and login, beside it — the notice is never edited.
CREATE TABLE compliance.demotion_notice_seen (
  notice_id        uuid NOT NULL,
  entrance_id      uuid NOT NULL,
  seen_by_issuer   text NOT NULL CHECK (seen_by_issuer ~ '\S'),
  seen_by_subject  text NOT NULL CHECK (seen_by_subject ~ '\S'),
  role             text NOT NULL CHECK (role ~ '^[A-Z][A-Z_]*$'),     -- the derived role that carried the mark
  seen_at          timestamptz NOT NULL,
  CONSTRAINT demotion_notice_seen_once PRIMARY KEY (notice_id, seen_by_issuer, seen_by_subject),
  CONSTRAINT demotion_notice_seen_notice FOREIGN KEY (notice_id, entrance_id) REFERENCES compliance.demotion_notice (id, entrance_id)
);
COMMENT ON TABLE compliance.demotion_notice_seen IS 'Who marked a demotion notice seen (PM-AI-014, PM-SEC-004); added, never changed.';

CREATE FUNCTION compliance.demotion_notice_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'a demotion notice and who saw it are records: added, never changed nor removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER demotion_notice_kept BEFORE UPDATE OR DELETE ON compliance.demotion_notice
  FOR EACH ROW EXECUTE FUNCTION compliance.demotion_notice_is_kept();
CREATE TRIGGER demotion_notice_not_emptied BEFORE TRUNCATE ON compliance.demotion_notice
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.demotion_notice_is_kept();
CREATE TRIGGER demotion_notice_seen_kept BEFORE UPDATE OR DELETE ON compliance.demotion_notice_seen
  FOR EACH ROW EXECUTE FUNCTION compliance.demotion_notice_is_kept();
CREATE TRIGGER demotion_notice_seen_not_emptied BEFORE TRUNCATE ON compliance.demotion_notice_seen
  FOR EACH STATEMENT EXECUTE FUNCTION compliance.demotion_notice_is_kept();

GRANT SELECT, INSERT ON compliance.demotion_notice, compliance.demotion_notice_seen TO domuvai_scoped;
REVOKE UPDATE, DELETE ON compliance.demotion_notice, compliance.demotion_notice_seen FROM domuvai_scoped;
ALTER TABLE compliance.demotion_notice ENABLE ROW LEVEL SECURITY;
ALTER TABLE compliance.demotion_notice FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON compliance.demotion_notice
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
ALTER TABLE compliance.demotion_notice_seen ENABLE ROW LEVEL SECURITY;
ALTER TABLE compliance.demotion_notice_seen FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON compliance.demotion_notice_seen
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
