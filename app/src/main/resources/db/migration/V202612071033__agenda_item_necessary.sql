-- VOTE-08 — a works item marked necessary and urgent when it is put on the agenda, with the reason in words.
-- A rejection of it is refused at the close: it never becomes a decision.
-- Rule: PM-VOTE-008
ALTER TABLE assembly.agenda_item ADD COLUMN necessary_reason text
  CONSTRAINT agenda_item_necessary_reason CHECK (
    necessary_reason IS NULL OR (btrim(necessary_reason) <> '' AND item_type IN ('MAJOR_REPAIR', 'MAJOR_RENEWAL'))
  );
