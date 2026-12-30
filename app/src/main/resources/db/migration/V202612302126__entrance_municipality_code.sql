-- REG-MUNI — Rule: PM-REG-006. The ЗМДТ users statement's due day is each municipality's own, so the entrance records
-- its municipality: the EKATTE municipality code, three Latin capitals and two digits (SOF46), as law's table keys it.
-- Entered with the other registration identifiers: each entry is a row of registry.condominium_identifier_entry, who
-- and when, never edited (PM-SEC-004); the newest is the current one on registry.entrance. None is seeded.
ALTER TABLE registry.entrance ADD COLUMN municipality_code text CHECK (municipality_code ~ '^[A-Z]{3}[0-9]{2}$');
ALTER TABLE registry.condominium_identifier_entry ADD COLUMN municipality_code text CHECK (municipality_code ~ '^[A-Z]{3}[0-9]{2}$');
