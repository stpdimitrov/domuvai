-- Rule: PM-AI-007 — the person's question as they asked it, and its hash: the evidence of an interaction in which nothing
-- was sent to a model (the prompt stays null then), so the answer is reconstructible from what was asked. Null only for
-- the rows written before this column, and for a call that carried no question.
ALTER TABLE agent.interaction ADD COLUMN question text;
ALTER TABLE agent.interaction ADD COLUMN question_hash text;
ALTER TABLE agent.interaction ADD CONSTRAINT interaction_question_hash
  CHECK (question_hash IS NOT DISTINCT FROM encode(sha256(convert_to(question, 'UTF8')), 'hex'));
