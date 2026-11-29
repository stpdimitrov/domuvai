#!/usr/bin/env python3
"""T-08 — the cost policy for every session, not only at a claim. Called by size-gate.sh with the hook's stdin JSON.

  prompt  UserPromptSubmit: above SOFT_TOKENS one line of context (the size, and that a fresh session is cheaper);
          above HARD_TOKENS the prompt is refused (exit 2) with the fresh-session boot prompt. A prompt starting with
          OVERRIDE lets that one turn pass — its outward acts too. Counts the turn.
  act     PreToolUse: `git push`, `gh pr create`, `gh pr merge` and session starts are refused above HARD_TOKENS, so an
          oversized session can neither deliver nor spawn — unless this turn was overridden.
  stop    Stop: records the context size in <state>/<session_id>.json and ends the override. Never fails.

State: <state>/<session_id>.json, JSON {transcript, tokens, turns, override, updated}; <state> is .claude/state
(gitignored). tools/cost.py prints it. The measure and the limits live here only; claim_gate.py imports them.
"""
import json
import os
import re
import sys
import time
from pathlib import Path

# T-13: the measure is the context the last API call sent, not the transcript's bytes — half a transcript and more is
# records no call re-sends (request shapes, prompt snapshots, plugin hooks' command text), and that part grows with every
# plugin. The limits are T-08's policy on the same sessions (to 2026-10-31, T-13 log entry): claims p90 143k, last pushes
# p90 247k, session peaks p50 188k and p90 248k tokens — plus the 16k a fresh boot has grown by since (first call 83–86k
# then, 97–101k since 22 November), or the plugins alone would tighten the policy.
CLAIM_MAX_TOKENS = int(os.environ.get('ZUES_CLAIM_MAX_TOKENS', 166_000))   # T-07: where a claim may still be made
SOFT_TOKENS = int(os.environ.get('ZUES_SOFT_TOKENS', 216_000))
HARD_TOKENS = int(os.environ.get('ZUES_HARD_TOKENS', 266_000))
OVERRIDE = 'override-size:'
OUTWARD = re.compile(r'\bgit\s+(?:(?:-[Cc]\s+\S+|-\S+)\s+)*push\b|\bgh\s+pr\s+(?:create|merge)\b')
# A session start: the app's start_session, or the claude-code-remote create_session of zues-slice §7.5.
START_SESSION = re.compile(r'mcp__.+__(?:start|create)_session')


def context_tokens(path: str) -> int:
    """The session's size: the tokens its last API call sent (0 when unknown, or before the first call)."""
    try:
        lines = Path(path).read_text(errors='replace').splitlines() if path else []
    except OSError:
        return 0
    for line in reversed(lines):   # ponytail: reads the whole file (13 MB at most so far); seek from the end if it grows
        if 'usage' not in line:
            continue
        try:
            record = json.loads(line)
            if record.get('type') != 'assistant' or record.get('isSidechain'):
                continue
            usage = record['message']['usage']
            size = sum(usage.get(k) or 0 for k in
                       ('input_tokens', 'cache_read_input_tokens', 'cache_creation_input_tokens'))
        except (ValueError, KeyError, TypeError, AttributeError):
            continue
        if size:   # a synthetic message (an API error) reports zeros
            return size
    return 0


def boot_prompt(lane: str = '<lane>', model: str = '<model>') -> str:
    # The successor's prompt, zues-slice §7.5 (T-09): the contract arrives confirmed, so the claim follows the boot.
    return (f'Boot per CLAUDE.md, lean; lane {lane}; model {model}. Contract: <the confirmed contract verbatim, its '
            'Confirmed: line quoting who, the date and where — claim with it as written; or "none": draft one from the '
            'newest H- handover, docs/TESTPLAN.md and the open owner-question issues and get it confirmed before the '
            f'claim>. Before the claim run python3 tools/lanes.py check {lane}; if the lane is held, say so in one '
            'line and stop. Work cheaply; record a Cost line.')


def status_prompt() -> str:
    # The coordinating variant: a fresh session that answers one question and ends.
    return ('Boot per CLAUDE.md, status only: run python3 tools/lanes.py and read the newest H- handover; answer '
            '<the question>; claim nothing, write no code; end the session once it is answered.')


def fresh_session(size: int, what: str) -> str:
    return (f'{what} — context {size // 1000}k tokens, limit {HARD_TOKENS // 1000}k: this session re-sends its whole '
            f'context on every call. Start a fresh session with\n\n  {boot_prompt()}\n\nor, to coordinate:\n\n'
            f'  {status_prompt()}\n\nTo let one turn pass anyway, start the prompt with `{OVERRIDE}`.')


def state_of(sid: str) -> Path | None:
    root = os.environ.get('ZUES_STATE_DIR') or Path(os.environ.get('CLAUDE_PROJECT_DIR', '.')) / '.claude/state'
    return Path(root) / f'{sid}.json' if re.fullmatch(r'[\w-]+', sid) else None


def load(path: Path | None) -> dict:
    try:
        return json.loads(path.read_text()) if path else {}
    except (OSError, ValueError):
        return {}


def save(path: Path | None, state: dict) -> None:
    if path:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(state))


def prompt(event: dict) -> int:
    path = state_of(event.get('session_id', ''))
    state = load(path)
    state['turns'] = state.get('turns', 0) + 1
    size = context_tokens(event.get('transcript_path', ''))
    overridden = event.get('prompt', '').lstrip().startswith(OVERRIDE)
    state['override'] = overridden
    save(path, state)
    if size > HARD_TOKENS and not overridden:
        print(f'prompt refused: {fresh_session(size, "this session is too long to carry on")}', file=sys.stderr)
        return 2
    if size > SOFT_TOKENS:
        print(f'Session size: context {size // 1000}k tokens (soft limit {SOFT_TOKENS // 1000}k, hard '
              f'{HARD_TOKENS // 1000}k) — a fresh session is cheaper than carrying on here.')
    return 0


def act(event: dict) -> int:
    tool = event.get('tool_name', '')
    if not (START_SESSION.fullmatch(tool) or OUTWARD.search(event.get('tool_input', {}).get('command', '') or '')):
        return 0
    size = context_tokens(event.get('transcript_path', ''))
    if size <= HARD_TOKENS or load(state_of(event.get('session_id', ''))).get('override'):
        return 0
    what = 'starting a session' if START_SESSION.fullmatch(tool) else 'delivering (push, PR, merge)'
    print(f'refused: {fresh_session(size, f"this session is too long for {what}")}', file=sys.stderr)
    return 2


def stop(event: dict) -> int:
    path = state_of(event.get('session_id', ''))
    state = load(path)
    transcript = event.get('transcript_path', '')
    state.update(transcript=transcript, tokens=context_tokens(transcript), override=False, updated=int(time.time()))
    save(path, state)
    return 0


if __name__ == '__main__':
    mode = sys.argv[1] if len(sys.argv) > 1 else ''
    try:
        event = json.load(sys.stdin)
    except ValueError:
        sys.exit(0)
    if mode == 'stop':
        try:
            sys.exit(stop(event))
        except Exception:   # never fails the session
            sys.exit(0)
    sys.exit({'prompt': prompt, 'act': act}.get(mode, lambda _: 0)(event))
