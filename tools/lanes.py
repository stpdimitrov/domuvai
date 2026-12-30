#!/usr/bin/env python3
"""Who is working where — read live from GitHub, never typed into a document.

A lane is one module (ADR-003) or the `web` deployable: the unit two developers must not work in
at once. Lanes are claimed, not assigned. A lane is TAKEN while an open issue labelled
`lane:<lane>` has an assignee — the slice issue a developer opens before branching, its body the
slice contract — and FREE otherwise; the slice's PR closes the issue on merge (`Closes #n`) and
frees the lane. An open `lane:<lane>` issue with no assignee is a finding waiting in that lane,
not a claim. So any number of sessions boot, read this map and pick free work; nobody keeps a
list of names up to date.

    python3 tools/lanes.py                    the map: taken lanes, free lanes and their next slice
    python3 tools/lanes.py check <lane> [--mine <n>]   exit 1 if <lane> is held — unless by claim #<n>, the one this session opened
    python3 tools/lanes.py claim <lane> [--also <lane> …] --title "S-nn …" --body-file contract.md
    python3 tools/lanes.py covers <pr>                 exit 1 if PR <pr> touches a lane its closing claim does not name (CI runs it)
    python3 tools/lanes.py ask --title "…" --body-file q.md   put a question to the owner, where every session sees it

The map also prints each lane's newest log entry (docs/sessionlog/) and the owner's open questions (issues
labelled `owner-question`): with several sessions at once, the newest log file alone is one lane's state, not all.
Then the gates: each gate's rules proved by a test, how many of the last 20 slices came from docs/TESTPLAN.md, and
what holds each lane back — an owner question citing a rule it owns, a Proposed ADR whose Blocks row names it.

A claim belongs to the session that opened it, not to a GitHub account: one owner's sessions all sign in as the
same person, so an open claim is never taken for "mine" unless the session names it (`--mine`).

`git config zues.lane <lane>` marks a preferred lane: it is listed first, never reserved.
Needs `gh`, authenticated for this repository. Not a gate — it reads the network.
"""
from __future__ import annotations

import argparse, contextlib, io, json, pathlib, re, subprocess, sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / 'tools'))
import testplan
from testplan import GATE, GATE_NAME, MODULE, RULES, covered   # the one home of the gate and module maps

LABEL = 'lane:'
QUESTION = 'owner-question'
LOG = ROOT / 'docs/sessionlog'
APP = ROOT / 'app/src/main/kotlin/zues/app'
# Every module that owns rules, every module with code (intake owns none), and the web deployable.
LANES = sorted(set(MODULE.values()) | {p.name.replace('_', '-') for p in APP.iterdir() if p.is_dir()} | {'web'})
# Top-level directories that are a lane of their own. `charges` is the fee engine the money
# module runs (FEE rules), so it is money's lane.
DIR_LANE = {'charges': 'money', 'kernel': 'kernel', 'law': 'law', 'web': 'web'}
APP_PATH = re.compile(r'^app/src/(?:main|test)/kotlin/zues/app/([a-z_]+)/')
# Shared by every lane: the web client is generated from the contract, so any lane that changes an
# endpoint regenerates it (ADR-011 §2.2); and every legal number lives in one coordinated file
# (ADR-001, WORKING.md), so a slice adding a dated constant is not working in the `law` lane.
SHARED = {'web/lib/api/schema.d.ts', 'law/src/main/kotlin/zues/law/Constants.kt', 'law/src/main/kotlin/zues/law/Keys.kt'}
SLICE = re.compile(r'^### (S-\S+) · `([\w-]+)` · (.+?) · (\d+) rule')
PLANNED = re.compile(r'^S-G\d')           # a slice docs/TESTPLAN.md proposes, or a split of one (S-G1-01c)
NOT_A_SLICE = re.compile(r'^[HT]-\d')     # a handover or a tooling change: no rule work either way
RULE_DOMAIN = re.compile(r'PM-([A-Z]+)-\d{3}')
ADR_ROW = re.compile(r'^\| \*\*(Status|Blocks)\*\* \| (.+?) \|$', re.M)


