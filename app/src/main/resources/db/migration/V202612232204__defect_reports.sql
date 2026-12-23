-- MNT-11 — residents report defects and see their status.
-- Rule: PM-MNT-014 — product, not statute: an owner or user reports a defect with its photos (evidence's ids, at least
--   one) and its location — a unit of the entrance (registry's id, read through its published API — no foreign key
--   into its tables) or a named common part, one of the two. The manager triages it to an urgency class and may raise a
--   work order from it; it is resolved once. The SLA per urgency class, in Sofia calendar days, is the entrance's own
--   dated setting — never a legal number, never in zues.law. Every table is added to, never changed.
-- Rule: PM-PMC-007 — every table carries entrance_id and sits under forced row-level security (RLS-03).

CREATE TABLE maintenance.defect_report (
  id                  uuid PRIMARY KEY,
  entrance_id         uuid NOT NULL REFERENCES registry.entrance(id),
  reported_by         uuid NOT NULL REFERENCES registry.party(id),
  unit_id             uuid,
  common_part         text CHECK (common_part IS NULL OR (btrim(common_part) <> '' AND char_length(common_part) <= 200)),
  description         text NOT NULL CHECK (btrim(description) <> '' AND char_length(description) <= 2000),
  photo_document_ids  uuid[] NOT NULL CHECK (cardinality(photo_document_ids) >= 1 AND array_position(photo_document_ids, NULL) IS NULL),
  reported_on         date NOT NULL,
  recorded_at         timestamptz NOT NULL,
  CHECK ((unit_id IS NULL) <> (common_part IS NULL)),
  UNIQUE (id, entrance_id)
);

-- What happened to a report, in order: its status is its last entry.
CREATE TABLE maintenance.defect_report_entry (
  defect_report_id  uuid NOT NULL,
  entrance_id       uuid NOT NULL,
  seq               integer NOT NULL CHECK (seq >= 1),
  status            text NOT NULL CHECK (status IN ('TRIAGED', 'CONVERTED', 'RESOLVED')),
  urgency           text CHECK (urgency IN ('EMERGENCY', 'URGENT', 'ROUTINE')),
  work_order_id     uuid,
  recorded_at       timestamptz NOT NULL,
  acted_by          uuid REFERENCES registry.party(id),
  PRIMARY KEY (defect_report_id, seq),
  CHECK ((status = 'TRIAGED') = (urgency IS NOT NULL)),
  CHECK ((status = 'CONVERTED') = (work_order_id IS NOT NULL)),
  FOREIGN KEY (defect_report_id, entrance_id) REFERENCES maintenance.defect_report (id, entrance_id),
  FOREIGN KEY (work_order_id, entrance_id) REFERENCES maintenance.work_order (id, entrance_id)
);
CREATE UNIQUE INDEX defect_report_resolved_once ON maintenance.defect_report_entry (defect_report_id) WHERE status = 'RESOLVED';
CREATE UNIQUE INDEX defect_report_converted_once ON maintenance.defect_report_entry (defect_report_id) WHERE status = 'CONVERTED';

CREATE TABLE maintenance.defect_sla_setting (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  urgency         text NOT NULL CHECK (urgency IN ('EMERGENCY', 'URGENT', 'ROUTINE')),
  effective_from  date NOT NULL,
  days            integer NOT NULL CHECK (days >= 0),
  recorded_at     timestamptz NOT NULL,
  acted_by        uuid REFERENCES registry.party(id)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['defect_report', 'defect_report_entry', 'defect_sla_setting'] LOOP
    EXECUTE format('GRANT SELECT, INSERT ON maintenance.%I TO domuvai_scoped', t);
    EXECUTE format('REVOKE UPDATE, DELETE ON maintenance.%I FROM domuvai_scoped', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON maintenance.%I FOR EACH ROW EXECUTE FUNCTION maintenance.entries_are_kept()', t || '_kept', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON maintenance.%I FOR EACH STATEMENT EXECUTE FUNCTION maintenance.entries_are_kept()', t || '_not_emptied', t);
    EXECUTE format('ALTER TABLE maintenance.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE maintenance.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON maintenance.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
