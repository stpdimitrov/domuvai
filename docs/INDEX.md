# Index

**domuvai · Stage 1 · rule catalogue v1.10 · legal baseline 2026-09-03**

Boot from this file. Everything a session needs is in this repo; nothing needed to start work lives anywhere else.

## Documents

| # | File | Answers |
|---|---|---|
| 00 | [DEVBRIEF.md](DEVBRIEF.md) | **A developer starts here.** Words, modules, diagrams, the nine non-negotiables |
| 01 | [FUNCTIONAL.md](FUNCTIONAL.md) | **A non-developer starts here.** 16 modules, who uses them, what the product refuses to do |
| 02 | [STAGE1.md](STAGE1.md) | Module contracts, events, standards, NFRs |
| 02a | [STAGE1-ADDENDUM.md](STAGE1-ADDENDUM.md) | `intake`, resumable charge runs, staleness alarms |
| 02b | [GOLIVE-REPRODUCTION.md](GOLIVE-REPRODUCTION.md) | The go-live runbook (ADR-012 §7): run a real fee sheet through the dry-run in one step, keep the record, read the per-cent diff |
| 03 | [ARCHDETAIL.md](ARCHDETAIL.md) | Five detailed drawings |
| 04 | [SEQUENCE.md](SEQUENCE.md) | **The plan.** 36 actions, 6 phases, four gates |
| 05 | [WORKING.md](WORKING.md) | How several developers' sessions split the work without sharing AI context — lanes claimed live (`tools/lanes.py`) |
| 06 | [SAASPLAN.md](SAASPLAN.md) | Who pays, how much, the 90-day pilot |
| 07 | [UIPROMPTS.md](UIPROMPTS.md) | Design prompts, mobile and desktop |
| 08 | [MODULE-TEMPLATE.md](MODULE-TEMPLATE.md) | The extraction-ready module shape every slice follows (Kotlin · Spring Modulith) |
| — | [RULES.md](RULES.md) · [rules.json](rules.json) | The requirements source. 233 rules |
| — | `TRACEABILITY.md` | Rule → test → implementation. Generated locally, not committed: `python3 tools/traceability.py` writes `docs/TRACEABILITY.md` |
| — | `TESTPLAN.md` | The remaining rules as ranked slices. Generated locally, not committed: `python3 tools/testplan.py` (or `tools/lanes.py`) writes `docs/TESTPLAN.md` |
| — | [OWNER-DECISIONS.md](OWNER-DECISIONS.md) · [OPEN-LEGAL.md](OPEN-LEGAL.md) | What the owner decided (append-only) · legal questions with no recommended answer (`python3 tools/open_legal.py`) |
| — | [legal/assumptions-2026-12-30.md](legal/assumptions-2026-12-30.md) | The recommended readings we build on while counsel has not answered — our assumption, not counsel's answer or the owner's sign-off |
| — | [api/openapi.json](api/openapi.json) | The HTTP contract. **Generated from the running code** (ADR-013), each operation citing its rules; validated as OpenAPI 3.1 |
| — | [sessionlog/](sessionlog/) | The session log, one file per entry. Boot: `python3 tools/lanes.py` prints each lane's newest entry; read the newest `H-` handover and your lane's newest entry |
| — | [SESSIONLOG.md](SESSIONLOG.md) | The archive: every entry before 2026-10-10. Takes no new entry |

## Decisions