def gh(*args: str) -> str:
    """Run gh. A missing or unauthenticated gh is a clear stop, not a stack trace."""
    try:
        return subprocess.run(['gh', *args], cwd=ROOT, check=True, capture_output=True, text=True).stdout
    except FileNotFoundError:
        sys.exit('gh is not installed — https://cli.github.com, then `gh auth login`')
    except subprocess.CalledProcessError as e:
        sys.exit(f'gh {" ".join(args[:2])} failed: {e.stderr.strip()}')


def lane_of(path: str) -> str | None:
    """The lane a changed file belongs to; None for shared files (docs, tools, CI, migrations)."""
    if path in SHARED:
        return None
    m = APP_PATH.match(path)
    return m.group(1).replace('_', '-') if m else DIR_LANE.get(path.split('/')[0])


def next_slices() -> dict[str, str]:
    """Each lane's next slice — the first one docs/TESTPLAN.md lists for it, in gate order. The plan is not
    committed, so it is generated here first."""
    with contextlib.redirect_stdout(io.StringIO()):
        testplan.main()
    out: dict[str, str] = {}
    for line in (ROOT / 'docs/TESTPLAN.md').read_text().splitlines():
        if m := SLICE.match(line):
            out.setdefault(m.group(2), f'{m.group(1)} · {m.group(3)} · {m.group(4)} rules')
    return out


def lane_issues() -> dict[str, list[dict]]:
    """lane → its open labelled issues. One with an assignee is a claim; one without, a finding."""
    out: dict[str, list[dict]] = {}
    for issue in json.loads(gh('issue', 'list', '--state', 'open', '--limit', '500',
                               '--json', 'number,title,assignees,labels')):
        for label in issue['labels']:
            if label['name'].startswith(LABEL):
                out.setdefault(label['name'][len(LABEL):], []).append(issue)
    return out


def numbers(items) -> str:
    return ', '.join('#%d' % i['number'] for i in items)


def claims_of(issues: list[dict]) -> list[tuple[dict, list[str]]]:
    """The claims among a lane's issues, oldest first, with who holds each."""
    held = [(i, [a['login'] for a in i['assignees']]) for i in issues if i['assignees']]
    return sorted(held, key=lambda c: c[0]['number'])


def latest_entries() -> dict[str, str]:
    """lane → the newest log entry naming it, as `file — header`; work in no lane (tooling, docs, handovers) under '—'.
    An entry's header is `## <id> · <date> · <lanes> — <what>`: its third part names the lanes it touched."""
    out: dict[str, str] = {}
    for f in sorted(LOG.glob('*.md')):
        head = next((l for l in f.read_text().splitlines() if l.startswith('## ')), '')
        parts = head[3:].split(' · ', 2)
        where = parts[2].split(' — ', 1)[0] if len(parts) == 3 else ''
        named = [lane for lane in LANES if re.search(rf'(?<![\w-]){re.escape(lane)}(?![\w-])', where)] or ['—']
        for lane in named:
            out[lane] = f'{f.name} — {head[3:][:100]}'
    return out


def questions() -> list[dict]:
    """The owner's open questions: issues labelled owner-question, oldest first."""
    return sorted(json.loads(gh('issue', 'list', '--state', 'open', '--label', QUESTION, '--limit', '100',
                                '--json', 'number,title,createdAt')), key=lambda i: i['number'])


def gate_coverage() -> list[tuple[str, int, int]]:
    """Each gate: its name, its rules proved by a test, its rules in all. Coverage only — a gate passes on
    real data (docs/SEQUENCE.md §4), the firm's fee sheet or a lawful assembly, never on tests alone."""
    done = covered()
    out = []
    for gate, name in sorted(GATE_NAME.items()):
        ids = [r['id'] for r in RULES['rules'] if GATE.get(r['domain']) == gate]
        out.append((name, sum(i in done for i in ids), len(ids)))
    return out


