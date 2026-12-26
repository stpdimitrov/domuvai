-- IDO-SLA — the tier of the firm's service catalogue a firm's mandate names, each service with its target as the
-- contract states it (contractual, never a legal number). A change is a new tier from a later day, never an edit.
-- Rule: PM-PMC-012 — standardised service catalogues and SLAs per contract tier, with breach reporting.
-- Rule: PM-SEC-004 — added, never changed nor removed; the login that recorded it is on the row.
-- Rule: PM-PMC-007 — entrance_id under the forced row-level security of RLS-01.

CREATE TABLE identity_org.service_level (
  id             uuid PRIMARY KEY,
  entrance_id    uuid NOT NULL,
  mandate_id     uuid NOT NULL,
  in_force_from  date NOT NULL,
  tier           text NOT NULL CHECK (tier ~ '\S' AND char_length(tier) <= 200),
  service        text NOT NULL CHECK (service ~ '\S' AND char_length(service) <= 200),
  item_kind      text NOT NULL CHECK (item_kind IN ('DEFECT_REPORT', 'WORK_ORDER')),
  item_class     text,
  target         text NOT NULL CHECK (target IN ('RESPONSE', 'RESOLUTION')),
  amount         integer NOT NULL CHECK (amount > 0),
  unit           text NOT NULL CHECK (unit IN ('HOURS', 'DAYS')),
  by_issuer      text NOT NULL,
  by_subject     text NOT NULL,
  recorded_at    timestamptz NOT NULL,
  FOREIGN KEY (mandate_id, entrance_id) REFERENCES identity_org.management_mandate (id, entrance_id),
  UNIQUE NULLS NOT DISTINCT (mandate_id, in_force_from, item_kind, item_class, target)
);
COMMENT ON COLUMN identity_org.service_level.in_force_from IS 'The tier is in force from this day until a later tier of the same mandate.';
COMMENT ON COLUMN identity_org.service_level.item_class IS 'A defect''s urgency or an order''s class of works; null covers every class of the kind.';

CREATE FUNCTION identity_org.service_level_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'identity_org.service_level: a tier is added, and a change is a new one; none is changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER service_level_kept BEFORE UPDATE OR DELETE ON identity_org.service_level
  FOR EACH ROW EXECUTE FUNCTION identity_org.service_level_is_kept();
CREATE TRIGGER service_level_not_emptied BEFORE TRUNCATE ON identity_org.service_level
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.service_level_is_kept();

GRANT SELECT, INSERT ON identity_org.service_level TO domuvai_scoped;
ALTER TABLE identity_org.service_level ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity_org.service_level FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON identity_org.service_level
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
