## REG-UNLINKDATE · 2026-12-31 · a former resident unlinked by a pass still has their contacts cleared on time
**Did** — When a retention pass unlinks a household row it now records party, last day (the later of `validTo` and `endRecordedOn`) and day of the pass in `registry.party_link_end`: append-only, under the registry's forced entrance policy, listed in the processing register with the occupants. The contacts check dates a party from its household links and from these records. `RetentionApplied` gains `contactsKeptNoDatableLink`: parties holding contacts, held in no other capacity, with neither a household link nor a record. They are counted and kept.
**Rules covered** — PM-BOOK-010
**Tests added** — `BookRetentionTest`: `PM-BOOK-010 a party unlinked in an earlier pass has contacts cleared once past the window` · `PM-BOOK-010 contacts with no datable link are counted and kept, and a current link outweighs a recorded end`. `BookRetentionOccupantsIT` (Docker, so CI only): `PM-BOOK-010 a party unlinked by one pass has contacts entered since cleared by the next`. It ran, with `RegistryIsolationIT`, `BookRetentionPersistenceIT` and `ProcessingRegisterTest`, against a throwaway local Postgres 16 through an uncommitted harness, all green.
**Decisions** — none; no new number, the window stays `BOOK_RETENTION_HOUSEHOLD_MONTHS`.
**Open** — (1) Rows unlinked before this release have no recorded end; their parties' contacts stay kept. The count also includes parties that were never residents, because nothing tells the two apart. (2) The console does not show the new count (WEB-166).
**Read first next time** — `app/src/main/kotlin/zues/app/registry/BookRetention.kt`
**Successor** — none: see the PR
**Cost** — see the PR · claude-sonnet-5-6
