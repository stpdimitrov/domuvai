-- AI-05. Rule: PM-AI-002 — a person releases an agent-drafted notice (ADR-016 §2.4 step 4): who released it (the party
-- and the sign-in tied to it), when, the office they held at that moment (derived, never stated), the proposal released
-- and the hash it was drafted with, and the exact content approved with its hash — the edited text when the person
-- corrected it, so the two hashes differ. Rule: PM-AI-010 — only a draft that passed the notice's mandatory fields is
-- kept. Added, never changed. agent.proposal is another module's: no foreign key across schemas (ADR-003).
CREATE TABLE assembly.notice_release (
  id                uuid PRIMARY KEY,
  entrance_id       uuid NOT NULL REFERENCES registry.entrance(id),
  assembly_id       uuid NOT NULL REFERENCES assembly.assembly(id),
  proposal_id       uuid NOT NULL UNIQUE,
  proposed_hash     text NOT NULL CHECK (proposed_hash ~ '^[0-9a-f]{64}$'),
  content           text NOT NULL CHECK (content ~ '\S'),
  content_hash      text NOT NULL,
  released_by       uuid NOT NULL REFERENCES registry.party(id),
  login_issuer      text NOT NULL CHECK (login_issuer ~ '\S'),
  login_subject     text NOT NULL CHECK (login_subject ~ '\S'),
  role_held         text NOT NULL CHECK (role_held IN ('MB', 'BM', 'CTL')),   -- the office the assembly was convened in
  -- what the released notice states, as the records stood at the release (PM-GA-006): a posting must state the same
  stated_scheduled_at timestamptz NOT NULL,
  stated_place      text NOT NULL CHECK (stated_place ~ '\S'),
  stated_agenda     text NOT NULL CHECK (stated_agenda ~ '\S'),
  released_at       timestamptz NOT NULL,
  basis             text NOT NULL,   -- the proposal's grounding as stored, canonical JSON kept as text
  basis_hash        text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version       text NOT NULL CHECK (law_version ~ '\S'),
  engine_version    text NOT NULL CHECK (engine_version ~ '\S'),
  CONSTRAINT notice_release_hash_is_the_content CHECK (content_hash = encode(sha256(convert_to(content, 'UTF8')), 'hex')),
  UNIQUE (id, proposal_id, assembly_id, entrance_id)
);
CREATE INDEX notice_release_assembly ON assembly.notice_release (assembly_id);
CREATE FUNCTION assembly.releases_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'assembly.% is append-only (PM-AI-002: who released which draft is kept)', TG_TABLE_NAME;
END $$;
CREATE TRIGGER notice_release_kept BEFORE UPDATE OR DELETE ON assembly.notice_release
  FOR EACH ROW EXECUTE FUNCTION assembly.releases_are_kept();
CREATE TRIGGER notice_release_not_emptied BEFORE TRUNCATE ON assembly.notice_release
  FOR EACH STATEMENT EXECUTE FUNCTION assembly.releases_are_kept();
GRANT SELECT, INSERT ON assembly.notice_release TO domuvai_scoped;
REVOKE UPDATE, DELETE ON assembly.notice_release FROM domuvai_scoped;
ALTER TABLE assembly.notice_release ENABLE ROW LEVEL SECURITY;
ALTER TABLE assembly.notice_release FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON assembly.notice_release
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());

-- Rule: PM-AI-002 — ADR-009 §4.4: a posted notice of agent origin names the proposal and that proposal's release, of
-- this same assembly and entrance, and states exactly what the release stated. Origin is not the client's to declare:
-- while a release stating this assembly as it stands exists, a posting that names none is refused. A release the
-- assembly outgrew (moved, an item added or taken off) states another meeting, binds nothing, and cannot be posted.
-- Rows before this migration name neither, so the checks hold on them.
ALTER TABLE assembly.notice_posting ADD COLUMN proposal_id uuid;
ALTER TABLE assembly.notice_posting ADD COLUMN notice_release_id uuid;
ALTER TABLE assembly.notice_posting ADD CONSTRAINT notice_posting_agent_origin_released
  CHECK ((proposal_id IS NULL) = (notice_release_id IS NULL));
ALTER TABLE assembly.notice_posting ADD CONSTRAINT notice_posting_release_of_its_proposal
  FOREIGN KEY (notice_release_id, proposal_id, assembly_id, entrance_id)
  REFERENCES assembly.notice_release (id, proposal_id, assembly_id, entrance_id);
CREATE FUNCTION assembly.notice_posting_states_its_release() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.notice_release_id IS NOT NULL THEN
    IF NOT EXISTS (SELECT 1 FROM assembly.notice_release r WHERE r.id = NEW.notice_release_id
                   AND r.stated_scheduled_at = NEW.stated_scheduled_at AND r.stated_place = NEW.stated_place
                   AND r.stated_agenda = NEW.stated_agenda) THEN
      RAISE EXCEPTION 'notice_posting_states_its_release: the posting states other than the release it names (PM-AI-002)'
        USING ERRCODE = 'check_violation';
    END IF;
  ELSIF EXISTS (SELECT 1 FROM assembly.notice_release r WHERE r.assembly_id = NEW.assembly_id
                AND r.stated_scheduled_at = NEW.stated_scheduled_at AND r.stated_place = NEW.stated_place
                AND r.stated_agenda = NEW.stated_agenda) THEN
    RAISE EXCEPTION 'notice_posting_names_its_release: this notice was released from an agent draft, and its posting names that release (PM-AI-002)'
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER notice_posting_states_its_release BEFORE INSERT ON assembly.notice_posting
  FOR EACH ROW EXECUTE FUNCTION assembly.notice_posting_states_its_release();
