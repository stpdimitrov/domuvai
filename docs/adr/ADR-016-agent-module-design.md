# ADR-016 — The agent is a read-and-propose module: it reads as the person asking, writes only its own proposals and evidence, and every legal number in its output comes from `zues.law`

| | |
|---|---|
| **Status** | **Accepted** · 2026-12-26 — the owner, decision card "Accept ADR-016, the design for the AI assistant module?" → "Accept it". The parts that need counsel (§7.2: disclosure, the processing agreement and transfer, evidence retention) stay off; counsel's answer will not come (owner, 2026-12-26 21:35), so they follow the recommended answers, released without legal sign-off |
| **Date** | 2026-12-22 |
| **Deciders** | Stoyan Dimitrov (owner); counsel for §7.2 (disclosure, the processing agreement and transfer, how long the evidence is kept) |
| **Supersedes** | — (builds on ADR-009, which stays as written) |
| **Blocks** | Any code in the `agent` module (DEVBRIEF A34): the capability registry, `agent.proposal*`, the model port, every capability |

---

## 1 Context

ADR-009 (Accepted) settles *where the agent's limits live*: absence first, credential second, human release third. It does not settle *what the module is* — which deployable runs it, what it may read and through what, how a draft turns into an act, what it records, and what happens to personal data on its way to a model. Those choices are expensive to unwind (a schema, a database role, a provider contract), so they are decided here before the first line of `agent` code.

### The rules the design must meet — quoted from `docs/rules.json`

| ID | Rule | Source | Acceptance |
|---|---|---|---|
| PM-AI-001 | "The AI MUST NOT be recorded as manager, chair, controller or cashier in any protocol, contract or statutory register. Those offices are held by natural persons or registered traders." | чл. 19, 46б, 47а ЗУЕС | "A mandate cannot be assigned to a non-human actor; the agent has no role in the permission matrix, only a delegation from one." |
| PM-AI-002 | "Every AI-produced act with legal effect MUST be released by a named human holding the corresponding role, and the release MUST record actor, timestamp and the exact content approved." | чл. 19, 23, 38 ЗУЕС | "A notice cannot be posted, minutes published, fund money released or a чл. 410 packet exported without a human release record." |
| PM-AI-003 | "Every AI capability MUST be classified AUTONOMOUS, HUMAN_RELEASE or PROHIBITED, and the runtime MUST refuse any call outside the capability's class." | governance | "A capability registry is the enforcement point; adding a capability without a class fails the build." |
| PM-AI-004 | "The AI MUST NOT state a legal threshold, deadline, majority or penalty that does not resolve to a rule ID and its dated constant." | PM-SYS-001, PM-SYS-002 | "An answer containing an unsourced legal number is blocked before it reaches the user." |
| PM-AI-005 | "AI answers MUST be grounded only in that building's own records and the catalogue version in force, and MUST cite the source document or rule ID." | evidence, PM-SYS-010 | "With no grounding, the answer is \"that is not in this building's records\" — never a plausible reconstruction." |
| PM-AI-006 | "The AI MUST execute under the permissions of the requesting user, never those of the manager or the company." | чл. 7 ал. 4 ЗУЕС, GDPR art. 32 | "A resident asking about a neighbour's household gets a refusal and an audit entry, even though the agent could read it for the manager." |
| PM-AI-007 | "Every AI interaction MUST be logged as evidence: prompt, retrieved sources, model and catalogue versions, output, and the releasing human where one applied." | GDPR art. 5(2), ЗАНН defence | "Any AI-authored document reaching a resident is reconstructible years later." |
| PM-AI-008 | "The AI MUST NOT post a financial entry, move money or alter an issued charge. It MAY only propose a draft posting for human release." | чл. 50 ЗУЕС, PM-FUND-007, PM-FEE-015 | "The agent has no write credential on any ledger or payment rail." |
| PM-AI-009 | "Statutory deadlines MUST come from the deterministic temporal engine, never from model inference. The model MAY draft the content of a task, never compute its due date." | PM-SYS-002, PM-SYS-005 | "Disabling the model changes no due date anywhere in the system." |
| PM-AI-010 | "AI-drafted statutory documents MUST be produced in Bulgarian and MUST pass the document kind's mandatory-field validation before a human is offered the release." | чл. 13, 16, 57 ЗУЕС, PM-SYS-003 | "A draft protocol missing attendance percentages never reaches the release screen." |
| PM-AI-011 ⚠ | "Residents MUST be told they are interacting with an automated assistant and MUST have a route to the human manager." | EU AI Act art. 50 transparency | "Disclosure on first contact per session; a visible escalation control at all times." — `verified: false` |
| PM-AI-012 | "The AI MUST NOT decide, vote, exercise a majority, or represent an owner by proxy. It MAY compute and display a tally." | чл. 14, 17 ЗУЕС | "The agent cannot be registered as a proxy holder and cannot cast a ballot." |
| PM-AI-013 | "Personal data sent to an external model provider MUST be minimised and covered by a processing agreement; the system MUST support a no-external-processing mode per building." | GDPR art. 28, 44–49 | "A building can be switched to local-only inference without losing the deterministic features." |
| PM-AI-014 | "The system SHOULD measure each capability's draft-acceptance, correction and escalation rates, and SHOULD auto-demote a capability from AUTONOMOUS to HUMAN_RELEASE on regression." | product, safety | "A capability whose correction rate crosses the threshold is demoted automatically and the owner is notified." — scope `PMC` |
| PM-LAW-009 | "The agent MAY draft the amended rule text and the migration note; it MUST NOT approve them." | PM-AI-002, PM-AI-004 | "Draft arrives as an `action_proposal` with the source article quoted and cited." |