def recent_slices(n: int = 20) -> list[str]:
    """The ids of the newest n slices in the log, newest first — handovers and tooling left out."""
    ids = []
    for f in sorted(LOG.glob('*.md'), reverse=True):
        head = next((l for l in f.read_text().splitlines() if l.startswith('## ')), '')
        sid = head[3:].split(' · ', 1)[0].strip()
        if sid and not NOT_A_SLICE.match(sid):
            ids.append(sid)
        if len(ids) == n:
            break
    return ids


def adr_lanes(blocks: str) -> list[str]:
    """The lanes an ADR's Blocks row names — by their SEQUENCE.md action, `A19 registry`. A bare word
    ("the RLS policy shape") is not the lane."""
    return [lane for lane in LANES if re.search(rf'\bA\d+ {re.escape(lane)}(?![\w-])', blocks)]


def blockers(open_questions: list[dict]) -> dict[str, list[str]]:
    """lane → what holds it back: an open owner question citing a rule the lane owns, or a Proposed ADR whose
    Blocks row names the lane. What a Proposed ADR blocks that is no lane (`rail`, licensing) goes under '—'."""
    out: dict[str, list[str]] = {}
    for q in open_questions:
        for lane in {MODULE[d] for d in RULE_DOMAIN.findall(q['title']) if d in MODULE} or {'—'}:
            out.setdefault(lane, []).append(f'#{q["number"]}')
    for f in sorted((ROOT / 'docs/adr').glob('ADR-*.md')):
        rows = dict(ADR_ROW.findall(f.read_text()))
        if rows.get('Status', '').strip() != 'Proposed':
            continue
        adr, blocks = '-'.join(f.name.split('-', 2)[:2]) + ' (Proposed)', rows.get('Blocks', '')
        for lane in adr_lanes(blocks):
            out.setdefault(lane, []).append(adr)
        out.setdefault('—', []).append(f'{adr} blocks: {blocks}')
    return out


def ask(title: str, body_file: str) -> int:
    """Put a question to the owner as an issue every session's boot lists — options, the recommended one first,
    and what is blocked meanwhile, in the body. The answer is a comment on it; the issue is closed once answered."""
    gh('label', 'create', QUESTION, '--force', '--color', 'd93f0b',
       '--description', "a decision only the owner makes — open until answered (tools/lanes.py)")
    print(gh('issue', 'create', '--title', title, '--label', QUESTION, '--body-file', body_file).strip())
    return 0


