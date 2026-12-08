-- GA-25b. Rule: PM-GA-025 — a decision is executed within the term it states, or within the law's days from its
-- announcement. A decision recorded from a paper protocol states its term, if it states one, as it is recorded: a
-- calendar date, nullable as most state none and the records made before it was asked have none; never edited, as the
-- rest of the record.
ALTER TABLE assembly.paper_decision ADD COLUMN stated_term date;

-- The execution task of a paper decision, opened as its protocol's posting is entered (the announcement), in the same
-- transaction — in the one task table, under the paper decision's own id: no assembly, sitting decision or sitting
-- posting is named, the paper decision and its posting are. A task names exactly one of the two, once per decision.
ALTER TABLE assembly.execution_task ALTER COLUMN assembly_id DROP NOT NULL;
ALTER TABLE assembly.execution_task ALTER COLUMN decision_id DROP NOT NULL;
ALTER TABLE assembly.execution_task ALTER COLUMN posting_id DROP NOT NULL;
ALTER TABLE assembly.execution_task ADD COLUMN paper_decision_id uuid REFERENCES assembly.paper_decision(id);
ALTER TABLE assembly.execution_task ADD COLUMN paper_posting_id uuid REFERENCES assembly.paper_protocol_posting(id);
ALTER TABLE assembly.execution_task ADD CONSTRAINT execution_task_once_per_paper_decision UNIQUE (paper_decision_id);
ALTER TABLE assembly.execution_task ADD CONSTRAINT execution_task_of_one_decision CHECK (
  (assembly_id IS NOT NULL AND decision_id IS NOT NULL AND posting_id IS NOT NULL AND paper_decision_id IS NULL AND paper_posting_id IS NULL)
  OR (assembly_id IS NULL AND decision_id IS NULL AND posting_id IS NULL AND paper_decision_id IS NOT NULL AND paper_posting_id IS NOT NULL)
);
