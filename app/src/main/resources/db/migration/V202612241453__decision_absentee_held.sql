-- CNS-03b. Rule: PM-GA-017 — absent owners vote in writing on an item only where the assembly decided at the sitting
-- to hold absentee voting on it and the minutes record that decision (чл. 17а ал. 1 and 3 ЗУЕС, the counsel letter's
-- recommended answer 9.5, not confirmed by counsel). Entered as the item is closed, shown in the minutes; false on a
-- decision stored before it was asked — no such decision is recorded, so none admits a ballot. Never edited, as the
-- rest of the row.
ALTER TABLE assembly.decision ADD COLUMN absentee_held boolean NOT NULL DEFAULT false;
