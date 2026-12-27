## CMP-DEMOTE-NOTICE · 2026-12-27 · the entrance's holder is notified of a capability demotion
**Did** — compliance consumes the agent's `CapabilityDemoted` into `compliance.demotion_notice` (one per class-log row and entrance, append-only, no due date); `GET …/notices` and `POST …/notices/{id}/seen` for whoever may read the entrance's escalations (`READ_ESCALATIONS`, no new matrix line). The agent's log-only `DemotionNotifications` listener is removed, replaced by this one.
**Rules covered** — PM-AI-014
**Tests added** — `PM-AI-014 a demotion notifies the entrance's holder once` · `PM-AI-014 a replayed event raises no second notice` · `PM-AI-014 a demotion notice is not an overdue legal obligation` · `PM-AI-014 another entrance cannot read the notice` (`DemotionNoticeIT`, run on local Postgres)
**Decisions** — none. ProcessingModeTest's PM-AI-013 guard (no class outside `agent` depends on it) now excepts exactly `CapabilityDemoted`, whose `capability` and `cls` became strings so that it names no other agent type.
**Open** — "owner" in PM-AI-014 is read as the entrance's holder (manager, board, or delegated firm staff), as recommended; Stoyan may widen it. Demotions consumed by the removed log-only listener get no notice; there is no production environment yet, so no backfill is needed. The web screen follows as the next web slice. No email or SMS delivery.
**Read first next time** — `app/src/main/kotlin/zues/app/compliance/DemotionNotices.kt`
**Successor** — see the PR
**Cost** — subagent session · Sonnet
