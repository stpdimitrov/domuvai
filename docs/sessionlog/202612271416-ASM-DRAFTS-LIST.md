## ASM-DRAFTS-LIST · 2026-12-27 · list an assembly's agent-drafted notices and their releases
**Did** — `GET …/assemblies/{assemblyId}/notice-drafts`: newest first, each draft's proposedAt, validation result (and what it lacks, against the assembly as it stands) and release (id, who, when, office, content hash). Same gate as the single draft's read; readable after posting too. `agent` answers `NoticeDrafts.citing` from a new `Proposals.citing` (lane:agent).
**Rules covered** — PM-AI-002, PM-AI-010
**Tests added** — `NoticeReleaseTest`: `PM-AI-002 the drafts are listed with each release's actor, time and content hash`, `PM-AI-010 a draft that failed validation is listed as not releasable`, `another entrance cannot list them`; `AgentProposalIT`: `PM-AI-002 the notice drafts citing a record are listed in the asker's one entrance only`; one assertion in `NoticeReleasePersistenceIT`. Both ITs run on a local Postgres 16.
**Decisions** — none
**Open** — a stored proposal names no assembly. A draft belongs to an assembly when its grounding sources cite the assembly's id (or it was released for it), so the DRAFT_NOTICE handler, not built yet, must cite that id.
**Read first next time** — `NoticeRelease.kt`, ADR-016 §2.4
**Successor** — see the PR
**Cost** — not measured (subagent) · Sonnet
