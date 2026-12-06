-- VOTE-06 — an expulsion names the person it concerns: their ideal parts leave both sides of the count.
-- Rule: PM-VOTE-006
ALTER TABLE assembly.agenda_item ADD COLUMN respondent_party_id uuid REFERENCES registry.party(id);