def show() -> int:
    nexts = next_slices()   # first: it writes docs/TESTPLAN.md, which a boot reads even where GitHub is out of reach
    issues = lane_issues()
    touched: dict[str, list[dict]] = {}
    for pr in json.loads(gh('pr', 'list', '--state', 'open', '--limit', '100', '--json', 'number,author,files')):
        for lane in {lane_of(f['path']) for f in pr['files']} - {None}:
            touched.setdefault(lane, []).append(pr)
    preferred = subprocess.run(['git', 'config', '--get', 'zues.lane'], cwd=ROOT,
                               capture_output=True, text=True).stdout.strip()

    rows, warnings = [], []
    for lane in LANES:
        claimed = claims_of(issues.get(lane, []))
        findings = len(issues.get(lane, [])) - len(claimed)
        holders = {who for _, whos in claimed for who in whos}
        prs = touched.get(lane, [])
        extra = (' · PR ' + numbers(prs) if prs else '') + (f' · {findings} finding(s)' if findings else '')
        if claimed:
            issue, whos = claimed[0]
            rows.append((0, 0, lane, 'TAKEN', ', '.join(whos), f'#{issue["number"]} {issue["title"]}{extra}'))
            if len(claimed) > 1:
                warnings.append(f'{lane} is claimed more than once ({numbers(c[0] for c in claimed)})'
                                ' — the lowest number holds it; close the others')
        else:
            rank = list(nexts).index(lane) if lane in nexts else len(nexts)
            detail = f'next: {nexts[lane]}' if lane in nexts else 'next: — (no TESTPLAN slice)'
            rows.append((1 if lane != preferred else 0.5, rank, lane, 'free', '', detail + extra))
        for pr in prs:
            author = pr['author']['login']
            if not claimed:
                warnings.append(f'PR #{pr["number"]} ({author}) touches {lane} with no {LABEL}{lane} claim')
            elif author not in holders:
                warnings.append(f'PR #{pr["number"]} ({author}) touches {lane}, which {", ".join(sorted(holders))} holds')

    width = max(len(lane) for lane in LANES) + 2
    print(f'  {"lane".ljust(width)}{"status":8}{"holder":24}claim / next')
    for _, _, lane, status, holder, detail in sorted(rows):
        mark = '★' if lane == preferred else ' '
        print(f'{mark} {lane.ljust(width)}{status:8}{holder:24}{detail}')
    for w in warnings:
        print(f'⚠ {w}')

    print('\n  newest log entry per lane (docs/sessionlog/)')
    for lane, entry in sorted(latest_entries().items(), key=lambda kv: kv[1], reverse=True):
        print(f'  {lane.ljust(width)}{entry}')
    open_questions = questions()
    print(f'\n  the owner\'s open questions ({QUESTION}): {len(open_questions) or "none"}')
    for q in open_questions:
        print(f'  #{q["number"]}  {q["title"]}')

    print('\n  the gates — rules proved by a test; a gate passes on real data, not on tests (SEQUENCE.md §4)')
    for name, done, total in gate_coverage():
        print(f'  {done:>3}/{total:<3} {round(100 * done / total):>3}%  {name}')
    recent = recent_slices()
    off = [s for s in recent if not PLANNED.match(s)]
    print(f'  last {len(recent)} slices: {len(recent) - len(off)} from the test plan, {len(off)} off it'
          + (f' — {", ".join(off[:6])}{" …" if len(off) > 6 else ""}' if off else ''))

    held = blockers(open_questions)
    print('\n  what holds a lane back — owner questions and Proposed ADRs')
    for lane in sorted(held, key=lambda l: (l == '—', l)):
        for item in (held[lane] if lane == '—' else [', '.join(held[lane])]):
            print(f'  {lane.ljust(width)}{item}')
    return 0


def check(lane: str, mine: int | None = None) -> int:
    """0 if the lane is free, or held by claim #mine — the one this session opened; 1, naming the holder, otherwise."""
    held = claims_of(lane_issues().get(lane, []))
    others = [(i, whos) for i, whos in held if i['number'] != mine]
    if others:
        issue, whos = others[0]
        print(f'{lane} is held by {", ".join(whos)} — #{issue["number"]} {issue["title"]}. Pick a free lane '
              f'(if this session opened #{issue["number"]} itself: check {lane} --mine {issue["number"]}).')
        return 1
    print(f'{lane} is {"yours" if held else "free"}')
    return 0


def claim(lanes: list[str], title: str, body_file: str) -> int:
    """Open the slice issue that claims the lane — or lanes, together — assigned to you, then settle any race."""
    if any([check(lane) for lane in lanes]):
        return 1
    for lane in lanes:
        gh('label', 'create', LABEL + lane, '--force', '--color', '1d76db',
           '--description', f'the {lane} lane — held by an assigned open issue (tools/lanes.py)')
    url = gh('issue', 'create', '--title', title, '--assignee', '@me', '--body-file', body_file,
             *[arg for lane in lanes for arg in ('--label', LABEL + lane)]).strip()
    number = int(url.rstrip('/').rsplit('/', 1)[1])
    # Two sessions can claim one free lane in the same moment: the lower issue number wins.
    issues = lane_issues()
    rivals = [i for lane in lanes for i, _ in claims_of(issues.get(lane, [])) if i['number'] < number]
    if rivals:
        print(f'{url}\nlost the race: #{rivals[0]["number"]} claimed first — close yours: gh issue close {number}')
        return 1
    print(f'{url}\n{", ".join(lanes)}: yours, as #{number} — branch: git fetch && git switch -c slice/S-nn-<name> origin/main')
    return 0


