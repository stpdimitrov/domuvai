# ADR-015 — Qualified signatures go through Evrotrust, hash-only, behind one provider-neutral signing port

| | |
|---|---|
| **Status** | **Accepted** · 2026-12-09 — the owner chose the recommended option on [#57](https://github.com/stpdimitrov/domuvai/issues/57): Stoyan, 2026-12-09, project chat: "For #57 use recomended option" (the recommendation was Evrotrust, hash-only) |
| **Date** | 2026-12-09 |
| **Deciders** | Stoyan Dimitrov (owner) |
| **Supersedes** | The open item "QES provider — Evrotrust or B-Trust" in `docs/INDEX.md` (Blocked on answers), for the fund handover statement |
| **Blocks** | The signing slice of #57: both parties' signatures on the fund handover statement (PM-FUND-010). Its **live** use also waits on the commercial contract and a sandbox key (§6) |

---

## 1 Context

**The rule.** PM-FUND-010 (MUST, чл. 23 ЗУЕС, PMC): "The fund MUST follow the building on a change of manager or management company; termination MUST produce a reconciled balance statement." Its acceptance: "Offboarding generates a fund handover statement signed by both parties."

**What is built.** S-G1-02d (#55, PR #56) issues the statement and stores it as issued, with `basis` (canonical JSON) and `basis_hash` (`money.fund_handover_statement`; `HandoverStatementView` in `app/src/main/kotlin/zues/app/money/FundHandover.kt`). Anyone can check `sha256(basis) == basisHash`. Nothing signs it — the signing half of the acceptance is open (#57).

**What signing must give.** The outgoing and the incoming party each put a qualified electronic signature (QES) on the same statement, so either can later prove what was handed over. The statement is fixed by its `basis_hash` (ADR-001 amendment: every stored decision carries `basis` and `basis_hash`), so signing the hash binds the signature to exactly that statement.

**Forces from decisions already made.**
- ADR-009 — the agent holds no write credential. The provider's vendor key is the platform's server configuration, never something an agent or a client holds.
- ADR-005 — the entrance is the isolation unit. A signature belongs to the entrance's statement; nothing about it is keyed by firm.
- PM-SEC-004 — the audit trail for decisions and money is append-only. A recorded signature is never edited or deleted.

**The research.** The coordinator's comparison on #57 (2026-10-27), from public sources:

| | Evrotrust | B-Trust (BORICA) |
|---|---|---|
| Status | Qualified trust service provider on Bulgaria's trusted list | Qualified provider; remote signing platform under eIDAS (as amended 2024/1183) |
| Hash-only signing | Yes — partners send only the document hash | Signs what the relying party sends; hash signing not confirmed from public docs |
| Signer's side | Mobile app; remote identification with document check and liveness | B-Trust Mobile; remote identification service |
| Integration | API + white-label SDK (web, Android, iOS) | REST Signing API; mutual SSL with a B-Trust-issued client certificate; asynchronous request then poll |
| Unknown | Pricing, sandbox access | Pricing; public PDFs dated 2021–2022 |

Its recommendation: **Evrotrust** — hash-only signing fits how the statement is stored (`basis` + `basis_hash`), and a signer needs only a phone app with remote identification. The table is the research of record; it is not restated here, and it is not re-verified by this ADR.

**Operating reality.** No commercial contract and no sandbox key exist yet. Only the owner can arrange them.

## 2 Decision

1. **The provider is Evrotrust.** The platform's qualified signatures go through Evrotrust.
2. **Hash-only.** The platform sends the provider the statement's `basis_hash` and nothing else. The document — `basis`, the parties, the amounts — never leaves our system.
3. **Both parties sign the same hash.** The outgoing and the incoming party named on the statement each sign its `basis_hash`, separately. The statement is signed when both signatures are recorded; until then it is issued and unsigned, as today.
4. **One provider-neutral signing port.** Domain code asks a port to have a named person sign a hash and gets back a signature record; it never calls Evrotrust, names it, or sees its wire format. One adapter implements the port for Evrotrust. Replacing the provider (B-Trust or another qualified trust service provider) is a new adapter and a configuration change — no domain change, no change to a stored signature.
5. **What a signature record keeps.** The signed `basis_hash`, the signer and the side they signed for, the provider, the provider's own signature artefact exactly as returned, and when it was signed. It is append-only (PM-SEC-004): a refused or withdrawn signing is a new record, never an edit.
6. **The vendor key is server configuration.** It lives in the `api`'s environment like the other `DOMUVAI_*` settings, never in the repo, never in a client, never with the agent (ADR-009). With no key configured the port answers that signing is unavailable; it never pretends a statement is signed.

**What does not change.** How the statement is issued and hashed (S-G1-02d). The statement itself — a signature is recorded beside it, never written into its `basis`, so its `basis_hash` stays what was signed. No money moves (ADR-007 is untouched).

## 3 Options considered

| Option | Complexity | Keeps the document in our system | Verdict |
|---|---|---|---|
| A · Evrotrust, hash-only, behind a port ✅ | Medium — one adapter; the signer installs a phone app | Yes — only the hash is sent | **Chosen** (owner, 2026-12-09, #57) |
| B · B-Trust (BORICA) behind the same port | Medium–high — mutual SSL with a provider-issued client certificate, asynchronous request and poll | Not confirmed — hash signing is not in its public docs | Rejected — the hash-only property, which the design rests on, is unconfirmed; kept reachable as an adapter |
| C · Evrotrust called directly from the money module, no port | Low at first | Yes | Rejected — the provider's wire format leaks into domain code, and changing provider becomes a domain change |
| D · No QES — a handwritten-signed printout, scanned | Low | Yes | Rejected — leaves the acceptance's "signed by both parties" to paper outside the record; stays the fallback a person can always use |

The distinction between A and B is the hash: with Evrotrust the platform can sign a statement without sending its content to anyone, which is exactly what `basis_hash` was stored for. The distinction between A and C is the port: the provider is a commercial choice the owner may revisit, and the stored signatures must outlive it.

## 4 Consequences

**Good.**
- PM-FUND-010's acceptance can be met in full: a statement signed by both parties, provable from the record.
- The statement's content stays inside the platform; the provider sees a hash.
- The provider is replaceable without touching domain code or past signatures.

**Bad, and accepted.**
- A signer needs an Evrotrust identity and its phone app. A party who will not install it signs on paper (option D), recorded as such.
- A commercial dependency on one provider, with pricing still unknown.
- The research is from public sources; the sandbox may show a difference (§5).

**How it is enforced.**
- Module boundaries (ADR-003, Spring Modulith + ArchUnit) keep the adapter behind the port: domain modules import the port's published API only.
- The signing slice's tests run against a fake adapter; no test needs the provider.
- The append-only rule on signature records is the same audit discipline as PM-SEC-004, held by the slice's tests and, when built, RLS.

## 5 What would reverse this

- Evrotrust's sandbox or contract shows it **cannot** sign a bare hash for us, or will not on commercial terms the owner accepts — then B-Trust is re-assessed (hash signing confirmed from its sandbox, not its brochures) and the decision is amended.
- Evrotrust leaves Bulgaria's trusted list of qualified trust service providers.

Either is a new adapter behind the same port, recorded as an amendment to this ADR.

## 6 Deferred

- **The commercial contract and a sandbox key** — the owner's to arrange. Until then the port runs only against a fake adapter; no statement is signed for real.
- **The signature format and how it is validated** (what the provider returns, and how a stored signature is checked later) — settled by the signing slice from the sandbox, not guessed here.
- **The module that holds the port** — proposed as `evidence` (proof; #57 calls it the evidence lane), confirmed in the signing slice's contract.
- **Absentee ballots** (PM-GA-018, "signed with a qualified electronic signature") — the same port can serve them; whether a ballot is signed as a hash is that slice's question.
- **The handover act** (PM-GOV-018) and the handover pack (PM-PMC-010) — take the signed statement; their own slices.