PM-AI-011 is the only unverified rule here, and it carries **no number** — what is unconfirmed is its source and the exact form of the disclosure. Nothing in this ADR is a legal threshold; the one product number (PM-AI-014's threshold) is configuration with no default (§2.8).

### Forces from the accepted ADRs

- **ADR-001** — legal numbers live only in `zues.law`, resolved on the legal date; every stored decision carries `basis`, `basis_hash`, `law_version`, `engine_version`.
- **ADR-002** (and its 2026-10-10 and 2026-12-22 amendments) — one policy module; roles are *derived*, never granted; a new access rule is a `Policy.MATRIX` line and a version bump. PM-AI-001's acceptance ("no role in the permission matrix, only a delegation from one") fits this exactly: the agent is not a principal.
- **ADR-003** — three deployables, fourteen modules, one Postgres with a schema per module; a module is reached only through its published `api` package (Spring Modulith + ArchUnit); cross-module reactions are outbox events. `agent` is one of the fourteen; DEVBRIEF gives it the capability registry, action proposals, grounding records and quality metrics, and the event `ProposalCreated`.
- **ADR-009** — prohibited capabilities are absent; the agent's database role writes `agent.proposal*` only; reads carry the requesting user's subject; a release is a named officer's act.

### What ADR-009's credential argument misses in a modulith

ADR-009 §2.2 was written for separate services. Under ADR-003 the `agent` module runs **in the same JVM** as `money` and `assembly`. A separate database role for `agent` stops `agent`'s *own* SQL from writing elsewhere — but if `agent` code could call `money`'s published write API in-process, that call would run on `money`'s connection and the role would not be consulted. In a modulith the credential holds only together with a **dependency rule**: `agent` may depend on other modules' published *read* interfaces and on nothing that writes. This ADR adds that rule (§2.2); it is the decision ADR-009 needs to be true here.

---

## 2 Decision

### 2.1 What the agent is

- **One module, `zues.app.agent`**, schema `agent`, deployed in **`api`** (a person asks; the answer or draft comes back in the request) and in **`worker`** (event-driven work — only the *marker* that a draft is due, §2.4). No fourth deployable; ADR-003 §5 already names `agent` as an extraction candidate if a contractual SLA ever demands it.
- **The agent is not a principal.** It has no `Role`, no line in `Policy.MATRIX`, no row in `identity_org`, no login. Every call it makes carries the **requesting person's subject** (PM-AI-006) and is recorded as *on behalf of* that person (PM-AI-001: "only a delegation from one"). It adds **no** `Policy.MATRIX` line; what it may read is exactly what the person may read under the actions that already exist.
- **Owned data:** `agent.capability_class_log` (the registry's version history), `agent.proposal`, `agent.interaction` (the evidence record), `agent.capability_metric`. All append-only (PM-SEC-004).

### 2.2 What it may read and through what — and what it may never call

- **Reads** go only through other modules' published `api` read interfaces, each taking a non-nullable `RequestingSubject` (ADR-009 §4.5 — the type makes a subject-less read impossible). The policy module decides each read; a refusal comes back as a refusal **and an audit entry** (PM-AI-006's acceptance). The agent never opens another module's schema.
- **Writes:** the agent's own `DataSource` connects as a dedicated role (`domuvai_agent`) with `INSERT` on `agent.*` and no other privilege on any schema (ADR-009 §4.1).
- **The dependency rule (new):** an ArchUnit rule allows `zues.app.agent..` to depend on an **allow-list of read interfaces** in other modules' `api` packages, and on nothing else of theirs. A write port, a command type or a repository of another module is unreachable from `agent` — the build fails. This is what makes PM-AI-008 ("no write credential on any ledger or payment rail") true inside one JVM.

### 2.3 Capability registry — the enforcement point (PM-AI-003)

- A capability is an entry of one Kotlin `enum class Capability(val cls: CapabilityClass, val rules: List<String>)`; `CapabilityClass` is `AUTONOMOUS | HUMAN_RELEASE | PROHIBITED`. The class is a constructor argument, so **an entry without a class does not compile** — that is "fails the build".
- One dispatcher runs every capability. It reads the class **as recorded in `agent.capability_class_log` for that entrance today** (it may only be *stricter* than the enum, §2.8) and refuses: `PROHIBITED` → refused always; `HUMAN_RELEASE` → may only produce a proposal, never an answer that is itself an act; `AUTONOMOUS` → may answer the requesting person directly, and only with something that has no legal effect.
- **PROHIBITED entries exist so they can be named and refused, and have no handler** (ADR-009 §2.1). The initial PROHIBITED list, each citing its rule: hold or be named to an office (PM-AI-001); release, approve or publish anything (PM-AI-002, PM-LAW-009); post, move money, alter a charge (PM-AI-008); compute a due date (PM-AI-009); vote, decide, hold a proxy (PM-AI-012).
- **Initial classes, proposed:** AUTONOMOUS — answer a grounded question to the person asking; explain a computed figure the engine produced; display a tally the `assembly` engine computed (PM-AI-012's "MAY"). HUMAN_RELEASE — draft a notice, minutes, a letter to a debtor, a draft posting (PM-AI-008's "MAY"), a compliance task's *text* (PM-AI-009's "MAY"), a rule-amendment draft and migration note (PM-LAW-009). Nothing that produces a document starts AUTONOMOUS. The owner confirms this list (§7.1).

