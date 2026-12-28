-- SEC10-22 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3, #1398). The agenda a notice states, and the released notice's
-- text, repeat the items' words, which may name a person: they are stored only sealed, under the entrance's own key.
-- New writes leave the plaintext columns NULL; a later slice drops them. A sealed value has a random nonce, so the
-- agenda is compared by the SHA-256 of its plaintext, as the released text already is by content_hash (PM-AI-002).
ALTER TABLE assembly.notice_posting ADD COLUMN stated_agenda_sealed bytea;
ALTER TABLE assembly.notice_posting ADD COLUMN stated_agenda_hash text;
ALTER TABLE assembly.notice_posting ALTER COLUMN stated_agenda DROP NOT NULL;
ALTER TABLE assembly.notice_release ADD COLUMN stated_agenda_sealed bytea;
ALTER TABLE assembly.notice_release ADD COLUMN stated_agenda_hash text;
ALTER TABLE assembly.notice_release ALTER COLUMN stated_agenda DROP NOT NULL;
ALTER TABLE assembly.notice_release ADD COLUMN content_sealed bytea;
ALTER TABLE assembly.notice_release ALTER COLUMN content DROP NOT NULL;

-- the digest of a stated agenda: the stored one, or — on a row not yet sealed — the plaintext's
CREATE FUNCTION assembly.agenda_digest(digest text, plain text) RETURNS text LANGUAGE sql IMMUTABLE AS $$
  SELECT coalesce(digest, encode(sha256(convert_to(plain, 'UTF8')), 'hex'))
$$;

-- each value is held one way; a sealed one is 33 bytes beside the plaintext's UTF-8 (FieldCipher)
ALTER TABLE assembly.notice_posting
  ADD CONSTRAINT notice_posting_agenda_one_way CHECK ((stated_agenda IS NULL) <> (stated_agenda_sealed IS NULL)),
  ADD CONSTRAINT notice_posting_agenda_sealed_length CHECK (octet_length(stated_agenda_sealed) >= 34),
  ADD CONSTRAINT notice_posting_agenda_digest CHECK ((stated_agenda_hash ~ '^[0-9a-f]{64}$' OR stated_agenda IS NOT NULL)
    AND assembly.agenda_digest(stated_agenda_hash, stated_agenda) = assembly.agenda_digest(NULL, stated_agenda) IS NOT FALSE);
ALTER TABLE assembly.notice_release
  ADD CONSTRAINT notice_release_agenda_one_way CHECK ((stated_agenda IS NULL) <> (stated_agenda_sealed IS NULL)),
  ADD CONSTRAINT notice_release_agenda_sealed_length CHECK (octet_length(stated_agenda_sealed) >= 34),
  ADD CONSTRAINT notice_release_agenda_digest CHECK ((stated_agenda_hash ~ '^[0-9a-f]{64}$' OR stated_agenda IS NOT NULL)
    AND assembly.agenda_digest(stated_agenda_hash, stated_agenda) = assembly.agenda_digest(NULL, stated_agenda) IS NOT FALSE),
  ADD CONSTRAINT notice_release_content_one_way CHECK ((content IS NULL) <> (content_sealed IS NULL)),
  ADD CONSTRAINT notice_release_content_sealed_length CHECK (octet_length(content_sealed) >= 34),
  -- notice_release_hash_is_the_content says nothing of a sealed row: its hash keeps its shape
  ADD CONSTRAINT notice_release_content_hash_shape CHECK (content_hash ~ '^[0-9a-f]{64}$');

-- Rule: PM-AI-002 — a posting and the release it names state one agenda, compared by its digest
CREATE OR REPLACE FUNCTION assembly.notice_posting_states_its_release() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.notice_release_id IS NOT NULL THEN
    IF NOT EXISTS (SELECT 1 FROM assembly.notice_release r WHERE r.id = NEW.notice_release_id
                   AND r.stated_scheduled_at = NEW.stated_scheduled_at AND r.stated_place = NEW.stated_place
                   AND assembly.agenda_digest(r.stated_agenda_hash, r.stated_agenda)
                     = assembly.agenda_digest(NEW.stated_agenda_hash, NEW.stated_agenda)) THEN
      RAISE EXCEPTION 'notice_posting_states_its_release: the posting states other than the release it names (PM-AI-002)'
        USING ERRCODE = 'check_violation';
    END IF;
  ELSIF EXISTS (SELECT 1 FROM assembly.notice_release r WHERE r.assembly_id = NEW.assembly_id
                AND r.stated_scheduled_at = NEW.stated_scheduled_at AND r.stated_place = NEW.stated_place
                AND assembly.agenda_digest(r.stated_agenda_hash, r.stated_agenda)
                  = assembly.agenda_digest(NEW.stated_agenda_hash, NEW.stated_agenda)) THEN
    RAISE EXCEPTION 'notice_posting_names_its_release: this notice was released from an agent draft, and its posting names that release (PM-AI-002)'
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;

-- Rule: PM-SEC-010 — a posting act is still never changed (PM-GA-007). The one change it takes is the one-off sealing,
-- in the SYSTEM scope only: the plaintext agenda replaced by its sealed one and its digest, once, everything else as it
-- was. Any other update changes nothing, as the rule it replaces did; DELETE still does nothing.
DROP RULE notice_posting_no_update ON assembly.notice_posting;
CREATE FUNCTION assembly.notice_posting_sealed_once() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF app.scope_is_system() THEN
    IF OLD.stated_agenda IS NOT NULL AND NEW.stated_agenda IS NULL AND NEW.stated_agenda_sealed IS NOT NULL
       AND NEW.stated_agenda_hash = assembly.agenda_digest(NULL, OLD.stated_agenda)
       AND to_jsonb(NEW) - 'stated_agenda' - 'stated_agenda_sealed' - 'stated_agenda_hash'
         = to_jsonb(OLD) - 'stated_agenda' - 'stated_agenda_sealed' - 'stated_agenda_hash' THEN
      RETURN NEW;
    END IF;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER notice_posting_sealed_once BEFORE UPDATE ON assembly.notice_posting
  FOR EACH ROW EXECUTE FUNCTION assembly.notice_posting_sealed_once();

-- Rule: PM-SEC-010, PM-AI-002 — a release is still append-only. The one change it takes is the one-off sealing, in the
-- SYSTEM scope only: both plaintext values replaced by their sealed ones, once, everything else as it was. DELETE and
-- TRUNCATE stay refused.
CREATE OR REPLACE FUNCTION assembly.releases_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND app.scope_is_system() THEN
    IF OLD.content IS NOT NULL AND OLD.stated_agenda IS NOT NULL AND NEW.content IS NULL AND NEW.stated_agenda IS NULL
       AND NEW.content_sealed IS NOT NULL AND NEW.stated_agenda_sealed IS NOT NULL
       AND NEW.stated_agenda_hash = assembly.agenda_digest(NULL, OLD.stated_agenda)
       AND to_jsonb(NEW) - 'content' - 'content_sealed' - 'stated_agenda' - 'stated_agenda_sealed' - 'stated_agenda_hash'
         = to_jsonb(OLD) - 'content' - 'content_sealed' - 'stated_agenda' - 'stated_agenda_sealed' - 'stated_agenda_hash' THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'assembly.% is append-only (PM-AI-002: who released which draft is kept)', TG_TABLE_NAME;
END $$;
