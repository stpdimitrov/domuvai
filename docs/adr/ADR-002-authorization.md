# ADR-002 — One hand-written policy module, with row-level security as the backstop

| | |
|---|---|
| **Status** | **Accepted** · 2026-09-13 · amended 2026-10-10 (what AUTH-04 built — see the amendment at the end) |
| **Date** | 2026-09-13 |
| **Deciders** | Stoyan Dimitrov |
| **Supersedes** | — |
| **Blocks** | A12 scaffold, A18 identity-org, A19 registry, every read of owners'-book data |

---

## 1 Context

чл. 7 ал. 4 ЗУЕС does not describe a role list. It describes a **relationship**: the management board and the manager may read the book, the controller may read all condominium documentation (PM-GOV-008), an owner may read *their own* data (PM-SEC-002), and the Ministry of Interior may read it only through a logged lawful request (PM-SEC-003). Firm staff get access **per building**, not per firm (PM-PMC-007), and every act is attributable to a named individual, never to the company (PM-PMC-013).

Hand-rolled relationship-based authorization is where security defects concentrate, which argues for an engine. Three facts argue against.

**The relation set is fixed by statute and small.** Zanzibar-style engines earn their complexity when users create arbitrary sharing graphs at runtime — share this document with that person. Nothing here is shared at runtime. The relations are the ones чл. 7 ал. 4 enumerates, and adding one requires an amendment to the law.

**The hard requirement is temporal, not relational.** PM-SEC-011: the system must prove, for any past date, who held which role in which building. Mandates expire at two years (PM-GOV-004); grants change. Policy engines model *now*. Asking one to answer "who could read this in March 2025" is the same fight ADR-001 had with rules engines, for the same reason.

**Authorization sits in the hot path of every read.** A network hop to an external decision point on every book access is latency the p95 budget in Stage 1 §7 cannot absorb.

---

## 2 Decision

**One hand-written policy module — `packages/policy` — holding the чл. 7 ал. 4 matrix exactly once, evaluated against effective-dated role grants. Postgres row-level security is the independent backstop.**

Two layers, and they fail independently:

| Layer | Scope | Catches |
|---|---|---|
| **RLS on `entrance_id`** | Coarse, at the database | Any cross-entrance leak, including one caused by a bug in the policy module |
| **`packages/policy`** | Fine, in the application | Who inside an entrance may see what, as at which date, for which purpose |

That independence is the point. A defect in the policy module cannot leak data across entrances, because the database refuses the rows regardless. No single mistake is sufficient.

The policy module takes `(subject, action, resource, as_at_date)` and returns a decision plus the rule ID that produced it. The date is a required argument, not a default — resolving a past authorization question is an ordinary call, not a special path.

---

## 3 Options considered

| Option | Temporal queries | Hot-path cost | Verdict |
|---|---|---|---|
| **OpenFGA / Zanzibar-style** | Models *now*. Answering PM-SEC-011 means replaying tuple history, which is not what it is for | Network hop per check | Rejected. Pays for runtime sharing flexibility that a statute forbids us from using |
| **Cedar / Oso — embedded policy DSL** | Better, still awkward as-at | In-process, acceptable | Rejected, narrowly. The policy is a dozen statutory rules; a DSL puts a translation layer between чл. 7 ал. 4 and the code, and rule IDs end up outside the type system |
| **Framework RBAC (guards + roles)** | None | Cheap | Rejected. чл. 7 ал. 4 is relationship plus time. A role name cannot express "their own unit" |
| **Hand-written policy module + RLS backstop** ✅ | A required argument | In-process | **Chosen.** One implementation, rule IDs in the types, and a second independent layer that does not share its bugs |

---

## 4 Consequences

**Good**

- One implementation of the matrix. `packages/policy` is named in the repo layout for exactly this reason — the same check cannot drift between modules.
- A past authorization question is an ordinary call with a date argument.
- Every decision returns the rule ID that produced it, so a disclosure log records *why*, not only *what*.
- No vendor in the hot path, no external decision point to operate.

**Bad, and accepted**

- We own the correctness. An engine would have brought a tested evaluator; we bring tests instead.
- A future requirement for genuine runtime sharing — an owner delegating read access to their accountant, say — would strain the model and should reopen this.

**How it is enforced**

