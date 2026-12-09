#!/usr/bin/env python3
"""The ADR acceptance count in CLAUDE.md and docs/INDEX.md, derived from each ADR's Status row (Generate, never type).

    python3 tools/adr_count.py          # check: exit 1 when a written count differs from the ADRs
    python3 tools/adr_count.py --write  # rewrite the count in place

An ADR is Accepted when the first word of its `| **Status** |` cell is Accepted; anything else (Proposed,
Superseded, …) is not. Only the count sentence is touched — the prose around it is hand-written.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WORDS = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
         "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "twenty-one",
         "twenty-two", "twenty-three", "twenty-four", "twenty-five", "twenty-six", "twenty-seven", "twenty-eight",
         "twenty-nine", "thirty"]
# Each document's count sentence: "**Eleven of fourteen are Accepted.**" in CLAUDE.md, "**Eleven of fourteen Accepted.**" in INDEX.
TARGETS = {
    "CLAUDE.md": re.compile(r"\*\*([A-Za-z-]+) of ([A-Za-z-]+) are Accepted\.\*\*"),
    "docs/INDEX.md": re.compile(r"\*\*([A-Za-z-]+) of ([A-Za-z-]+) Accepted\.\*\*"),
}
STATUS = re.compile(r"^\|\s*\*\*Status\*\*\s*\|\s*\**\s*([A-Za-z]+)", re.M)


def statuses() -> dict[str, str]:
    found = {}
    for adr in sorted((ROOT / "docs" / "adr").glob("ADR-[0-9]*.md")):
        m = STATUS.search(adr.read_text(encoding="utf-8"))
        if not m:
            sys.exit(f"✗ {adr.relative_to(ROOT)} has no | **Status** | row")
        found[adr.stem] = m.group(1)
    return found


def word(n: int) -> str:
    if n >= len(WORDS):
        sys.exit(f"✗ {n} is past the number words this tool knows — extend WORDS")
    return WORDS[n]


def main() -> int:
    write = "--write" in sys.argv[1:]
    adrs = statuses()
    accepted, total = sum(1 for s in adrs.values() if s == "Accepted"), len(adrs)
    stale = 0
    for name, pattern in TARGETS.items():
        path = ROOT / name
        text = path.read_text(encoding="utf-8")
        m = pattern.search(text)
        if not m:
            print(f"✗ {name}: no ADR count sentence found ({pattern.pattern})")
            stale += 1
            continue
        want = (word(accepted).capitalize(), word(total))
        if (m.group(1), m.group(2)) == want:
            continue
        if write:
            new = m.group(0).replace(m.group(1), want[0], 1).replace(f" {m.group(2)} ", f" {want[1]} ", 1)
            path.write_text(text[:m.start()] + new + text[m.end():], encoding="utf-8")
            print(f"  rewrote {name}: {m.group(0)} → {new}")
        else:
            print(f"✗ {name} says \"{m.group(1)} of {m.group(2)}\"; the ADRs say {want[0]} of {want[1]} Accepted "
                  f"— run python3 tools/adr_count.py --write")
            stale += 1
    if not stale:
        print(f"✓ ADR count: {accepted} of {total} Accepted, as both documents say" if not write else "✓ written")
    return 1 if stale else 0


if __name__ == "__main__":
    sys.exit(main())
