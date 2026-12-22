-- PMC-20 — a firm's staff member is assigned to one entrance under the firm's mandate there (ADR-002 amendment 2026-12-22).
-- Rule: PM-PMC-007 — staff access is granted per building: an assignment names one entrance, and sits under the forced
--   row-level security of RLS-01; PMC_STAFF is derived from it and the firm's mandate on the day asked, never stored.
-- Rule: PM-SEC-004 — the assignment is added and its end recorded once; it is never otherwise changed nor removed, and
--   every record, end and refused attempt is an insert-only entry.
-- Rule: PM-SEC-001 — the assignment carries no role and no permission: only who the firm put on which entrance, when.

-- The firm's mandate an assignment serves under: its id, its entrance and its firm, referenced together.
ALTER TABLE identity_org.management_mandate ADD CONSTRAINT management_mandate_id_entrance_party UNIQUE (id, entrance_id, party_id);

CREATE TABLE identity_org.staff_assignment (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  mandate_id      uuid NOT NULL,
  firm_party_id   uuid NOT NULL REFERENCES registry.party(id),
  person_party_id uuid NOT NULL REFERENCES registry.party(id),
  valid_from      date NOT NULL,
  valid_to        date,
  assignment_ref  text NOT NULL CHECK (assignment_ref ~ '\S' AND char_length(assignment_ref) <= 500),
  ended_on        date,
  recorded_at     timestamptz NOT NULL,
  FOREIGN KEY (mandate_id, entrance_id, firm_party_id) REFERENCES identity_org.management_mandate (id, entrance_id, party_id),
  CONSTRAINT staff_assignment_a_person_not_the_firm CHECK (person_party_id <> firm_party_id),
  CONSTRAINT staff_assignment_runs_forward CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT staff_assignment_ended_after_start CHECK (ended_on IS NULL OR ended_on >= valid_from)
);
CREATE INDEX staff_assignment_person ON identity_org.staff_assignment (entrance_id, person_party_id);
COMMENT ON COLUMN identity_org.staff_assignment.valid_to IS 'The day the assignment runs up to and does not include: [valid_from, valid_to); none — while the firm''s mandate is in force.';
COMMENT ON COLUMN identity_org.staff_assignment.ended_on IS 'The day the assignment was ended: it no longer counts from this day. Recorded once.';

CREATE FUNCTION identity_org.staff_assignment_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND OLD.ended_on IS NULL AND NEW.ended_on IS NOT NULL
     AND (NEW.id, NEW.entrance_id, NEW.mandate_id, NEW.firm_party_id, NEW.person_party_id, NEW.valid_from, NEW.valid_to, NEW.assignment_ref, NEW.recorded_at)
         IS NOT DISTINCT FROM (OLD.id, OLD.entrance_id, OLD.mandate_id, OLD.firm_party_id, OLD.person_party_id, OLD.valid_from, OLD.valid_to, OLD.assignment_ref, OLD.recorded_at) THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'identity_org.staff_assignment: an assignment is added and its end recorded once; it is not otherwise changed, and not removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER staff_assignment_kept BEFORE UPDATE OR DELETE ON identity_org.staff_assignment
  FOR EACH ROW EXECUTE FUNCTION identity_org.staff_assignment_is_kept();
CREATE TRIGGER staff_assignment_not_emptied BEFORE TRUNCATE ON identity_org.staff_assignment
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.staff_assignment_is_kept();

-- Every record, end and refused attempt of a signed-in login. Values are kept, not references: the entry outlives what it describes.
CREATE TABLE identity_org.staff_assignment_act (
  id              uuid PRIMARY KEY,
  act             text NOT NULL CHECK (act IN ('RECORDED','ENDED','RECORD_REFUSED','END_REFUSED')),
  entrance_id     uuid NOT NULL,
  assignment_id   uuid,
  mandate_id      uuid,
  person_party_id uuid,
  valid_from      date,
  valid_to        date,
  on_day          date,
  reference       text,
  by_issuer       text NOT NULL,
  by_subject      text NOT NULL,
  rule_id         text NOT NULL CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  at              timestamptz NOT NULL,
  CONSTRAINT staff_assignment_act_names_it CHECK (act NOT IN ('RECORDED','ENDED') OR (assignment_id IS NOT NULL AND reference IS NOT NULL)),
  CONSTRAINT staff_assignment_act_end_has_its_day CHECK (act <> 'ENDED' OR on_day IS NOT NULL)
);
CREATE INDEX staff_assignment_act_entrance ON identity_org.staff_assignment_act (entrance_id, at);
CREATE FUNCTION identity_org.staff_assignment_act_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'identity_org.staff_assignment_act is the record of who put which person on which entrance: not changed, not removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER staff_assignment_act_kept BEFORE UPDATE OR DELETE ON identity_org.staff_assignment_act
  FOR EACH ROW EXECUTE FUNCTION identity_org.staff_assignment_act_is_kept();
CREATE TRIGGER staff_assignment_act_not_emptied BEFORE TRUNCATE ON identity_org.staff_assignment_act
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.staff_assignment_act_is_kept();

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['staff_assignment', 'staff_assignment_act'] LOOP
    EXECUTE format('GRANT SELECT, INSERT ON identity_org.%I TO domuvai_scoped', t);
    EXECUTE format('ALTER TABLE identity_org.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE identity_org.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON identity_org.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
GRANT UPDATE (ended_on) ON identity_org.staff_assignment TO domuvai_scoped;
