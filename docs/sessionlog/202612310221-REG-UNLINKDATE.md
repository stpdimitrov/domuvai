## REG-UNLINKDATE · 2026-12-31 · a former resident's contacts are cleared with the household link, and the undatable ones are counted
**Did** — No new storage. A party's contacts are dated by the household rows that name it, and the pass clears them before it removes the last such link, both on the same window (`BOOK_RETENTION_HOUSEHOLD_MONTHS`). `RetentionApplied` gains `contactsUndatable`: parties holding a phone or e-mail, with no other capacity in the entrance and no household row naming them. `contactHolders` now counts only a phone or e-mail, not a document holding other keys.
**Rules covered** — PM-BOOK-010
**Tests added** — `BookRetentionTest`: `PM-BOOK-010 one pass removes the household link and clears the contacts it dated` · `PM-BOOK-010 with two ended stays the contacts wait for the later one, which still names the party` · `PM-BOOK-010 contacts that no household row names are counted and kept`. `BookRetentionOccupantsIT` (Docker, so CI only): `PM-BOOK-010 one pass unlinks and clears, and only a phone or e-mail no row names counts as undatable`.
**Decisions** — the first design, a `party_link_end` table holding party and end day, was dropped after review of PR 1492: a permanent copy re-identifies the resident the pass anonymises.
**Open** — (1) An undatable contact is kept; the count may include parties who were never residents. Besides those unlinked before PR 1486, it includes anyone whose contacts were entered after the unlink. (2) A contacts window longer than the household one would orphan contacts; a test holds the two to one constant. (3) The console does not show the count (WEB-166).
**Read first next time** — `app/src/main/kotlin/zues/app/registry/BookRetention.kt`
**Successor** — none: see the PR
**Cost** — see the PR · claude-sonnet-5-6
