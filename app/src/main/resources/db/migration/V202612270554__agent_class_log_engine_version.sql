-- AI-07 — the class log's rows from now on name the engine that wrote them, and never record AUTONOMOUS (ADR-016 §2.8).
-- Rule: PM-AI-014 — a demotion is one way: AUTONOMOUS is the registry's class, never a recorded one, so no later row can
--                   take a demoted capability back to it. NOT VALID: checked on every new row; there are none to recheck.
-- Rule: PM-SEC-004 — added, never changed: the rows written before this carry no engine version (null).
-- Rule: PM-SYS-010 — a stamped table keeps both versions; NOT VALID: the rows from before keep none, every new row must.
ALTER TABLE agent.capability_class_log ADD COLUMN law_version text CHECK (law_version ~ '\S'),
                                       ADD COLUMN engine_version text CHECK (engine_version ~ '\S');
ALTER TABLE agent.capability_class_log ADD CONSTRAINT capability_class_log_law_version_kept CHECK (law_version IS NOT NULL) NOT VALID,
                                       ADD CONSTRAINT capability_class_log_engine_version_kept CHECK (engine_version IS NOT NULL) NOT VALID;
ALTER TABLE agent.capability_class_log ADD CONSTRAINT capability_class_log_never_autonomous CHECK (cls <> 'AUTONOMOUS') NOT VALID;