| ADR | Decision | Status |
|---|---|---|
| [001](adr/ADR-001-rules-mechanism.md) | Dated data + pure functions, no rules engine | **Accepted** |
| [002](adr/ADR-002-authorization.md) | One policy module, RLS as independent backstop · amended 2026-10-10: roles are derived from titles and mandates, the administrator is named in configuration, the matrix is versioned (AUTH-04) — **RLS not built yet** · amendment 2026-12-22, *Accepted*: firm staff derived per entrance from a staff assignment under the contract (ADR-002b) | **Accepted** |
| [003](adr/ADR-003-deployment-topology.md) | Three deployables, fourteen modules, CI-enforced boundaries · amended 2026-09-14 (JVM enforcement) | **Accepted** |
| [004](adr/ADR-004-shared-facilities.md) | A shared facility is a cost-sharing agreement, not a tenant | Accepted 2026-12-23 — counsel after (#963) |
| [005](adr/ADR-005-entrance-as-isolation-unit.md) | The entrance is the isolation unit; the account belongs to it | **Accepted** |
| [006](adr/ADR-006-money-and-numbers.md) | Integer minor units, exact decimals, double-entry per entrance | **Accepted** |
| [007](adr/ADR-007-no-custody.md) | The platform never holds money | Accepted — owner, 2026-12-31; counsel pending, no live money until then |
| [008](adr/ADR-008-explicit-denominator.md) | Every majority carries its denominator explicitly | **Accepted** |
| [009](adr/ADR-009-agent-holds-no-credential.md) | The agent holds no write credential | **Accepted** |
| [010](adr/ADR-010-backend-language.md) | Backend is Kotlin · Spring Boot · Spring Modulith; frontend stays Next.js/TS | **Accepted** |
| [011](adr/ADR-011-frontend-topology.md) | Frontend is a separate Next.js app; contract-first (OpenAPI-generated client); build gate-by-gate; **monorepo** (`web/` here); **OIDC · stateless api · Next.js BFF session** · provider **Keycloak** (amended 2026-10-08) | **Accepted** |
| [012](adr/ADR-012-intake-format-agnostic.md) | Intake is format-agnostic — a per-import column mapping onto known domain fields, not a canonical spreadsheet; a pilot sheet is validation, not schema; a go-live gate caps the risk (§7) | **Accepted** |
| [013](adr/ADR-013-openapi-from-code.md) | The published OpenAPI contract is **generated from the running code** (springdoc); the hand catalogue becomes the rule-traceability map (a running endpoint must cite its rules; unbuilt operations stay, marked planned); the wire format is what runs (`/api/<module>/…`, `camelCase`) | **Accepted** |
| [014](adr/ADR-014-thin-client.md) | The client stays thin at 10,000 users; offline is an own-data read cache plus an idempotent pending-write queue, never a local copy of the record | **Accepted** (2026-12-26, owner) |
| [015](adr/ADR-015-qes-provider.md) | Qualified signatures go through **Evrotrust**, hash-only (only `basis_hash` leaves the platform), behind one provider-neutral signing port; first use the fund handover statement signed by both parties (PM-FUND-010, #57). Live use waits on the contract and a sandbox key | **Accepted** |
| [016](adr/ADR-016-agent-module-design.md) | The agent is a read-and-propose module: it reads as the person asking, writes only its own proposals and evidence, and every legal number in its output comes from `zues.law` | **Accepted** (2026-12-26, owner) |
| [017](adr/ADR-017-encryption-and-key-separation.md) | TLS on every hop (`verify-full` to Postgres), encrypted volume and backups, per-entrance keys (envelope encryption of personal-data fields, a KMS key per entrance), asserted by a start-up check that fails closed (PM-SEC-010) | **Accepted** 2026-12-27 — owner |

**Seventeen of seventeen Accepted.** **ADR-017** (encryption and per-entrance keys) was accepted by the owner on 2026-12-27 with its recommended answers. **ADR-014** (thin client) was accepted by the owner on 2026-12-26; mobile is paused and native or not is the owner's later decision. **ADR-013** (Accepted 2026-09-26) makes the published OpenAPI spec generated from the running code: the precondition for ADR-011's generated TS client. **ADR-007** (no custody) was accepted by the owner on 2026-12-31 without counsel; `rail` may be built, but no real money moves until counsel confirms the licensing route (the condition is in the ADR). ADR-004 (shared facilities) was accepted by the owner on 2026-12-23 ahead of counsel's answer on its §4 (#963), which unblocks `registry` and `maintenance`. **ADR-011** (Accepted 2026-09-21) settles the frontend as a **monorepo** (`web/` in this repo) with **OIDC · stateless api · Next.js BFF** auth — the provider deferred to the first FE auth slice (Keycloak marked as the default); the backend stays frontend-agnostic (REST + OpenAPI). **ADR-012** (Accepted) makes intake format-agnostic — the remaining intake work proceeds **without** a pilot spreadsheet, held to a **go-live gate** (§7): build freely, do not bill real money until a real sheet reproduces to the cent.

**Frontend status:** **scaffolded, UI-first** (PRs #14–#22, 2026-09-22/23) — a marketing landing + the 7-screen manager console (`/portfolio · /entrance · /entrance/charges · /entrance/fund · /debts · /compliance · /assembly`), built from the owner's Claude Design canvases as real responsive React with **typed mock data** (no live `fetch` yet). Green light = *Gate 1 backend contract-complete* — see ADR-011 §3. `registry`, `money` and `intake` for Gate 1 are largely built — units · households · animals · absence · owners/parties · charge compute/persist/post · fund account · unit statement · arrears ageing · intake dry-run + import record · **intake commit** (adopt a reviewed sheet into `registry`, stamped with `import_id` and revertible — S-36). The cross-module **write seam is settled** — outbox events `ImportCommitted`/`ImportReverted`, per MODULE-TEMPLATE laws 1/3 — so the commit *mechanism* is in place. The intake *rich mapping* is built **format-agnostic** (ADR-012): it maps any firm's columns onto our known domain fields per import, so it **no longer waits on the pilot spreadsheet**. A real sheet becomes **validation** (reproduce-to-the-cent against real numbers), not a schema. **Green light reached (S-41, 2026-09-21):** the mapping is exposed through the API (`POST …/fee-sheet/profile` + a confirmed mapping on dry-run/record/commit) and the intake OpenAPI is frozen — **Gate 1 backend is contract-complete.** The Gate-1 frontend can start as a `web/` app in this repo (ADR-011 Accepted: monorepo · OIDC/BFF), on the owner's go-ahead. **S-41b** (2026-09-27) makes a commit adopt each unit's built area, household and owner, stamped and revertible; absences, animals and business use are returned for a person to record from a declaration, never fabricated. **Deviation converging** (ADR-011 amendment 2026-09-23): the screens were built UI-first, ahead of the generated client. **ADR-011 §2.2's enforced boundary now holds** — the published spec is generated from the running code (**API-01**, ADR-013), the TS client is generated from the spec (**WEB-11**, `web/lib/api/`), and the `web` CI job fails when the client and the contract disagree. **`/entrance/charges` is live** (the engine's preview joined to units and owners; a labelled demo basis until the assembly module serves GA decisions). **`/entrance/fund` is live** (WEB-12: the fund's account, balance / committed / available, its disbursements and handover statements; the operating account's balance and the double-entry journal wait on `money`, #68). **`/debts` is live** (WEB-13: every entrance's debtors from one arrears read per entrance, S-G1-02f; interest and the dunning ladder are not built). **`/portfolio` is live** (WEB-19: every entrance with what it owes and its fund's balance and what is available; the columns no backend serves yet show a dash). **`/entrance` is live** (WEB-20: the entrance asked for, who is past the deadline to declare for the book, and its two accounts; the rest of the statutory calendar waits on `compliance`). **The console's footer shows the rule catalogue's version** (WEB-22, PM-SYS-010: served by `GET /api/law/version`, S-G1-01a). **The console is served only where it is switched on** (WEB-14, PM-DEBT-011: `DOMUVAI_CONSOLE=on`, or `next dev`) — anywhere else every path but the landing answers 404 until sign-in exists. **The chain is checked end to end on every PR** (E2E-01): the production web server over the real API over Postgres, every response the live screens use validated against the contract. The other screens are still typed mock data, swapped screen by screen. `web/` is **gated in CI** since WEB-10. The `assembly` / `compliance` screens run **ahead of their backend** — they are design-validated shells, not feature-complete.

## Stage 1 — done and not done

| Artefact | |
|---|---|
| Rule catalogue, 233 rules | done |
| Functional specification | done |
| Module catalogue, 14 modules / 3 deployables | done |
| Event catalogue (`tools/build_events.py` prints the count) | done |
| Cross-cutting standards, NFRs, build order | done |
| Ten ADRs | done — 8 Accepted, 2 awaiting counsel |
| A7 traceability generator | done |
| A8 event JSON schemas | done |
| A9 OpenAPI | done |
| A10 SQL DDL | done |
| A11 test plan across 233 rules | done |

A8 is the serialisation point: it must be merged before two people build modules in parallel.

## Blocked on answers from outside this repo

- [ ] Payments — partner licence, or own PISP authorisation from БНБ (A4)
- [ ] Counsel on the four money-touching unverified rules (A3)
- [ ] Counsel on the custodian's exposure in ADR-004 §4
- [x] QES provider — **Evrotrust**, hash-only ([ADR-015](adr/ADR-015-qes-provider.md), owner 2026-12-09, #57). Absentee ballots (PM-GA-018) may reuse its port — their slice decides
- [ ] Evrotrust commercial contract and sandbox key — the owner (ADR-015 §6)
- [ ] **A signed pilot firm, and one real fee spreadsheet** (A5) — still the highest-value *validation* (reproduce-to-the-cent against real numbers), but **no longer a blocker**: ADR-012 makes intake format-agnostic, so the work proceeds without it
