-- LAW-09. Rule: PM-LAW-005 — a review task carries its impact report: the changed articles (null when the change could
-- not be placed in one), the rule IDs citing them, and each rule's tagged files and rule-named tests, from the index
-- the build ships (app :impactIndex). Written once, with the task, by domuvai_law_watcher (its INSERT grant on the
-- table covers the column). Tasks opened before this slice have none; every task from now on must.
ALTER TABLE law.review_task ADD COLUMN impact jsonb;
ALTER TABLE law.review_task ADD CONSTRAINT review_task_has_impact CHECK (impact IS NOT NULL) NOT VALID;
