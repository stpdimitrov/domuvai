-- FEE-NOTE — a correction of an issued charge is a credit or debit note, never an edit (#1099).
-- Rule: PM-FEE-015 — fee changes MUST NOT alter already-issued bills; corrections MUST be issued as credit or debit notes.
-- Rule: PM-PMC-007 — the new table carries entrance_id and sits under the forced row-level security of RLS-01.
--
-- An issued charge line was already kept from UPDATE (V1, charge_line_no_update); it could still be deleted. It no
-- longer can. A note cites the line it corrects — the line's entrance and unit by a foreign key, so a note can never
-- name a charge of another entrance or another unit — and posts its own balanced journal, whose id is the note's id.

-- Rule: PM-FEE-015
CREATE RULE charge_line_no_delete AS ON DELETE TO money.charge_line DO INSTEAD NOTHING;
ALTER TABLE money.charge_line ADD CONSTRAINT charge_line_of_unit UNIQUE (id, entrance_id, unit_id);

-- Rule: PM-FEE-015
CREATE TABLE money.charge_note (
  id               uuid PRIMARY KEY,                 -- the id of its journal
  entrance_id      uuid NOT NULL REFERENCES registry.entrance(id),
  charge_line_id   uuid NOT NULL,
  unit_id          uuid NOT NULL,
  kind             text NOT NULL CHECK (kind IN ('CREDIT','DEBIT')),
  amount_minor     money_minor NOT NULL CHECK (amount_minor > 0),
  currency         currency_eur NOT NULL DEFAULT 'EUR',
  value_date       date NOT NULL,
  reason           text NOT NULL CHECK (btrim(reason) <> ''),
  basis            json NOT NULL,
  basis_hash       text NOT NULL,
  law_version      text NOT NULL,
  engine_version   text NOT NULL,
  idempotency_key  text NOT NULL,
  recorded_by      uuid REFERENCES registry.party(id),
  recorded_at      timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (charge_line_id, entrance_id, unit_id) REFERENCES money.charge_line (id, entrance_id, unit_id),
  -- a retried request records one note, never two
  UNIQUE (entrance_id, idempotency_key)
);
CREATE INDEX charge_note_line ON money.charge_note (charge_line_id);

-- A note is never rewritten or taken back: a wrong note is corrected by another note.
CREATE RULE charge_note_no_update AS ON UPDATE TO money.charge_note DO INSTEAD NOTHING;
CREATE RULE charge_note_no_delete AS ON DELETE TO money.charge_note DO INSTEAD NOTHING;
GRANT SELECT, INSERT ON money.charge_note TO domuvai_scoped;
REVOKE UPDATE, DELETE ON money.charge_note FROM domuvai_scoped;
ALTER TABLE money.charge_note ENABLE ROW LEVEL SECURITY;
ALTER TABLE money.charge_note FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON money.charge_note
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
