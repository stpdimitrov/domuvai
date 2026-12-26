# ADR-014 — The client stays thin at 10,000 users; offline is a pending-write queue, never a local copy of the record

| | |
|---|---|
| **Status** | Accepted 2026-12-26 — owner, decision card "Accept ADR-014: the web app stays thin, offline is only a send queue?" → "Accept it". Mobile is paused by the owner (2026-12-26 21:35); native or not is the owner's later decision |
| **Date** | 2026-12-05 |
| **Deciders** | Stoyan Dimitrov |
| **Supersedes** | — (confirms ADR-010 §7 "Option 1" and ADR-011 §2 at a stated scale; narrows the "offline queue" box in `ARCHDETAIL.md` §1) |
| **Blocks** | Any `web` slice that adds a service worker, IndexedDB, or client-side sync |

## 1 Context

The question: at **10,000 users**, should the `web` PWA be a **thin REST client** (server renders and decides, browser displays) or a **thick offline client** (a local replica of the entrance's data, domain logic on the device, sync on reconnect)?

**Load does not decide it.** A Bulgarian entrance has tens of units, so 10,000 users is a few hundred entrances. The heaviest realistic burst is a monthly charge run, when residents open their bill. Even if a third of all users open it within two hours, at about five calls each, that is 10,000 × 0.33 × 5 / 7,200 s ≈ **2–3 requests a second**. A live in-person assembly is tens of voters on one entrance. One `api` instance and one Postgres (ADR-003) carry this with two orders of magnitude to spare. A thick client's usual argument, offloading the server, buys nothing here.

**Correctness and law decide it.** The forces:

- **The record is the server's.** Votes, decisions, money postings and personal-data access are append-only and audited (PM-VOTE-014, PM-SEC-004, PM-BOOK-007). An offline replica that is edited and then merged is a second writer to an append-only record. Conflict resolution on a ledger or a tally is the exact defect the database constraints of `ARCHDETAIL.md` §5 exist to make impossible.
- **The kernel is single-sourced in Kotlin.** ADR-010 §7 chose "Option 1": the binding tally, deadlines and charges are computed once, server-side; the client never decides a legal outcome. ADR-011 §2.2: no domain logic in the browser. A thick client re-opens the S-12 mistake: the domain duplicated in TypeScript.
- **Legal date is the server's.** Constants apply on the legal date (PM-SYS-002); dates are Europe/Sofia (PM-SYS-004). A device clock that was offline for a day is not evidence of when a vote was cast or a payment was made.
- **The device may hold almost nothing.** Owners'-book personal data must not persist on a device beyond the session; only the viewer's own data may be cached (PM-SEC-012). A manager's offline replica of the entrance is therefore not allowed, which is the one audience a thick client would serve.
- **Offline writes are already specified.** A queued action carries an idempotency key and is never shown as done until the server confirms (PM-SYS-014). That is a queue, not a replica.
- **Operating reality.** Three full-stack developers on Claude Code (WF-01). Sync engines, migration of on-device schemas, and "which version of the app wrote this" support cases are a permanent tax on a team this size.

## 2 Decision

**Build the thin client.** The `web` app is server-rendered Next.js over the `api` (ADR-011); the browser renders server-computed values and decides nothing.

Offline is allowed in exactly two narrow forms, both already required by the rules:

1. **Read cache of the viewer's own data** (PM-SEC-012): their bill, their unit, their own votes, stamped "as of `<server time>`", read-only. Never the owners' book, never another party's data, cleared at sign-out.
2. **A pending-write queue** (PM-SYS-014): each queued action carries its `Idempotency-Key`, shows as *изпраща се*, and becomes real only on the server's confirmation. The legal timestamp is the server's receipt. A queued vote is not a cast vote.

**What does not change:** no domain computation in the browser (no `tally()`, `quorum()`, deadline or charge maths), no client-side merge of records, no local database of the entrance. The live assembly meter stays online-only (ADR-010 §7).

## 3 Options considered

| Option | Complexity | Fits the law-as-record model | Verdict |
|---|---|---|---|
| A · Thick offline client (local replica + sync + client-side domain) | High: sync engine, conflict rules, on-device migrations, duplicated kernel | No. A second writer to append-only records; device clock as legal time; book data on devices (PM-SEC-012) | Rejected |
| B · Pure thin client, no offline at all | Lowest | Yes | Rejected: breaks PM-SYS-014 and the 3G target in `DEVBRIEF.md` (a resident in a stairwell loses their action) |
| C · Thin client + own-data read cache + idempotent pending-write queue ✅ | Low: a service worker and an outbox keyed by `Idempotency-Key` | Yes. The server stays the only writer and the only clock | **Chosen** |

The line between C and A is the whole decision: **C queues intents for the server to judge; A judges them on the device.** Everything a court may later read is judged once, on the server.

## 4 Consequences

**Good.** One kernel, one clock, one writer. Scaling to 10,000 users is a server question with an obvious answer (more `api` replicas behind the same Postgres) and no client release. A rule change ships with the server, not with an app-store-style rollout of stale clients. Nothing on a lost phone exposes another owner.

**Bad, and accepted.** A resident with no signal sees a stale bill and cannot see a live tally. A manager cannot work the book offline. An in-person assembly in a basement with no coverage records votes as pending until someone reaches signal (ADR-010 §7 already accepts this).

**How it is enforced.** Today, by review only, which is a comment. The first `web` slice that adds offline support should add a `web` CI check that fails on: imports of the kernel's tally or deadline logic into `web/`, any IndexedDB or cache store holding a type from the book API, and any queued write without an `Idempotency-Key`. Until that check exists, this ADR is the guard.

## 5 What would reverse this

- A pilot firm's in-person assemblies fail to reach the server in **1 in 5 or more** sessions, measured from queued-vote telemetry. Then promote the pure `tally()`/`quorum()` to the client per ADR-010 §7 Option 2 or 3. That is a bounded change and still not a thick client.
- A product requirement that a manager must **edit** the record with no connectivity. This needs counsel on PM-SEC-012 before any code.

Neither trigger is user count. At 100,000 users the answer is still thin; only the server sizing changes.

## 6 Deferred

- The service-worker and cache-eviction mechanics: the first `web` offline slice.
- `ARCHDETAIL.md` §1 still draws thirteen deployables with a separate `gateway` and `bff` service. ADR-003 replaced that with three deployables and ADR-011 put the BFF inside `web`. The drawing should be regenerated or marked historical in a separate change.