### 2.4 How a draft becomes an act — never by the agent (PM-AI-002, PM-LAW-009)

1. The agent writes an `agent.proposal`: capability, entrance, target kind (e.g. `assembly.notice`), the **exact content**, its `content_hash`, the grounding (§2.6), and emits `ProposalCreated`.
2. The **owning module** offers the release through its *own existing* human-action endpoint, gated by its *own existing* `Policy.Action` (the chair publishes minutes as the chair always would). It reads the proposal through `agent`'s published read API.
3. Before the release is offered, the owning module runs the **document kind's mandatory-field validation** (PM-AI-010); the validator belongs to the module that owns the document kind, not to the agent. A draft that fails never reaches the release screen.
4. The release record is the owning module's: **actor, timestamp (instant), the role held at that moment (derived, ADR-002), `proposal_id`, and the `content_hash` approved**. If the human edits the draft, the released content and its hash are the edited ones, and the difference is the correction signal for §2.8. The owning module's constraint refuses an act of a kind marked agent-originated that has no release row (ADR-009 §4.4).
5. The agent never learns of the release except by the outbox event the owning module emits; it records the outcome in its metrics.
6. **Background work** (the `worker` reacting to an event, e.g. a vote closing or the law watcher seeing a ДВ change) has no requesting person. It does **not** call the model: it writes a *draft-due marker* addressed to the derived role that would release it. The model runs when a holder of that role opens the marker — under **that person's** subject. No draft is ever composed under a firm's or a system's authority (PM-AI-006). For PM-LAW-009 the release path is PM-LAW-006's approval row, with the ДВ issue and article.

### 2.5 Numbers and dates never come from the model (PM-AI-004, PM-AI-009)

