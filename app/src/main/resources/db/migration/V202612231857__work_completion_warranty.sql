-- MNT-03 — completed works carry their contractor and warranty; a defect within warranty goes to the contractor.
-- Rule: PM-MNT-016 — a completed order records its contractor, the day it was completed and the warranty its contract
--   gives (in months — the contract's, never a statutory period); a defect order names the works it is a defect of, and
--   one raised within their warranty is routed to the contractor (CONTRACTOR_WARRANTY), nothing from the fund.
-- Rule: PM-MNT-003 — unchanged here: a TAKEN order's decision names its ratification item; the check below only widens
--   which statuses carry no decision.
-- Rule: PM-PMC-007 — the new table carries entrance_id and sits under the forced row-level security of RLS-03.

ALTER TABLE maintenance.work_order ADD COLUMN defect_of uuid;
ALTER TABLE maintenance.work_order ADD CONSTRAINT work_order_defect_of
  FOREIGN KEY (defect_of, entrance_id) REFERENCES maintenance.work_order (id, entrance_id);
ALTER TABLE maintenance.work_order ADD CONSTRAINT work_order_defect_of_another CHECK (defect_of IS NULL OR defect_of <> id);

ALTER TABLE maintenance.work_order_entry DROP CONSTRAINT work_order_entry_status_check;
ALTER TABLE maintenance.work_order_entry ADD CONSTRAINT work_order_entry_status_check
  CHECK (status IN ('RAISED','TAKEN','APPROVED','ESCALATED','COMPLETED','CONTRACTOR_WARRANTY'));
-- an entry names a decision exactly where the assembly or its standing authorisation decided it
ALTER TABLE maintenance.work_order_entry DROP CONSTRAINT work_order_entry_check;
ALTER TABLE maintenance.work_order_entry ADD CONSTRAINT work_order_entry_decided
  CHECK ((status IN ('TAKEN','APPROVED','ESCALATED')) = (decision_id IS NOT NULL));

-- The works of an order, completed: once per order, never changed.
CREATE TABLE maintenance.work_completion (
  work_order_id   uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL,
  contractor      text NOT NULL CHECK (btrim(contractor) <> '' AND char_length(contractor) <= 200),
  completed_on    date NOT NULL,
  warranty_months int  NOT NULL CHECK (warranty_months >= 1),
  recorded_at     timestamptz NOT NULL,
  acted_by        uuid REFERENCES registry.party(id),
  FOREIGN KEY (work_order_id, entrance_id) REFERENCES maintenance.work_order (id, entrance_id)
);

GRANT SELECT, INSERT ON maintenance.work_completion TO domuvai_scoped;
REVOKE UPDATE, DELETE ON maintenance.work_completion FROM domuvai_scoped;
CREATE TRIGGER work_completion_kept BEFORE UPDATE OR DELETE ON maintenance.work_completion
  FOR EACH ROW EXECUTE FUNCTION maintenance.entries_are_kept();
CREATE TRIGGER work_completion_not_emptied BEFORE TRUNCATE ON maintenance.work_completion
  FOR EACH STATEMENT EXECUTE FUNCTION maintenance.entries_are_kept();
ALTER TABLE maintenance.work_completion ENABLE ROW LEVEL SECURITY;
ALTER TABLE maintenance.work_completion FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON maintenance.work_completion
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
