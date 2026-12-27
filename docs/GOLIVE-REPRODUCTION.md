# Go-live reproduction — the one-step runbook

ADR-012 §7: no entrance is billed for real, and no firm is onboarded onto live charges, until at least one real fee sheet
reproduces to the cent through the dry-run. This page is how a real sheet is run when it arrives. The rule is PM-FEE-014
(a past bill is exactly reproducible); the dry-run is unchanged — the same input as `POST …/fee-sheet/dry-run`.

## What you need

- The running `api`'s URL, and a sign-in token of the entrance's **manager or board** (the dry-run's gate, PM-BOOK-005). With
  sign-in switched off (`DOMUVAI_AUTH=off`, a machine of one's own) no token is needed and the record names nobody.
- The entrance's id.
- The firm's sheet as CSV, and — unless its header is the standard one — the **confirmed** column mapping: post the CSV to
  `POST /api/intake/entrances/{entranceId}/fee-sheet/profile`, correct the proposal, save it as JSON.
- The tariff the firm's figures were built on, as JSON: `period` (`YYYY-MM`), `legalDate`, `lines` (each with its GA
  decision) and, when a unit is in business use, `businessMultiplier` and `businessMultiplierDecisionId`. The shape is
  `FeeSheetDryRunRequest` in [api/openapi.json](api/openapi.json), without `csv` and `mapping`.

## The step

```
python3 tools/reproduce_sheet.py --api "$API" --token "$TOKEN" --entrance "$ENTRANCE" \
    --sheet sheet.csv --spec tariff.json --mapping mapping.json
```

It posts to `POST /api/intake/entrances/{entranceId}/fee-sheet/reproductions` and prints the record: the sheet's SHA-256,
the catalogue, engine and basis versions it ran under, then one line per unit that differs (theirs · ours · delta, in
euro and cents) and every violation. Exit code **0 only when the sheet reproduced to the cent**; 1 when it did not; 2
when the api refused the request (a malformed tariff, a 403) — nothing is recorded then.

## What is kept

Every run is appended to `intake.fee_sheet_reproduction`, **pass or fail** — the record is evidence, not a pass mark. It is
never changed nor removed (the database refuses UPDATE, DELETE and TRUNCATE) and is under the entrance's row-level
security. `GET /api/intake/entrances/{entranceId}/fee-sheet/reproductions` lists them, newest first.

## The gate

`zues.app.intake.GoLiveGate.reproducedFor(entranceId)` — intake's published answer — is true once the entrance has at least
one record that reproduced. Until then a **professional** deployment answers 409 to what would bill the entrance: storing a
charge run, and issuing a debit note. Previews and credit notes are never refused.

## A firm's deployment

The gate holds only in professional mode. The default is `SELF_MANAGED`, so a firm's deployment **must** set
`DOMUVAI_DEPLOYMENT_MODE=PROFESSIONAL` on `api` and `worker`; with the variable unset nothing is gated.

**Open:** nothing yet requires the variable in production.

## When it does not reproduce

Read the differing units: a constant delta across units usually means a tariff line is missing or mis-keyed; a delta on
one unit, its ideal parts or occupants in the sheet. Fix the **tariff or mapping**, never the firm's figures, and run
again: each run is its own record.
