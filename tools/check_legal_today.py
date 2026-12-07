#!/usr/bin/env python3
"""A legal "today" is the Europe/Sofia calendar day (PM-SYS-004). The app's clock runs in UTC, so
`LocalDate.now(clock)` is still yesterday from midnight to about 03:00 in Sofia — the bug #38 fixed
at five sites. Main code takes a calendar date off a clock only through the kernel:
`LocalDate.parse(toSofiaDate(clock.instant()))`. Tests pin their own dates and are not checked.
Escape a deliberate use with a trailing `// allow-clock-date` comment that says why.

A count of days between two dates has one home too (PM-SYS-005, "single, tested deadline utility used
everywhere"): `zues.kernel.calendarDaysBetween`. Outside the kernel, `ChronoUnit.DAYS.between`,
`Period.between` and `.until(…, DAYS)` are refused (#662); escape a deliberate one with `// allow-day-count` and why."""
import re, sys, pathlib
ROOT = pathlib.Path(__file__).resolve().parent.parent
# Each of these takes its zone from the clock (UTC here) or from the machine — never Sofia by design.
CLOCK_DATE = re.compile(r'\b(?:(?:LocalDate|LocalDateTime|ZonedDateTime|OffsetDateTime|YearMonth|Year|MonthDay)\s*\.\s*now'
                        r'|(?:LocalDate|LocalDateTime)\s*\.\s*ofInstant)\s*\(')
# Counting days anywhere but the kernel gives the count a second home (PM-SYS-005).
DAY_COUNT = re.compile(r'\b(?:DAYS\s*\.\s*between|Period\s*\.\s*between)\s*\(|\.until\s*\([^)]*\bDAYS\b')
KERNEL = ROOT / 'kernel'
SRC = sorted(p for p in ROOT.glob('*/src/main/**/*.kt') if 'build' not in p.parts)

bad, counts = [], []
for p in SRC:
    for i, line in enumerate(p.read_text().splitlines(), 1):
        code = line.split('//')[0].strip()
        if code.startswith(('*', '/*')): continue   # KDoc
        if 'allow-clock-date' not in line and CLOCK_DATE.search(code): bad.append((p.relative_to(ROOT), i, code))
        if 'allow-day-count' not in line and KERNEL not in p.parents and DAY_COUNT.search(code):
            counts.append((p.relative_to(ROOT), i, code))
if counts:
    print(f"DAY COUNTS — {len(counts)} day count(s) outside the kernel's one utility (PM-SYS-005):")
    for f, i, code in counts: print(f"  {f}:{i}  {code}")
    print("  count through zues.kernel.calendarDaysBetween(from, to)")
if bad:
    print(f"CLOCK DATES — {len(bad)} calendar date(s) read off a clock, not as the Sofia day (PM-SYS-004):")
    for f, i, code in bad: print(f"  {f}:{i}  {code}")
    print("  use LocalDate.parse(toSofiaDate(clock.instant())) — zues.kernel.toSofiaDate")
if bad or counts: sys.exit(1)
print(f"OK  no calendar date read off a clock except through toSofiaDate, no day count but calendarDaysBetween  ·  {len(SRC)} main source file(s)")
