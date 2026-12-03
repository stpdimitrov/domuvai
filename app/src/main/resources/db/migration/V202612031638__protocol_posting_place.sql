-- GA-MIN-03. Rule: PM-GA-020 — the protocol's posting is the notice that the minutes were drawn up, posted at a
-- visible, publicly accessible place: the place is entered with it. Nullable, for the postings entered before the
-- place was asked; a new posting is refused without one (the service), and a place entered is never blank. Never
-- edited, as the rest of the posting: its UPDATE and DELETE rules and its TRUNCATE trigger stand.
ALTER TABLE assembly.protocol_posting ADD COLUMN place text;
ALTER TABLE assembly.protocol_posting ADD CONSTRAINT protocol_posting_place_named CHECK (place IS NULL OR btrim(place) <> '');
