-- SEC10-23 — Rule: PM-SEC-010, PM-SEC-005 (ADR-017 §2.3). An enforcement packet's basis copied the decision's text, the
-- agenda item's words, which may name a person. A new packet's basis carries that text only sealed, under the entrance's
-- key (`decision.textSealed`), and the column holds the same bytes. The words were never a column, so none is emptied.
ALTER TABLE money.enforcement_packet ADD COLUMN decision_text_sealed bytea;
-- exactly one of the two: the words in the basis (a packet issued before the cipher), or sealed, as the column states
ALTER TABLE money.enforcement_packet
  ADD CONSTRAINT enforcement_packet_text_one_way CHECK (
    (basis::jsonb -> 'decision' ? 'text') <> (decision_text_sealed IS NOT NULL)
    AND (decision_text_sealed IS NULL
         OR coalesce(basis::jsonb -> 'decision' ->> 'textSealed' = replace(encode(decision_text_sealed, 'base64'), E'\n', ''), false))),
  ADD CONSTRAINT enforcement_packet_text_sealed_length CHECK (octet_length(decision_text_sealed) >= 34);

-- Rule: PM-SEC-004 — still append-only. The one change a row takes is the one-off sealing of a packet issued in plaintext
-- (DOMUVAI_SEAL_EXISTING=1), in a SYSTEM scope only: inside the basis `decision.text` replaced by `decision.textSealed`,
-- once, and the same bytes in the column. basis_hash and everything else stay as they were. Every other UPDATE changes
-- nothing, as before; DELETE is untouched, and TRUNCATE, so far refused only through the log's reference, is refused here.
DROP RULE enforcement_packet_no_update ON money.enforcement_packet;
CREATE FUNCTION money.enforcement_packet_sealed_once() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  cols constant text[] := ARRAY['basis', 'decision_text_sealed'];
BEGIN
  IF app.scope_is_system()
     AND to_jsonb(NEW) - cols = to_jsonb(OLD) - cols
     -- an unsealed row only, so once: on a sealed one the cut below would pass a second `textSealed` put in front
     AND OLD.decision_text_sealed IS NULL AND NEW.decision_text_sealed IS NOT NULL
     -- with that one member (its first occurrence; the constraint places it under `decision`) cut out of each, the
     -- stored text is the same, byte for byte
     AND regexp_replace(NEW.basis::text, '"textSealed":"[A-Za-z0-9+/=]*",?', '')
         = regexp_replace(OLD.basis::text, '"text":"(?:[^"\\]|\\.)*",?', '')
  THEN
    RETURN NEW;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER enforcement_packet_sealed_once BEFORE UPDATE ON money.enforcement_packet
  FOR EACH ROW EXECUTE FUNCTION money.enforcement_packet_sealed_once();

CREATE FUNCTION money.enforcement_packet_keeps_its_rows() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'money.enforcement_packet holds the packets issued, and is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER enforcement_packet_no_truncate BEFORE TRUNCATE ON money.enforcement_packet
  FOR EACH STATEMENT EXECUTE FUNCTION money.enforcement_packet_keeps_its_rows();

-- A packet whose basis hash cannot be verified from the sealed form keeps its words, and is logged as left: ids only.
ALTER TABLE money.plaintext_left_log DROP CONSTRAINT plaintext_left_log_what_check;
ALTER TABLE money.plaintext_left_log
  ADD CONSTRAINT plaintext_left_log_what_check CHECK (what IN ('money.firm_invoice.basis', 'money.enforcement_packet.basis'));
-- billed_entrance_id is, for a packet, the packet's own entrance
