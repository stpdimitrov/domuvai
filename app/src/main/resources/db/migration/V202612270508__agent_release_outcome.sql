-- AI-06 — the outcome of a released draft, written by the agent from the owning module's event (ADR-016 §2.4 step 5).
-- Rule: PM-AI-007 — "the releasing human where one applied": the row V202612270145 made for it gains the approved
--                   content's hash and whether it differs from the proposal's — the correction signal (ADR-016 §2.8).
-- Rule: PM-AI-002 — one release record, one row: a redelivered event adds nothing.
-- Rule: PM-SEC-004 — added, never changed nor removed (the triggers of V202612270145). Nothing has written a row yet.
ALTER TABLE agent.interaction_release ADD COLUMN content_hash text NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$');
ALTER TABLE agent.interaction_release ADD COLUMN corrected boolean NOT NULL;
ALTER TABLE agent.interaction_release ADD CONSTRAINT interaction_release_once UNIQUE (release_ref);

GRANT INSERT ON agent.interaction_release TO domuvai_agent;