- The model is given legal values as **references**, not digits: the prompt carries `{{rule:PM-GA-013}}`-style slots; the renderer fills each from `zues.law` for the legal date of the question (PM-SYS-002) and appends the rule ID as a citation.
- An **output guard** runs on every answer and draft before it leaves the module: any numeral that is not inside a rendered slot, a figure fetched from the entrance's records (an amount, a percentage of ideal parts, a date already stored), or a citation, blocks the output. Blocked output is logged (§2.7) and the person gets the not-in-records answer. Strictest reading: a number the guard cannot trace is treated as legal.
- **Due dates** are computed only by the compliance/law engine through PM-SYS-004/005's one utility; the agent drafts the task's text and passes the engine's date through unchanged. With the model port switched off, every due date in the system is identical — that is PM-AI-009's acceptance and a test.

### 2.6 Grounding (PM-AI-005, PM-SYS-010)

Retrieval reads only the requesting person's entrance's records through the read interfaces of §2.2, plus the catalogue version in force. Each answer cites the source record IDs or rule IDs it used. **No retrieved source, no answer:** the reply is the fixed Bulgarian sentence for "that is not in this building's records", never a reconstruction. No general web or model knowledge is a source.

### 2.7 Evidence of every interaction (PM-AI-007, ADR-001 amendment)

`agent.interaction` is append-only and holds, per call: requesting subject and entrance; capability and its class at that moment; the prompt as sent (after minimisation, §2.9) and its hash; the retrieved source IDs; the model provider, model ID and version; `law_version` (catalogue version) and `engine_version`; the output and its hash; the guard's verdict; and, once released, the link to the owning module's release record. A proposal carries `basis` (the grounding list), `basis_hash`, `law_version` and `engine_version`, like every other stored decision. **`ProposalCreated` today lacks `engine_version` and `basis_hash`**; the first agent slice adds them through the event-schema generator. How long `agent.interaction` is kept is configuration with **no default**, set only after counsel answers (§7.2) — `TODO(legal): PM-AI-007`.

### 2.8 Measurement and demotion (PM-AI-014 — `PMC`)

Per capability and entrance: draft-acceptance (released unchanged), correction (released edited — content hash differs) and escalation (the person used the route to the human) rates, from outbox events. Demotion is **one way and automatic**: past the configured threshold an AUTONOMOUS capability is recorded as HUMAN_RELEASE in `agent.capability_class_log` and the owner is notified. Promotion back is a code change, reviewed (ADR-009 §4: the friction is the control). The threshold and window are product configuration, not law — and still not invented here: they have **no default**, and **no capability may run AUTONOMOUS in an entrance until they are set** (§7.1). The mechanism runs in both modes; the rule's scope is `PMC`, so in `SELF_MANAGED` it is on but not required.

### 2.9 Personal data and the model (PM-AI-013, GDPR)

- One **`ModelPort`**; providers are adapters behind it. Each entrance has a processing mode, dated: `EXTERNAL_EU` (an external provider under a processing agreement, EU-resident processing), `LOCAL_ONLY` (a self-hosted model on our infrastructure), `OFF`. The default for a new entrance is **`OFF`** until the owner (or firm, as controller/processor per PM-SEC-006) records an agreement.
- **Minimisation before the port:** names, ЕГН, IBANs, phone numbers and addresses are replaced by stable per-interaction tokens; only the fields the capability needs are sent; tokens are re-filled locally in the output. The evidence log stores the minimised prompt and the token map's hash, not a second copy of the data.
- **The deterministic features never depend on the port.** Charges, deadlines, tallies, registers and every screen except the assistant work identically in all three modes — PM-AI-013's acceptance and a test.
- **Provider not chosen here** (§6). The options to weigh in the provider slice: a frontier model through an EU-region cloud endpoint with an EU data-residency commitment; an EU-headquartered provider; a self-hosted open-weights model (required anyway for `LOCAL_ONLY`).

### 2.10 Residents are told, and can always reach a person (PM-AI-011 ⚠)

The assistant surface shows a disclosure on the first contact of each session and an escalation control on every screen; escalation creates a task for the entrance's manager (the derived holder) and is counted in §2.8. The wording is Bulgarian and lives as content, not code. Because the rule is unverified (its source and the required form), the mechanism is built to the strictest reading and carries `TODO(legal): PM-AI-011` until counsel confirms (§7.2).

### 2.11 Failure modes