CLOSING = re.compile(r'(?im)^\s*(?:close[sd]?|fix(?:e[sd])?|resolve[sd]?)\s+#(\d+)\b')


def closed_in(body: str) -> list[int]:
    """The issues a PR body closes by keyword, in order and once each (`Closes #12` on a line of its own)."""
    return list(dict.fromkeys(int(n) for n in CLOSING.findall(body)))


def covers(pr: int) -> int:
    """0 if every lane PR #pr touches is named by an issue it closes; 1, naming the missing lanes, otherwise.
    A slice that edits a second lane claims it (`claim … --also <lane>`): without this, a claim on `registry`
    could change `policy` while someone else holds `policy`, and nothing would say so until both merged."""
    view = json.loads(gh('pr', 'view', str(pr), '--json', 'files,closingIssuesReferences,body'))
    # GitHub sometimes leaves a PR unlinked although its body says `Closes #n` (PR 1476): read the body then.
    view['closingIssuesReferences'] = view['closingIssuesReferences'] or [
        {'number': n} for n in closed_in(view.get('body') or '')]
    touched = {lane for f in view['files'] if (lane := lane_of(f['path']))}
    if not touched:
        print(f'PR #{pr} touches no lane (shared files only) — nothing to claim')
        return 0
    claimed: set[str] = set()
    for ref in view['closingIssuesReferences']:
        labels = json.loads(gh('issue', 'view', str(ref['number']), '--json', 'labels'))['labels']
        claimed |= {l['name'][len(LABEL):] for l in labels if l['name'].startswith(LABEL)}
    missing = sorted(touched - claimed)
    if missing:
        closes = numbers(view['closingIssuesReferences']) or 'no issue'
        issue = view['closingIssuesReferences'][0]['number'] if view['closingIssuesReferences'] else '<the claim issue>'
        print(f'PR #{pr} touches {", ".join(sorted(touched))}; the claim it closes ({closes}) names '
              f'{", ".join(sorted(claimed)) or "no lane"}. Unclaimed: {", ".join(missing)}.\n'
              f'Claim it before merging — label the claim issue (gh issue edit {issue} --add-label {LABEL}{missing[0]}) '
              f'if the lane is free (python3 tools/lanes.py check {missing[0]}), or wait for its holder — then re-run this check.')
        return 1
    print(f'PR #{pr}: every lane it touches is claimed ({", ".join(sorted(touched))})')
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description='Who is working where — lanes claimed live on GitHub.')
    sub = parser.add_subparsers(dest='command')
    checking = sub.add_parser('check')
    checking.add_argument('lane', choices=LANES)
    checking.add_argument('--mine', type=int, metavar='N', help='the claim issue this session opened itself')
    sub.add_parser('covers').add_argument('pr', type=int)
    asking = sub.add_parser('ask')
    asking.add_argument('--title', required=True, help='the question, in one line')
    asking.add_argument('--body-file', required=True, help='options (recommended first), and what is blocked meanwhile')
    claiming = sub.add_parser('claim')
    claiming.add_argument('lane', choices=LANES)
    claiming.add_argument('--also', action='append', default=[], choices=LANES, metavar='LANE',
                          help='a second lane the slice must touch — claimed and freed with the first')
    claiming.add_argument('--title', required=True, help='S-nn <slice name> (<lane> · <rule ids>)')
    claiming.add_argument('--body-file', required=True, help='the slice contract, in the CLAUDE.md shape')
    args = parser.parse_args()
    if args.command == 'check':
        return check(args.lane, args.mine)
    if args.command == 'ask':
        return ask(args.title, args.body_file)
    if args.command == 'covers':
        return covers(args.pr)
    if args.command == 'claim':
        return claim(list(dict.fromkeys([args.lane, *args.also])), args.title, args.body_file)
    return show()


if __name__ == '__main__':
    sys.exit(main())
