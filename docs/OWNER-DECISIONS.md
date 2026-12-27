# Owner decisions

Append-only: add a row, never edit one. A changed decision is a new row that names the old one.
"Released without legal sign-off" **yes** means no lawyer confirmed the legal reading: its values stay `verified: false`
and their `TODO(legal)` markers stay. Questions with no answer at all are in [OPEN-LEGAL.md](OPEN-LEGAL.md).

| Date and time (UTC) | Question | Answer chosen | Rules | Where recorded | Released without legal sign-off |
|---|---|---|---|---|---|
| 2026-12-09 09:13 | Which qualified-signature (QES) provider? | Evrotrust, hash-only | PM-FUND-010 | [ADR-015](adr/ADR-015-qes-provider.md), [#57](https://github.com/stpdimitrov/domuvai/issues/57) | — |
| 2026-12-26 21:27 | May owners and residents see the repair plan and open works? | Yes, a narrow read of the repair plan in force and the open works: description, class, state, day. No actor, contractor, price or document | PM-ORG-012 | [#1156](https://github.com/stpdimitrov/domuvai/issues/1156); built by [#1190](https://github.com/stpdimitrov/domuvai/issues/1190) | yes |
| 2026-12-26 21:27 | Who issues the firm's own management-fee invoices? | The deployment's administrator only (as built) | PM-PMC-009 | [#1159](https://github.com/stpdimitrov/domuvai/issues/1159) | yes |
| 2026-12-26 21:27 | What to do with old people records that belong to no entrance? | Tie each to its mandate's or login tie's entrance, list the rest for the administrator, then validate the CHECK | PM-BOOK-011 | [#451](https://github.com/stpdimitrov/domuvai/issues/451) item 1; built by [#1191](https://github.com/stpdimitrov/domuvai/issues/1191) | — |
| 2026-12-26 21:27 | Accept ADR-014: the web app stays thin, offline is only a send queue? | Accept it | PM-SYS-014, PM-SEC-012 | [ADR-014](adr/ADR-014-thin-client.md) | — |
| 2026-12-26 21:27 | Accept ADR-016, the design for the AI assistant module? | Accept it | PM-AI-001…014, PM-LAW-009 | [PR #961](https://github.com/stpdimitrov/domuvai/pull/961) | — |
| 2026-12-26 21:28 | What does an open handover block? | Payments out of the fund, and closing the fund, until the outgoing manager signs the handover act (recommended answer taken) | PM-GOV-018 | this row; built by [#1192](https://github.com/stpdimitrov/domuvai/issues/1192) | yes |
| 2026-12-26 21:28 | What may MUN and OCC see? | MUN is granted by the manager and may only export the users statement, read-only. OCC sees only its own unit's charges and notices (recommended answer taken) | PM-SEC-001 | this row | yes |
| 2026-12-26 21:28 | Does dated data compiled into the law module satisfy the configuration rule? | Yes, provided it passes the sign-off gate (recommended answer taken) | PM-SYS-001, PM-LAW-006 | this row | yes |
| 2026-12-26 21:28 | What may a recorded deviation excuse? | Only paperwork preconditions (late upload, missing photo evidence), never notice, quorum or majority (recommended answer taken) | PM-SYS-006 | this row | yes |
| 2026-12-26 21:35 | Counsel's questions | "Lawyer answers will not come. Take all recommended instead": the recommended answers apply as the owner's decisions | all rules marked `verified: false` | project files, `counsel/recommended-answers.md` | yes |
| 2026-12-26 21:35 | Order of work | Backend, then frontend, then mobile. Mobile is paused; whether it is native is a later decision | — | this row | — |
| 2026-12-26 22:36 | From which day does an open handover block fund payments? | 2026-12-27, in application config `DOMUVAI_HANDOVER_BLOCK_FROM` (a product cut-over date, not a legal number); older handovers are not blocked. **Picked by the coordinating session, not yet confirmed by the owner** | PM-GOV-018 | [#1194](https://github.com/stpdimitrov/domuvai/pull/1194) | — |
| 2026-12-27 00:56 | From which day does an occupant see their unit's charges? | Only the current stay's, from its first day as the book records it: charge lines of runs dated from that day, payments dated from it that settle nothing older; no unit total (arrears, open debts, default interest refused, the statement's balance withheld). **Picked by the coordinating session, not yet confirmed by the owner** | PM-SEC-002 | SEC-OCC2, [#1209](https://github.com/stpdimitrov/domuvai/issues/1209) | — |