| Failure | Behaviour |
|---|---|
| Provider down, slow, or mode `OFF` | The assistant says it is unavailable and shows the route to the manager; nothing else in the system changes |
| Model emits an untraceable number or an uncited claim | The guard blocks it (§2.5, §2.6); logged; not-in-records answer |
| Prompt injection inside a resident's uploaded text | The agent has no write path to reach (§2.2); the worst outcome is a bad draft, which meets validation and a named human at release |
| A read the person may not make | Policy refuses; refusal and audit entry (PM-AI-006) |
| Model version changes | Recorded per interaction; metrics restart per version, so a regression is visible and demotes (§2.8) |
| Cost runaway | A per-entrance call budget in configuration; past it, the unavailable answer |

### 2.12 What does not change

ADR-009 stays as written. No `Policy.MATRIX` line is added by this ADR. No legal number moves out of `zues.law`. No other module gains a dependency on `agent` beyond reading a proposal through its published API at release time.

---

## 3 Options considered

| Option | Complexity | Fixes "a draft can never become an act without a named human, and the agent can never write outside its schema" | Verdict |
|---|---|---|---|
| A · Agent as a service principal with its own role in `Policy.MATRIX`, scoped down | Low | No — a principal that reads for many people is exactly the "manager's permissions" PM-AI-006 forbids, and a role in the matrix contradicts PM-AI-001's acceptance | Rejected |
| B · Agent releases through owning modules' write APIs after an in-app "approve" click it records itself | Medium | No — the release record would be the agent's, and an in-process write API reachable from `agent` makes ADR-009's credential moot | Rejected |
| C · Separate `agent` deployable with its own credentials | High | Yes, by process isolation | Rejected for now — ADR-003 forbids a fourth deployable without a measured trigger; C is what §5 of ADR-003 extracts to if one appears |
| D · In-modulith module, read-only dependency allow-list + own DB role, proposals released by the owning module's existing action ✅ | Medium | Yes — the agent cannot reach a write path (build), cannot write elsewhere (database), and the release is the owning module's record under its own policy | **Chosen** |
| E · Let the model compute dates/thresholds and check them afterwards | Low | No — PM-AI-009's acceptance (disabling the model changes no date) cannot hold | Rejected |

The distinction between **B and D** is the whole decision: in D the agent can only *hand over* content; the act is performed and recorded by the module that owns it, by a person that module's policy recognises.

---

## 4 Consequences

**Good**

- Every limit in ADR-009 holds inside one JVM, by build rule and database role, with no runtime guard on the critical path.
- The agent needs no new access rule: it can never see more than the person asking, because it *is* the person asking.
- Owning modules keep sole authority over their documents and acts; their validation, release and audit are reused, not duplicated.
- Disabling the model, or a whole entrance going `OFF`, is a non-event for every deterministic feature.

**Bad, and accepted**

- Each owning module must accept a `proposal_id` on its release endpoint and run its document-kind validator — work in `assembly`, `money`, `compliance` and `law` lanes, one slice each, scheduled by those lanes.
- Background drafts wait for a person to open them (§2.4.6): slower than pre-composing, and the only shape that keeps PM-AI-006.
- The output guard will block some correct answers that contain an untraced number; we accept false blocks over a single invented threshold.
- `OFF` by default means no entrance has an assistant until a processing agreement is recorded.

**How it is enforced — one test per rule, named by ID**

