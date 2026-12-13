-- PMC-13 — every posting names the individual who made it (Rule: PM-PMC-013): the sign-in that asked for it — its
-- issuer and subject, the identity the audit trail records — never the firm. A posting no person asked for (sign-in
-- switched off, or a job the platform runs) names the platform's own fixed actor, never null. The entrance it was made
-- for is the posting's entrance_id, read as on_behalf_of_entrance_id; it is not stored twice.
-- The table is insert-only (PM-VOTE-014), so postings stored before this stay as they are: the columns are nullable
-- for them, and the check, added NOT VALID, refuses every new posting that names nobody.
ALTER TABLE money.posting ADD COLUMN acting_user_issuer text;
ALTER TABLE money.posting ADD COLUMN acting_user_id text;
ALTER TABLE money.posting ADD CONSTRAINT posting_names_its_actor
  CHECK (acting_user_issuer IS NOT NULL AND acting_user_id IS NOT NULL AND acting_user_issuer ~ '\S' AND acting_user_id ~ '\S') NOT VALID;
