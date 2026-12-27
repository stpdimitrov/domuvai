## MON-HANDOVER-SEAL · 2026-12-27 · the handover statement keeps the holder's name sealed
**Did** — a new `money.fund_handover_statement.basis` carries `holderNameSealed` (the name through `FieldCipher`, the field `money.fund_account.holder_name`) instead of `holderName`; `basis_hash` covers what is stored; a read opens the name, so `statement.holderName` in the API is unchanged. The `basis` text returned to a keeper now shows the sealed value. No migration, no contract change.
**Rules covered** — PM-SEC-010, PM-SEC-005 (the statement is PM-FUND-010's)
**Tests added** — `PM-SEC-010 a new handover statement stores no plaintext holder name`, `PM-SEC-010 the handover statement still reads the holder's name` (FundPersistenceIT), `PM-FUND-010 a statement issued before the name was sealed is read back from its own bytes`, and refusals of an altered sealed name and of both name keys (FundHandoverTest)
**Decisions** — ADR-017 §2.3; owner 2026-12-27, "Continue as recommended"
**Open** — #1352 (names in JSON archives). Statements issued before this keep `holderName` in plaintext: they are append-only and hashed (PM-SEC-004), so crypto-shredding cannot reach that copy, and they are not rewritten. Separately, the evidence lane's handover pack stores `fund.json`, with the holder's name, inside an insert-only archive (`evidence.handover_pack`) — not touched here, needs its own decision. FundPersistenceIT, FundHolderSealingIT, BasisAsStoredIT and LawVersionIT ran on a local TLS Postgres 16 from a throwaway copy.
**Read first next time** — ADR-017 §2.3, `app/src/main/kotlin/zues/app/money/FundHandover.kt`
**Successor** — see the PR
**Cost** — not measured (subagent) · claude-sonnet-5-6
