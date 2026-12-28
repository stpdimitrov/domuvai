-- SEC10-25 — Rule: PM-SEC-010, PM-AI-002 (ADR-017 §2.3, #1406). notice_release.proposed_hash and .content_hash were
-- unkeyed SHA-256 of the drafted and released text, which may name a person: after the entrance's key is destroyed they
-- would still confirm a guess. A new row keeps them keyed under its entrance's key (hash_keyed). The database cannot
-- recompute a keyed hash; the application checks it against the opened content before a posting names the release.
ALTER TABLE assembly.notice_release ADD COLUMN hash_keyed boolean NOT NULL DEFAULT false;
-- a keyed hash is of a sealed row only; a plaintext row's stays the one notice_release_hash_is_the_content reads
ALTER TABLE assembly.notice_release ADD CONSTRAINT notice_release_keyed_is_sealed CHECK (NOT hash_keyed OR content IS NULL);

-- Rule: PM-SEC-004 — a row from before is never re-hashed: the one-off sealing names it in the log of what is left.
ALTER TABLE assembly.notice_release ADD CONSTRAINT notice_release_of_entrance UNIQUE (id, entrance_id);
ALTER TABLE assembly.plaintext_kept_log
  DROP CONSTRAINT plaintext_kept_log_what_check,
  DROP CONSTRAINT plaintext_kept_log_of_its_entrance,
  ADD CONSTRAINT plaintext_kept_log_what_check
    CHECK (what IN ('assembly.paper_decision.basis', 'assembly.notice_release.content_hash')),
  ADD COLUMN paper_decision_id uuid GENERATED ALWAYS AS (CASE WHEN what = 'assembly.paper_decision.basis' THEN row_id END) STORED,
  ADD COLUMN notice_release_id uuid GENERATED ALWAYS AS (CASE WHEN what = 'assembly.notice_release.content_hash' THEN row_id END) STORED,
  ADD CONSTRAINT plaintext_kept_log_of_its_entrance
    FOREIGN KEY (paper_decision_id, entrance_id) REFERENCES assembly.paper_decision (id, entrance_id),
  ADD CONSTRAINT plaintext_kept_log_release_of_its_entrance
    FOREIGN KEY (notice_release_id, entrance_id) REFERENCES assembly.notice_release (id, entrance_id);
