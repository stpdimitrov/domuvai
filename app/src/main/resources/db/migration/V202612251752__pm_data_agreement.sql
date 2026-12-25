-- SEC-DPA — the firm's data agreement on its onboarding checklist.
-- Rule: PM-SEC-006 — a professional manager is documented as processor or controller, with the corresponding agreement.
-- Each record names the firm's data role (PROCESSOR or CONTROLLER) and the evidence document of the agreement, either
-- possibly still missing, never both; the latest record is how it stands. No text of the agreement is kept here.
-- agreement_document_id is an evidence.document id: another module's, so not a foreign key (ADR-003).
-- Rule: PM-SEC-004 — added, never changed nor removed; the login that recorded it is on the row.
-- Rule: PM-PMC-007 — entrance_id under the forced row-level security of RLS-01.
CREATE TABLE identity_org.pm_data_agreement (
  id                     uuid PRIMARY KEY,
  seq                    bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
  entrance_id            uuid NOT NULL,
  mandate_id             uuid NOT NULL,
  data_role              text CHECK (data_role IN ('PROCESSOR', 'CONTROLLER')),
  agreement_document_id  uuid,
  by_issuer              text,
  by_subject             text,
  at                     timestamptz NOT NULL,
  FOREIGN KEY (mandate_id, entrance_id) REFERENCES identity_org.management_mandate (id, entrance_id),
  CONSTRAINT pm_data_agreement_says_something CHECK (data_role IS NOT NULL OR agreement_document_id IS NOT NULL),
  CONSTRAINT pm_data_agreement_by_is_whole CHECK ((by_issuer IS NULL) = (by_subject IS NULL))
);
CREATE INDEX pm_data_agreement_mandate ON identity_org.pm_data_agreement (entrance_id, mandate_id, seq);

CREATE FUNCTION identity_org.pm_data_agreement_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'identity_org.pm_data_agreement: a data agreement is added, and a change is a new record; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER pm_data_agreement_kept BEFORE UPDATE OR DELETE ON identity_org.pm_data_agreement
  FOR EACH ROW EXECUTE FUNCTION identity_org.pm_data_agreement_is_kept();
CREATE TRIGGER pm_data_agreement_not_emptied BEFORE TRUNCATE ON identity_org.pm_data_agreement
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.pm_data_agreement_is_kept();

GRANT SELECT, INSERT ON identity_org.pm_data_agreement TO domuvai_scoped;
ALTER TABLE identity_org.pm_data_agreement ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity_org.pm_data_agreement FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON identity_org.pm_data_agreement
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
