-- DEBT-09. Rule: PM-DEBT-009 — staged dunning: a unit's open debt is escalated reminder → formal notice → decision →
-- чл. 410, and each step is recorded here, dated (`step_date`, the day the act was done) and timestamped (`recorded_at`).
-- A step is evidenced: a DECISION cites a passed GA decision of the entrance (`decision_id`, checked through the assembly
-- module's port); every other step a stored document (`document_id`, checked through the evidence module's port — no
-- foreign key across modules, ADR-003). Its basis (the rule, the step before it, the debts it chased) is pinned by
-- `basis_hash`, `law_version` and `engine_version` (ADR-001 amendment); `recorded_by` is the sign-in's party, absent only
-- with sign-in switched off. Append-only: the escalation history is what a court packet shows.
CREATE TABLE money.dunning_step (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  unit_id          uuid NOT NULL REFERENCES registry.unit(id),
  step             text NOT NULL CHECK (step IN ('REMINDER', 'FORMAL_NOTICE', 'DECISION', 'ART_410')),
  step_date        date NOT NULL,
  decision_id      text CHECK (decision_id <> ''),
  document_id      uuid,
  basis            jsonb NOT NULL,
  basis_hash       text NOT NULL,
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  idempotency_key  text NOT NULL,
  recorded_by      uuid REFERENCES registry.party(id),
  recorded_at      timestamptz NOT NULL DEFAULT now(),
  -- a decision step cites its decision; every other step its document
  CONSTRAINT dunning_step_decision CHECK ((step = 'DECISION') = (decision_id IS NOT NULL)),
  CONSTRAINT dunning_step_evidenced CHECK (step = 'DECISION' OR document_id IS NOT NULL),
  -- a retried request records one step, never two
  UNIQUE (entrance_id, idempotency_key)
);
CREATE RULE dunning_step_no_update AS ON UPDATE TO money.dunning_step DO INSTEAD NOTHING;
CREATE RULE dunning_step_no_delete AS ON DELETE TO money.dunning_step DO INSTEAD NOTHING;
CREATE INDEX dunning_step_unit ON money.dunning_step (unit_id);
