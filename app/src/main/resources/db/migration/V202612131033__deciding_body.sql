-- GOV-14. Rule: PM-GOV-014 — the association and the general assembly decide on separate tracks, with separate protocols.
-- An assembly and a paper decision each carry the body that decides: GENERAL_ASSEMBLY or ASSOCIATION. Rows stored before
-- it was asked take their entrance's form: ASSOCIATION for an association, GENERAL_ASSEMBLY for any other — a
-- GA+ASSOCIATION entrance's earlier rows were all convened and recorded as the general assembly's. No default after:
-- every row written from now on names its body.
ALTER TABLE assembly.assembly ADD COLUMN deciding_body text NOT NULL DEFAULT 'GENERAL_ASSEMBLY'
  CONSTRAINT assembly_deciding_body CHECK (deciding_body IN ('GENERAL_ASSEMBLY', 'ASSOCIATION'));
UPDATE assembly.assembly a SET deciding_body = 'ASSOCIATION'
  FROM registry.entrance e WHERE e.id = a.entrance_id AND e.management_form = 'ASSOCIATION';
ALTER TABLE assembly.assembly ALTER COLUMN deciding_body DROP DEFAULT;

-- A paper decision is never edited (its trigger refuses an UPDATE); the backfill alone passes, inside this migration.
ALTER TABLE assembly.paper_decision ADD COLUMN deciding_body text NOT NULL DEFAULT 'GENERAL_ASSEMBLY'
  CONSTRAINT paper_decision_deciding_body CHECK (deciding_body IN ('GENERAL_ASSEMBLY', 'ASSOCIATION'));
ALTER TABLE assembly.paper_decision DISABLE TRIGGER paper_decision_kept;
UPDATE assembly.paper_decision p SET deciding_body = 'ASSOCIATION'
  FROM registry.entrance e WHERE e.id = p.entrance_id AND e.management_form = 'ASSOCIATION';
ALTER TABLE assembly.paper_decision ENABLE TRIGGER paper_decision_kept;
ALTER TABLE assembly.paper_decision ALTER COLUMN deciding_body DROP DEFAULT;
