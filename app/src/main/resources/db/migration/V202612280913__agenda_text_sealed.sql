-- SEC10-20 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3, #1389). The words of an agenda item, and of a pending one
-- (which repeats a work order's description), may name a person: they are stored only sealed, under the entrance's own
-- key. New writes leave the plaintext columns NULL; a later slice drops them.
ALTER TABLE assembly.agenda_item ADD COLUMN text_sealed bytea;
ALTER TABLE assembly.agenda_item ALTER COLUMN text DROP NOT NULL;
ALTER TABLE assembly.pending_agenda_item ADD COLUMN text_sealed bytea;
ALTER TABLE assembly.pending_agenda_item ALTER COLUMN text DROP NOT NULL;

-- each value is held one way; a sealed one is 33 bytes beside the plaintext's UTF-8 (FieldCipher)
ALTER TABLE assembly.agenda_item
  ADD CONSTRAINT agenda_item_text_one_way CHECK ((text IS NULL) <> (text_sealed IS NULL)),
  ADD CONSTRAINT agenda_item_text_sealed_length CHECK (octet_length(text_sealed) >= 34);
ALTER TABLE assembly.pending_agenda_item
  ADD CONSTRAINT pending_agenda_item_text_one_way CHECK ((text IS NULL) <> (text_sealed IS NULL)),
  ADD CONSTRAINT pending_agenda_item_text_sealed_length CHECK (octet_length(text_sealed) BETWEEN 34 AND 16033);

-- Rule: PM-SEC-010 — a pending item is still append-only (PM-MNT-003). The one change it takes is the one-off sealing, in
-- the SYSTEM scope only: the plaintext words replaced by their sealed ones, once, everything else as it was. DELETE and
-- TRUNCATE stay refused.
CREATE OR REPLACE FUNCTION assembly.pending_items_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND app.scope_is_system() THEN
    IF OLD.text IS NOT NULL AND OLD.text_sealed IS NULL AND NEW.text IS NULL AND NEW.text_sealed IS NOT NULL
       AND to_jsonb(NEW) = to_jsonb(OLD) || jsonb_build_object('text', NULL, 'text_sealed', to_jsonb(NEW) -> 'text_sealed') THEN
      RETURN NEW;
    END IF;
  END IF;
  RAISE EXCEPTION 'assembly.% is append-only (PM-MNT-003: what waits for the next assembly is never taken back by an edit)', TG_TABLE_NAME;
END $$;
