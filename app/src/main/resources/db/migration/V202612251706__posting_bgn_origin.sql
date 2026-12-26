-- FEE-BGN — a pre-2026 lev record keeps its original amount, the rate and the converted value (Audit C, F6, 2026-12-25).
-- Rule: PM-FEE-016 — a historic BGN record retains the original amount, the rate and the converted value.
-- Rule: PM-PMC-007 — the new table carries entrance_id and sits under the forced row-level security of RLS-01.
--
-- The posting stays euro (currency_eur): the ledger holds one currency, so every balance sums without a conversion.
-- Beside a posting converted from leva sits its origin: the stotinki it was, the rate row it was converted at (value
-- and in-force-from, written by the application from zues.law — no rate is typed here) and the cents it became.
-- The cents are the posting's own amount and the date its own date, by a foreign key on the three of them; the
-- conversion is checked again here (round() is half away from zero, as zues.law.bgnToEur), and a record dated on or
-- after the rate's first day is refused.

ALTER TABLE money.posting ADD CONSTRAINT posting_amount_as_dated UNIQUE (id, entrance_id, amount_minor, value_date);

CREATE TABLE money.posting_bgn_origin (
  posting_id         uuid PRIMARY KEY,
  entrance_id        uuid NOT NULL REFERENCES registry.entrance(id),
  original_minor     money_minor NOT NULL,
  original_currency  text NOT NULL CHECK (original_currency = 'BGN'),
  rate               numeric NOT NULL CHECK (rate > 0),
  rate_in_force_from date NOT NULL,
  converted_minor    money_minor NOT NULL,
  value_date         date NOT NULL,
  law_version        text NOT NULL,
  engine_version     text NOT NULL,
  recorded_at        timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (posting_id, entrance_id, converted_minor, value_date)
    REFERENCES money.posting (id, entrance_id, amount_minor, value_date),
  CONSTRAINT bgn_origin_before_the_euro CHECK (value_date < rate_in_force_from),
  CONSTRAINT bgn_origin_converted CHECK (converted_minor = round(original_minor / rate))
);

CREATE FUNCTION money.bgn_origin_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'money.% is append-only (PM-FEE-016: a lev record keeps what it was)', TG_TABLE_NAME;
END $$;

CREATE TRIGGER posting_bgn_origin_kept BEFORE UPDATE OR DELETE ON money.posting_bgn_origin
  FOR EACH ROW EXECUTE FUNCTION money.bgn_origin_is_kept();
CREATE TRIGGER posting_bgn_origin_not_emptied BEFORE TRUNCATE ON money.posting_bgn_origin
  FOR EACH STATEMENT EXECUTE FUNCTION money.bgn_origin_is_kept();
GRANT SELECT, INSERT ON money.posting_bgn_origin TO domuvai_scoped;
REVOKE UPDATE, DELETE ON money.posting_bgn_origin FROM domuvai_scoped;
ALTER TABLE money.posting_bgn_origin ENABLE ROW LEVEL SECURITY;
ALTER TABLE money.posting_bgn_origin FORCE ROW LEVEL SECURITY;
CREATE POLICY entrance_scope ON money.posting_bgn_origin
  USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
  WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system());