1. No module implements its own permission check. Importing anything other than `packages/policy` for an authorization decision fails the dependency rule in CI.
2. Every read of owners'-book data writes a disclosure record with actor, purpose, timestamp and rule ID (PM-BOOK-007).
3. RLS is on for every tenant-scoped table, with a test that attempts a cross-entrance read as each role and expects zero rows.
4. A test replays a past date and asserts the role set matches the grants in force then (PM-SEC-011).
5. ЕГН and full addresses are absent from every list-shaped response by type, not by filter (PM-BOOK-011).

---

## 5 What would reverse this

- A requirement for owner-initiated runtime sharing outside the statutory matrix.
- More than about three consumers of the policy module outside this codebase — at which point an external decision point starts to pay for itself.

---

## 6 Deferred

- Whether the Ministry of Interior lawful-request workflow (PM-SEC-003) is a policy path or a separate audited export. Decide when the first request arrives; until then it is not implemented at all.

---

## Amendment · 2026-10-10 · What AUTH-04 built — where roles come from, who the administrator is, and what "sign-in off" means

**Why this is here.** §2 decides the shape: one policy module, `(subject, action, resource, as_at_date)` → a decision and its rule, row-level security as the backstop. It does not say where a role comes from, who gives the first one, or what happens where nobody is signed in. Slices AUTH-04a…e (#155, #160, #165, #167, #177, #180; 2026-10-09/10) had to settle those to build anything. They were settled in the session, recorded on issues and in `docs/SESSIONLOG.md`, and built — **before** this record. That is the wrong order (no code before its ADR), and this amendment is the catch-up: it records decisions already made and running, dated as such. Nothing here is new.

**Deciders.** Stoyan Dimitrov decided the points marked *owner* below (2026-10-09 in the AUTH-04 session, recorded on #151; 2026-10-10 through the coordinating session, recorded on #171 and #178). The points marked *session* were decided by the building session, stated in each slice's contract before it merged, and stand until the owner says otherwise. **Status of the amendment: Accepted** for the owner's points; the session's points are recorded here so that they can be accepted or reversed deliberately rather than inherited silently.

### 1 Roles are derived, not copied — *owner*

Three options were put (#151): **A** derive each role from the fact that already says it; **B** whoever creates an entrance or commits its import becomes its manager; **C** a separate table of grants for every role. **A was chosen.** B makes a self-declared manager with no protocol behind it; C keeps each fact twice — a title and an OWN grant, a mandate and a BM grant — and the two drift.

| Role (PM-SEC-001) | Comes from | In force on a date |
|---|---|---|
| OWN · USR | `registry.title` (PM-ORG-011) | `[valid_from, valid_to)` |
| BM · MB | `identity_org.management_mandate` | from `valid_from` until a successor, past `valid_to` too (PM-GOV-004; the amendment of 2026-10-31) |
| CTL · CSH | `identity_org.management_mandate` | `[valid_from, valid_to)` |
| SYS_ADMIN | the deployment's configuration | while configured — not dated (see §6 below) |
| OCC · PMC staff · MUN | nobody holds them | until their modules exist |

The policy module reads no table and imports no other module. The modules that own the facts answer it through one port, `RoleSource` (`TitleRoles` in `registry`, `MandateRoles` and `Administrators` in `identity_org`), and each answer names its entrance; an answer for another entrance is dropped, not trusted. So §2's "role grants" are not a table: STAGE1 §5's `role_grant` is not built and is not planned.

*Session:* a mandate's last day is excluded · a successor is the day recorded on the mandate, or failing that the first day of a later executive mandate of the entrance · the controller and the cashier do not continue past their dates — PM-GOV-004 names the board and the manager only · mandates are recorded in the order they began, and a new executive mandate ends the ones it succeeds (*owner*, 2026-10-10: it stamps the predecessor automatically; PM-GOV-003 and PM-GOV-006 are not enforced at recording — they are `assembly`'s).

### 2 The administrator — *owner*

SYS_ADMIN is the login, or logins, named in `DOMUVAI_AUTH_ADMINS` — subjects of the api's own issuer. **Never created through the API**: nobody promotes themselves. It may do exactly two things — **tie and untie a login to a party**, and **record and end a mandate of an entrance** from its protocol — and it **does not read the book**: чл. 7 ал. 4 does not name it (PM-BOOK-006). This is how the first manager of an entrance comes to exist: the operator records the mandate from the paper protocol.

*Session:* the administrator is a login, not a party, and its login is never tied to one — tied, it would hold that party's roles · its lines in the matrix are carried on their own kind of resource only (a login is the deployment's, a mandate an entrance's), and nothing an entrance's source says can make an administrator · every tie, untie, record, end and refused attempt by a signed-in login is an insert-only entry (`identity_org.login_act`, `identity_org.mandate_act`; PM-SEC-004), written in the act's own transaction · a mandate's row is kept by a trigger: added, its end recorded once, nothing else changed, never removed (PM-SEC-011).

### 3 The matrix, and its version — *session*

The matrix is data in one place, `Policy.MATRIX`, with `Policy.MATRIX_VERSION`; a test pins every line to the number, so a change to the matrix is a change to the version (PM-SEC-001: "testable and versioned"). Every decision carries the version and the rule that decided; a refusal cites the rule that governs the action. Version 4, as running:

| Action | Who | Rule |
|---|---|---|
| read an entrance's book, its access log, the owners list, the overdue-declarations list | BM · MB · CTL | PM-BOOK-006 |
| read one unit's entry in the book | BM · MB · CTL · an OWN holder of that unit | PM-BOOK-006 |
| anonymise what is past its retention window | BM · MB | PM-BOOK-010 |
| tie or untie a login | SYS_ADMIN | PM-SEC-001 |
| record or end a mandate of an entrance | SYS_ADMIN | PM-SEC-001 |

Everything else is refused. *Owner* (2026-10-10, #178): the two names lists are read by the manager, the board and the controller; **the retention pass is run by the manager and the board only** — the controller reads all and writes none (PM-GOV-008), the administrator does neither; every served and refused read of the lists is entered in `registry.book_access` with the reader from the sign-in and a **fixed purpose naming the list**, since a screen states none (PM-BOOK-007).

*Session:* who may is decided **as at the day of the access, in Sofia** — never the date the book or a list is asked for; a former manager does not read "as of" his own term · the reader is the party the api's own record ties the token's login to, never a parameter and never a claim · the decision comes first and a refused caller learns nothing else — not whether the entrance exists, nor what the request lacked · a refusal is a 403 and an entry that stays · the guard is on what an HTTP caller is given; other modules that use a module's services in-process are not callers.

### 4 With sign-in switched off — *owner* for the lists and the retention pass, *session* for the book

`DOMUVAI_AUTH=off` (ADR-011) means there is no token, so nobody is asking and nothing can be decided. "Off" is the mode said in so many words; a setting that is missing or misspelt is not off.

| | With sign-in off |
|---|---|
| the book, its access log | refused (*session*, AUTH-04b) |
| the owners list, the overdue-declarations list | served, and entered as given to nobody — outcome `OPEN` (*owner*, Q3) |
| the retention pass | **refused** — "an act that cannot be undone never runs with nobody accountable" (*owner*, Q3) |
| tying a login, recording a mandate | refused: there is no login, so no administrator (*session*). **Recording a mandate: amended 2026-11-01, below** |

The lists stay served so that the console works on a developer's machine, where no identity provider runs. The cost, accepted: one more thing that depends on that switch being off in production — the application refuses to start open unless told, and says so loudly when it is.

### 5 How it is enforced — what §4 promised, and what exists

- **One implementation of the matrix:** holds. `ModularityTests` verifies `policy` depends on no module.
- **A disclosure record with actor, purpose, timestamp and rule (§4.2):** holds for the book, its log, the two lists and the retention pass.
- **A test replays a past date (§4.4):** holds — `MandateRolesIT`, `MandateAdministrationIT`.
- **Every slice:** a fresh-context security review before merge, and mutants that must be killed — "always allow", "the date ignored", "the actor taken from the caller" among them.
- **Not yet true — §4.1 and §4.3:** no CI rule forbids a module from deciding access on its own, and **row-level security is not built**. Until it is, the policy module is the only lock, and §2's "no single mistake is sufficient" does not yet hold.

### 6 Deferred — still open after AUTH-04

- **Row-level security** (§2, §4.3) — its own slice.
- **The unguarded operations** — only the nine named in §3 ask the policy; every other operation of the api asks only for a valid token. Listed by priority in #164, with owners' names still reaching callers through the money module's statements and arrears (PM-SEC-002).
- **For counsel:** whether "the owner for their own data" (PM-BOOK-006) is the whole entry of the owner's unit or only the person's own line — the matrix has the line, no endpoint serves it · whether the control board continues in office past its term as the management board does (чл. 24) · whether PM-SEC-011's "prove, for any past date" means as the record now stands or as it was known on the day — a mandate recorded late changes the answer for days already past.
- **For the owner:** an administrator can untie a manager's login and tie another login to that party, and can record a mandate on an invented protocol reference; both are on the record, and nothing reads or alerts on the record yet.
- **PM-SEC-011 is not met for SYS_ADMIN:** who was an administrator on a past day is configuration, not dated data.
- A reader-stated purpose for the names lists; an owner's read of their own data; a resident directory (PM-BOOK-011); who may see an entrance's units; no separate database role guards the insert-only tables against the database's owner.
- §6's Ministry of Interior request (PM-SEC-003): unchanged — not built, and refused.

### 7 What would reverse this amendment

- A second source for the same role appears — a grants table beside titles or mandates — or a role is needed that no existing fact says (firm staff per building, PM-PMC-007): that reopens §1.
- An administrator needs to act for more than one deployment's issuer, or must be provable for a past date: that reopens §2 in favour of dated data.
- An identity provider can run wherever the console runs: then §4's exception for the lists has no reason left, and they are refused with sign-in off like everything else.

---

## Amendment · 2026-10-11 · After the audit — the term is the law's, and "successor" has one reading

A read-only audit of the 2026-10-10 amendment's code (a fresh session, at `main` 223476d) found three places where what was built and what was written disagreed. Each is corrected in its own slice; this records what the first two changed in the decisions above — the third (the administrator and a login already tied) adds its own lines when it lands. **Deciders:** Stoyan Dimitrov for the points marked *owner* (2026-10-11, through the coordinating session); the building session for the rest.

- **§1's table — "past `valid_to` until a successor (PM-GOV-004)".** The 2026-10-10 text read a successor as "the first day of a later executive mandate of the entrance". That was one of two readings in the code: the recording side never ended a board member still in term, the reading side ended an expired one on any later executive mandate — so a member lost the office at term end because a colleague had been by-elected. *Owner* (2026-10-11): **a board member past term continues until a recorded end, a later sole manager, or a board member whose mandate begins on or after that member's own last day; a by-election during the term succeeds nobody.** "Last day" is built as the day the term ends — `valid_to`, the first day outside it. One function, `Mandate.succeeds`, now says it, and both sides ask it (AUD-02, #194): the recording side on the day a successor is recorded, so it ends a manager or a member even within their own dates; the reading side only of a mandate whose dates have run out and that nobody ended. *Session:* a firm's mandate succeeds a manager always and a board member as another member would. The accepted risk and the question for counsel are `docs/RULES.md` §7, question 11.
- **The mandate's term.** It lived only as an SQL check, against PM-SYS-001 and PM-SYS-002. It is now dated constants in `law` — the board's and the manager's (PM-GOV-004), the controller's (PM-GOV-007), and the cashier's, unconfirmed (*owner*, 2026-10-11: the cashier keeps the cap) — read on the mandate's first day where a mandate is recorded; the SQL check is dropped (*session*), and gate 8 reads migrations for durations (AUD-01, #190).
- **§2 — "the administrator … its login is never tied to one".** As written on 2026-10-10 this held only where a tie is made: a subject already tied to a party could be added to `DOMUVAI_AUTH_ADMINS`, and one login would then read the book and say who everybody is. *Session* (AUD-03, #199): it now holds whichever came first. **At decision time**, a login tied to a party never administers, named or not — this alone closes the finding, for a tie made before the list was written and for one made after by a path that does not ask. Of the two powers the tied login keeps its party's: that rests on a mandate or a title, the administrator's on a line of configuration. **At start**, the application also looks every named administrator up in its own record of ties and **does not come up** if one is tied, naming the subject: it closes nothing further, it makes the mistake seen when it is made instead of leaving an administrator who is quietly refused everything. Accepted with it: a tie written for an administrator's subject by SQL, or by code that does not ask, stops the api at its next restart — recovered by taking the subject off the list or removing the tie; whoever can write that table can already do worse.

## Amendment · 2026-10-31 · A successor ends the mandate inside the term too

The 2026-10-11 amendment left one difference between the two sides: the recording side ended a manager or a member within their own dates, the reading side only past them. So two overlapping manager mandates with no `succeeded_at` were both "the manager" until the older one's `valid_to`, and both could convene an assembly (#193). **Deciders.** Stoyan Dimitrov for the points marked *owner*; the building session for the rest.

- **§1's table — "past `valid_to` until a successor (PM-GOV-004)".** The reader now asks `Mandate.succeeds` on every day, not only past `valid_to`, and the two sides have no difference left (GOV-02). A later manager ends every earlier executive mandate and a later board member ends an earlier manager, on the later mandate's first day, the day the recorder stamps. *Owner* (2026-10-31, "go 1 3 4", on the reading of 2026-10-10 and 2026-10-11): the overlap is not refused, since a new executive mandate stamps the predecessor. A by-election during the term still succeeds nobody.
- **Not settled, built strictest, asked on #387.** A board replaced mid-term reads as by-elections: the old members hold until an end is recorded for each. A firm's mandate beginning inside a manager's term ends the manager from its first day, the reading that leaves the fewest holding the powers (*session*, as on 2026-10-11, the firm's reading is not the owner's). No endpoint records a firm's mandate.

## Amendment · 2026-11-01 · With sign-in off a mandate is recorded with nobody named

§4 refused a mandate with sign-in off. So nobody could record one on a machine with no identity provider, and the demo seed could not give its fund account the manager FUND-02 (#428) needs. *Owner* (2026-11-01, #429, option A): "Yes to all three".

- **§4's row.** With sign-in off, in so many words, and nobody asking, a mandate is recorded, as a paper decision is (DEC-01). Its entry, and the entry of each mandate it ends, is written in the act's own transaction and names nobody (GOV-03). The open mode sits beside the policy, as in `MoneyAccess`, so `Policy.MATRIX` does not change. With sign-in on nothing changes.
- **Still refused with sign-in off.** Tying a login, and ending a mandate, which the seed does not need (*session*, the contract of GOV-03). A refused attempt with nobody signed in writes nothing.
- **The cost.** One more write depends on the switch being off in production. §4's guard answers it as before: the application refuses to start open unless told, and beside an issuer it refuses to start open at all.

## Amendment · 2026-12-20 · Row-level security, first schema: money (RLS-01)

§2's backstop is built for the `money` schema; the other schemas follow one per lane (RLS-02…), each with its own migration and IT. **Deciders.** Stoyan Dimitrov confirmed the slice (2026-12-20, "Database access backstop (RLS)"); the points below are the building session's, stated in the PR, and stand until the owner says otherwise.

- **Where the scope comes from.** Only from the request's path (`zues.app.RequestEntranceScope`): `{entranceId}` names it; a `{unitId}` with no entrance is the entrance the registry holds the unit in; anything else names none. Never a body, a parameter or the policy's decision — the two layers share no input but the path.
- **How it reaches the database.** One hook, `zues.app.ScopedDataSource`: every connection handed out is set to the taking thread's scope — `role` and `app.entrances` — at checkout, for the session (not `SET LOCAL`): a read outside a transaction runs in the same scope as one inside, and each borrower sets their own. A request runs as `domuvai_scoped` (NOLOGIN, no BYPASSRLS, owns nothing), so the policies bind it even where the login is a superuser, as in dev and CI. `FORCE ROW LEVEL SECURITY` binds a non-superuser owner too.
- **Default deny.** Work nobody scoped — an event listener's thread, a request whose path names no entrance — sees no money row and writes none.
- **SYSTEM.** The deployment's own work runs as the login with `app.entrances = SYSTEM`, named and logged: the application's start (migrations, the event registry's table, the checks at start — until the context is refreshed), the nightly sweep. A test class's own fixtures run in a SYSTEM scope too (`zues.app.FixtureScope`, test sources); its MockMvc requests are scoped by their paths.
- **Accepted.** The role switch is a session setting, so SQL that runs `RESET ROLE` escapes it: this is a backstop against a logic error, not against injection. The migration creates a role (`CREATEROLE` for the login that migrates, or the role made beforehand by the operator).

## Amendment · 2026-12-20 · Row-level security on identity_org; the policy's read of the entrance asked about (RLS-04)

Every `identity_org` table that carries `entrance_id` is under the RLS-01 policy; the association agreement's parts (`association_body`, `association_founder`) are seen and written exactly where their agreement is; `login` and `login_act` stay outside — a sign-in names a party, not an entrance, and is read before any entrance is known. **Deciders.** As RLS-01 (Stoyan Dimitrov, 2026-12-20); the point below is the building session's, stated in the PR.

- **The policy's own read.** Roles from mandates are read in the scope of exactly the entrance the policy is asked about (`zues.app.identity_org.AskedEntrance`) — never SYSTEM, never wider — on a connection of its own when the request's scope does not cover it. A request whose path names no entrance (an entrance named in a body, an import found by its id, `decideInAny`) is still decided by the asker's mandates there; what leaves the read is a role, not a row, and the request's own connection still sees nothing.

---

## Amendment · 2026-12-22 · Firm staff act per entrance, within the powers the contract delegates (ADR-002b) — **Accepted**

> **Status of this amendment: Accepted** · 2026-12-22, by Stoyan Dimitrov (decision card, "Accept it", 08:40) — option B. Proposed the same day. Its §2.4 still waits on counsel (§7 below; #957): until counsel answers, no act is marked delegable. **Deciders:** Stoyan Dimitrov; counsel for the list of acts that stay with the chair. Built by PMC-20 (the assignment, PMC_STAFF derived) and PMC-21 (the delegated-powers checklist). Who records an assignment (the administrator) and who reads it (the manager, the board, the controller) are PMC-20's defaults pending the owner (§6, §7 owner questions 2 and 4).

### 1 Context

**The gap.** The 2026-10-10 amendment derives every role from a fact that already says it — titles give OWN · USR, mandates give BM · MB · CTL · CSH — and forbids a table of grants. Its table ends with "OCC · PMC staff · MUN — nobody holds them", and `Mandate.role` is none for the firm's own mandate (`PMC`). So in `PROFESSIONAL` mode a firm can hold a recorded management contract and none of its people can do anything under it. Its §7 named this as a trigger: "a role is needed that no existing fact says (firm staff per building, PM-PMC-007): that reopens §1." This amendment is that reopening.

**The rules it must satisfy**, quoted from `docs/rules.json`:

| Rule | Text |
|---|---|
| PM-PMC-005 | "The management contract MUST define the scope of delegated powers and their limits." — acceptance: "Powers are a checklist that drives in-app permissions for that building." |
| PM-PMC-007 | "The system MUST be multi-tenant at portfolio level with hard data isolation per building; staff access MUST be granted per building." — acceptance: "A property officer assigned to Building A cannot read Building B." |
| PM-PMC-010 | "Offboarding a building MUST produce a complete handover pack: book, protocols, ledgers, fund balance, contracts, compliance history, and MUST NOT be blocked by commercial disputes." |
| PM-PMC-016 | "Where a company acts as cashier, the accountability rules for the cashbox and the annual control-board audit MUST still apply." — acceptance: "Controller retains read access to company-kept records for that building." |
| PM-PMC-017 ⚠ | "The system MUST record which statutory duties the GA delegated and which remain with the elected chair, since some acts remain personal (e.g. signing the чл. 410 application)." — acceptance: "Duty matrix per building; undelegatable acts are marked and routed to the chair." `verified: false` |
| PM-SEC-001 | "Access MUST be role-based and building-scoped; roles: OWN, USR, OCC, BM, MB, CTL, CSH, PMC staff, MUN (read-only export), SYS_ADMIN." — acceptance: "Permission matrix is testable and versioned." |

Also bearing on it: PM-PMC-008 (no inter-building transfers), PM-PMC-013 ("Staff actions taken on behalf of a building MUST be attributable to a named individual, not to the company"), PM-SEC-011 (who held which role on any past date). "Building" in these rules is the entrance (ADR-005).

**What already exists.** ADR-005 §2 lists, among what "the firm holds, for the mandate", **"Staff assignments"** — the fact is already named, and named as the firm's, bounded by the mandate. The firm's mandate is recorded (`identity_org`, body `PMC`, PM-PMC-006) and is an executive mandate for succession (`Mandate.executive`). Row-level security scopes every request by the entrance in its path (RLS-01, RLS-04). The feature serves `PROFESSIONAL` only: a self-managed deployment has no firm (PM-PMC-014).

### 2 Decision (proposed)

1. **PMC_STAFF is derived, never granted.** A person holds PMC_STAFF in an entrance on a day if and only if, on that day, all three hold: (a) a **staff assignment** names that person, that firm and that entrance, and is in force; (b) **the firm's own mandate** (`PMC`) over that entrance is in force; (c) the person's login is tied to their own party — a natural person, never the firm (PM-PMC-013). End the firm's mandate and every assignment under it stops answering the same day, with nothing revoked by hand.
2. **The staff assignment is a dated, append-only fact of the firm, recorded under the contract.** It carries the firm, the person, the entrance, the firm's mandate it serves under, `valid_from`/`valid_to` and the reference of the firm's written assignment; it is added, its end recorded once, never changed or removed (PM-SEC-004, PM-SEC-011), like a mandate. It carries **no role and no permission** — only who the firm put on which entrance, when.
3. **What staff may do is the contract's delegated-powers checklist, and only that** (PM-PMC-005). The firm's mandate records the checklist of powers the general assembly delegated (PM-PMC-017), dated with the mandate; a change is a new decision and a new record. Each checklist item maps to `Policy.Action`s in **`Policy.MATRIX`**, the one place: a PMC_STAFF line is a `Permit` that carries the condition "this action's power is on the entrance's checklist in force on that day", the way `ownUnitOnly` carries "this unit". A new power is a matrix line and a version bump, never a check of a module's own.
4. **Some acts stay with the chair, whatever the checklist says** (PM-PMC-017). Which acts those are is **legal content, and not decided here**: the rule names one example (signing the чл. 410 application) and is `verified: false`. The mechanism is an **allow-list, not a deny-list**: a power may appear on a checklist only once it is marked delegable; until counsel answers, a power not so marked is refused to PMC_STAFF and the action stays with the board and the manager as today. `TODO(legal): PM-PMC-017` in the implementing slice.
5. **Per entrance only, never across** (PM-PMC-007/008, ADR-005). The policy decides per entrance as now; a portfolio view is an aggregation of per-entrance decisions over the person's live assignments, never a firm-wide predicate. **RLS is unchanged**: the request's scope still comes only from its path; nothing a firm or an assignment says widens it.
6. **What does not change.** The controller's reads stay with the controller, assigned staff or not (PM-PMC-016). The handover pack is the entrance's job, run without any firm account (ADR-005 check 6, PM-PMC-010): staff are not on its path and cannot block it. The administrator still reads no book. The firm itself — a legal person — holds no role and logs in as nobody.

### 3 Options considered

| Option | Complexity | Fixes "staff per entrance, bounded by the contract" | Verdict |
|---|---|---|---|
| **A · A grants table** — `role_grant(person, entrance, PMC_STAFF, from, to)` | Low | Yes, until the contract ends — the grant does not | Rejected. It is the 2026-10-10 amendment's option C again: the grant copies a fact the contract already holds, and the two drift — a grant outlives a terminated contract unless someone remembers to end it, which PM-PMC-010's "not blocked by commercial disputes" makes the likeliest moment to forget. It also says nothing about which powers |
| **B · Contract-derived staff assignment** ✅ | Medium — one insert-only table, one `RoleSource` answer, a conditional `Permit` | Yes: the role ends with the contract by construction, and the powers are the contract's | **Chosen** |
| **C · Staff as mandate holders** — each staff member recorded as a `management_mandate` of their own | Low in code, high in meaning | Partly | Rejected. A mandate is the assembly's act (PM-GOV-004): elected, term-capped, succeeding and succeeded (`Mandate.succeeds`). Staff are appointed and moved by the firm, not elected; recorded as executive mandates, each new one would end the manager under succession, and excluding them makes a mandate that is not one. It also gives a staff member the whole office's powers, not the contract's checklist |

**Is B the "grant" the 2026-10-10 amendment forbids?** No, and the difference is the whole decision. What was forbidden is a **second copy** of a fact that already exists elsewhere — an OWN grant beside a title, a BM grant beside a mandate. The staff assignment copies nothing: no other record says which person the firm put on which entrance. It is a **primary fact** (ADR-005 names it), like a title or a mandate, and like them it carries no role — the role is computed from it, the firm's mandate and the checklist, on the day asked. A grant is a permission written down; an assignment is a fact the permission is derived from. Where B would become a grants table — an assignment row that names powers of its own beyond the contract — §6 below keeps it out.

**B against C.** Both derive from a recorded fact. C borrows the mandate's lifecycle, which belongs to the assembly's officers; B keeps the firm's internal act separate and makes it subordinate to the firm's own mandate, so ending the contract ends everyone under it.

### 4 Consequences

**Good**
- PM-PMC-007's acceptance becomes a test that cannot pass by accident: an assignment to entrance A answers nothing for B in the policy (an answer for another entrance is dropped, as for every `RoleSource`), and the database refuses B's rows regardless.
- The role ends with the contract, on the contract's own date, with no revoking step (PM-PMC-010).
- Every act is a named person's (PM-PMC-013); a past day's staff is an ordinary question (PM-SEC-011).
- The checklist is the contract's, read by the policy, so "what the firm may do here" has one home.

**Bad, and accepted**
- A third condition on a `Permit` (the checklist), beside the role and `ownUnitOnly`: the matrix grows a dimension.
- Until counsel answers §2.4, staff can do only what is marked delegable — possibly nothing beyond reading — and the board keeps doing the rest. That is the strictest reading, chosen on purpose.
- An assignment recorded late changes the answer for days already past — the same question already open for mandates (§6 of the 2026-10-10 amendment).

**How it is enforced** (the implementing slice's tests, named by rule ID)
- PM-PMC-007: a person assigned to A is refused on B, and reads zero rows of B under RLS.
- PM-PMC-005: an action whose power is not on the checklist is refused to PMC_STAFF; on it, allowed.
- PM-PMC-017: a power not marked delegable is refused even when a checklist lists it; the act is still the chair's.
- PM-PMC-010: the day the firm's mandate ends, the role is gone; the handover export runs with every firm login untied.
- PM-PMC-016: the controller's reads are unchanged with a firm in place.
- PM-SEC-011: a past date replays the staff in force then. Mutants to kill: "the mandate ignored", "the checklist ignored", "the entrance ignored".

### 5 What would reverse this

- Counsel answers that a staff member must be named in the assembly's own decision to act (not only the firm): then the assignment is the assembly's act, and option C, with its succession reworked, is back on the table.
- A firm needs to give one person different powers per document or per day, at runtime: that is runtime sharing, and reopens §5 of the original decision.

### 6 Deferred

- **Who records an assignment** (owner) — proposed first: the administrator, from the firm's written assignment, as it records a mandate from a protocol; a firm-principal login later.
- **Whether an assignment may narrow the checklist for one person** (owner) — never widen it; narrowing is the only form allowed if at all.
- **The checklist's vocabulary and its mapping to today's actions** — proposed in the implementing slice's contract, confirmed by the owner there; each item a matrix line.
- **Where the code lives** — the module that owns the firm's mandate (`identity_org` today) answers through `RoleSource`; the slice states it.
- **Read access after the contract ends** — ADR-005 §6's question; until answered, none.

### 7 Open questions

**For counsel**
1. Which statutory acts of the chair or manager cannot be delegated to a management firm (PM-PMC-017, чл. 19, чл. 38 ал. 2)? The rule gives one example; the list is not ours to write.
2. While a power is delegated to the firm, does the chair keep it concurrently, or is it the firm's alone for the contract's term?
3. Must the person who acts for the firm be named in the assembly's decision, or is the firm's own assignment enough?
4. May a departed firm keep read access to the periods it managed — for its own accountability — and for how long (ADR-005 §6)?

**For the owner**
1. Accept, amend or reject this amendment (option B).
2. Who records a staff assignment — the administrator first, as proposed, or a firm principal from the start?
3. May an assignment narrow the contract's powers for one staff member?
4. Should the entrance's board and controller see the firm's staff assignments (proposed: yes, beside the mandates they already read)?