| Rule | Mechanism | Test that proves it |
|---|---|---|
| PM-AI-001 | Agent not a principal; mandates and registers accept only a person or trader | `` `PM-AI-001 a mandate cannot be assigned to the agent and the matrix has no agent role` `` |
| PM-AI-002 | Release is the owning module's record with actor, instant, role, content hash; constraint on agent-originated acts | `` `PM-AI-002 an agent draft cannot be published without a human release record` `` (one per document kind as each lane wires it) |
| PM-AI-003 | Class as a constructor argument; one dispatcher; prohibited entries have no handler | `` `PM-AI-003 every capability has a class and prohibited ones have no handler` `` + `` `PM-AI-003 a call outside its class is refused` `` |
| PM-AI-004 | `zues.law` slots + output guard | `` `PM-AI-004 an answer with an unsourced legal number is blocked` `` (mutation-checked with `tools/mutate.py`) |
| PM-AI-005 | Retrieval only from the entrance; no source, no answer | `` `PM-AI-005 with no grounding the answer is not in this building's records` `` |
| PM-AI-006 | Non-nullable `RequestingSubject`; policy per read | `` `PM-AI-006 a resident asking about a neighbour's household is refused and audited` `` |
| PM-AI-007 | `agent.interaction`, append-only | `` `PM-AI-007 a released draft is reconstructible from the evidence record` `` |
| PM-AI-008 | ArchUnit read-only allow-list + `domuvai_agent` role | `` `PM-AI-008 the agent module reaches no write port and its role writes only agent` `` (IT) |
| PM-AI-009 | Engine-only dates | `` `PM-AI-009 disabling the model changes no due date` `` |
| PM-AI-010 | Owning module's validator before release | `` `PM-AI-010 a draft protocol missing attendance percentages never reaches release` `` (in `assembly`) |
| PM-AI-011 ⚠ | Disclosure per session + escalation control | `` `PM-AI-011 disclosure on first contact and escalation always visible` `` (`web`) |
| PM-AI-012 | No vote/proxy capability; proxy holder must be a party | `` `PM-AI-012 the agent cannot hold a proxy or cast a ballot` `` |
| PM-AI-013 | Per-entrance mode, minimisation, deterministic independence | `` `PM-AI-013 an entrance switched to local-only keeps every deterministic feature` `` |
| PM-AI-014 | Metrics + one-way demotion | `` `PM-AI-014 a capability past the correction threshold is demoted and the owner notified` `` |
| PM-LAW-009 | Rule-amendment draft is HUMAN_RELEASE via PM-LAW-006 | `` `PM-LAW-009 an amended-rule draft arrives as a proposal citing its article and cannot be approved by the agent` `` |

Plus the ADR-009 §4 tests, unchanged. A guard added here is broken on purpose once (`tools/mutate.py`) before it counts.

---

## 5 What would reverse this

- A measured trigger from ADR-003 §5 for `agent` (a contractual SLA, a scaling profile) → option C, extracting the module unchanged.
- The ArchUnit allow-list proving unworkable — more than a handful of read interfaces needing exceptions in a quarter — would reopen how reads reach other modules (e.g. a dedicated read-model), not the read-only boundary.
- Counsel answering that the minimised projection is still personal data requiring a transfer basis no EU-region provider meets → `LOCAL_ONLY` becomes the only external-free mode and `EXTERNAL_EU` is removed.

---

## 6 Deferred

- **The model provider and model** — a separate slice after counsel's §7.2 answers, choosing among §2.9's options; it decides the processing agreement and EU residency evidence.
- **Retrieval technique** (keyword vs embeddings, where an index lives) — the first grounded-answer slice; an embedding index is `agent`-owned data under the same mode switch.
- **Which document kinds come first** and their validators — each owning lane.
- **The resident surface's UI** — `web` lane, after ADR-011's auth slice.
- **Promotion of a capability to AUTONOMOUS** beyond §2.3's list — argued per capability (ADR-009 §5).

---

## 7 Open questions

### 7.1 For the owner

1. Accept option D?
2. Confirm §2.3's initial classes — in particular that answering a resident's question is AUTONOMOUS and every document draft is HUMAN_RELEASE.
3. The PM-AI-014 demotion threshold and window (product numbers, not law): what are they? Until set, nothing runs AUTONOMOUS.
4. Default processing mode `OFF` for a new entrance — acceptable, or should `SELF_MANAGED` default differently?
5. The per-entrance call budget (§2.11) — a number, or a firm-level setting?

### 7.2 For counsel

1. PM-AI-011 ⚠: does EU AI Act art. 50 apply to this assistant, from when, and what form must the disclosure take (wording, timing — per session or per conversation)?
2. PM-AI-013: is the minimised, tokenised projection still personal data for art. 44–49 purposes; which transfer basis and which processing-agreement terms are required for an EU-region endpoint of a non-EU provider?
3. PM-AI-007: how long must `agent.interaction` be kept for a ЗАНН defence, and how does that reconcile with GDPR storage limitation and erasure requests (PM-SEC-007) — erase, or keep as legal-claim evidence?
4. Who is controller and who processor for the agent's processing in `PROFESSIONAL` mode (PM-SEC-006): the condominium, the firm, or us?
