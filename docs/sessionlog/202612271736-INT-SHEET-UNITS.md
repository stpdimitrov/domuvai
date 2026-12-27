## INT-SHEET-UNITS · 2026-12-27 · A reproduction opens the gate only if the sheet covers every registry unit (#1322, closes #1320)
**Did** — each reproduction now stores `covered` and what the sheet lacks: missing, unknown and repeated units, a zero total; the gate needs `reproduced` and `covered`. The registry's designations go into the basis. Intake asks through its own port (`EntranceDesignations`), which `registry` answers — a direct import would close a module cycle.
**Rules covered** — PM-FEE-014 (ADR-012 §7)
**Tests added** — `PM-FEE-014 a sheet missing a unit does not open the gate` · `… naming an unknown unit …` · `PM-FEE-014 a zero-total sheet does not open the gate` · `PM-FEE-014 a full sheet that reproduces opens the gate` (`FeeSheetReproductionIT`) · three in `SheetCoverageTest`
**Decisions** — none. Runs recorded before this are not rewritten (append-only) and read `covered = false`: they open nothing until the sheet is recorded again.
**Open** — a unit added after a covered run does not close the gate again. The e2e seed's sheet already names all six seeded units.
**Read first next time** — `docs/adr/` 012 §7 · `intake/SheetCoverage.kt`
**Successor** — see the PR
**Cost** — context ~110k tokens · ~25 turns · Claude Sonnet 5.6
