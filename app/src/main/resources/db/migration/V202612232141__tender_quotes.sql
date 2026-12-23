-- MNT-10 — tendering on a work order: the entrance's own tender setting, the quotes attached, and the approval.
-- Rule: PM-MNT-013 — practice, not statute: the amount above which an approval needs quotes, and how many, are the
--   entrance's own setting (never a legal number, never in zues.law), dated and append-only — the one in force on the
--   day of the approval applies; with none in force no minimum applies. A quote names its contractor, its amount in
--   EUR minor units and its evidence document (evidence's id). An order is approved once: by the general assembly
--   (assembly's decision id, read through its published port) or the board (its decision's reference and the evidence
--   document of its minutes), choosing one of
--   its quotes, with the setting it was checked against, its basis, basis hash, catalogue and engine version.
-- Rule: PM-PMC-007 — every table carries entrance_id and sits under the forced row-level security of RLS-03.

CREATE TABLE maintenance.tender_setting (
  id               uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  effective_from   date NOT NULL,
  threshold_minor  bigint NOT NULL CHECK (threshold_minor >= 0),
  quotes_required  integer NOT NULL CHECK (quotes_required >= 1),
  recorded_at      timestamptz NOT NULL,
  acted_by         uuid REFERENCES registry.party(id),
  UNIQUE (id, entrance_id)
);

CREATE TABLE maintenance.work_quote (
  id             uuid PRIMARY KEY,
  work_order_id  uuid NOT NULL,
  entrance_id    uuid NOT NULL,
  contractor     text NOT NULL CHECK (btrim(contractor) <> '' AND char_length(contractor) <= 200),
  amount_minor   bigint NOT NULL CHECK (amount_minor > 0),
  document_id    uuid NOT NULL,
  recorded_at    timestamptz NOT NULL,
  acted_by       uuid REFERENCES registry.party(id),
  UNIQUE (id, entrance_id),
  UNIQUE (id, work_order_id),
  FOREIGN KEY (work_order_id, entrance_id) REFERENCES maintenance.work_order (id, entrance_id)
);

CREATE TABLE maintenance.tender_approval (
  work_order_id    uuid PRIMARY KEY,
  entrance_id      uuid NOT NULL,
  body             text NOT NULL CHECK (body IN ('GENERAL_ASSEMBLY', 'BOARD')),
  decision_ref     text NOT NULL CHECK (btrim(decision_ref) <> '' AND char_length(decision_ref) <= 100),
  decision_document_id uuid,
  quote_id         uuid NOT NULL,
  approved_on      date NOT NULL,
  quotes_attached  integer NOT NULL CHECK (quotes_attached >= 1),
  setting_id       uuid,
  basis            text NOT NULL CHECK (basis <> ''),
  basis_hash       text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  recorded_at      timestamptz NOT NULL,
  acted_by         uuid REFERENCES registry.party(id),
  CHECK (body <> 'BOARD' OR decision_document_id IS NOT NULL),
  FOREIGN KEY (work_order_id, entrance_id) REFERENCES maintenance.work_order (id, entrance_id),
  FOREIGN KEY (quote_id, work_order_id) REFERENCES maintenance.work_quote (id, work_order_id),
  FOREIGN KEY (setting_id, entrance_id) REFERENCES maintenance.tender_setting (id, entrance_id)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['tender_setting', 'work_quote', 'tender_approval'] LOOP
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
