#!/usr/bin/env python3
"""The Postgres integration tests ran — not skipped (#912).

Every IT is `@Testcontainers(disabledWithoutDocker = true)`: on a laptop without Docker it skips, which is right.
In CI a skip is a lie — Testcontainers 1.20.4 could not talk to Docker Engine 29, so every IT skipped and the
gate pack stayed green for weeks with no database test run. This gate reads the JUnit XML that `:app:test` wrote
and fails when any `@Testcontainers` class has no result, ran 0 tests, or skipped one.

It applies when CI=true (GitHub Actions sets it) or DOMUVAI_REQUIRE_DOCKER=1; otherwise it reports and passes.
A lane run (tools/check.sh <lane>) runs only that lane's tests, so a missing result there is not a skip — the
gate stays off unless asked for."""
import os, re, sys, pathlib
import xml.etree.ElementTree as ET
ROOT = pathlib.Path(__file__).resolve().parent.parent
RESULTS = ROOT / 'app/build/test-results/test'
# The class the annotation sits on: the next `class Name` after it, through other annotations and modifiers.
ANNOTATED = re.compile(r'@Testcontainers\b[^\n]*\n(?:\s*@[^\n]*\n)*\s*(?:[a-z]+\s+)*class\s+(\w+)')

required = os.environ.get('CI') == 'true' or os.environ.get('DOMUVAI_REQUIRE_DOCKER') == '1'
classes = []
for p in sorted((ROOT / 'app/src/test').rglob('*.kt')):
    text = p.read_text()
    pkg = re.search(r'^package\s+([\w.]+)', text, re.M)
    classes += [f'{pkg.group(1)}.{name}' if pkg else name for name in ANNOTATED.findall(text)]
if not classes:
    sys.exit('✗ no @Testcontainers class found under app/src/test — the pattern in tools/check_its_ran.py is stale')

ran, bad = 0, []
for cls in classes:
    xml = RESULTS / f'TEST-{cls}.xml'
    if not xml.exists():
        bad.append(f'{cls}: no test result'); continue
    suite = ET.parse(xml).getroot()
    tests, skipped = int(suite.get('tests', 0)), int(suite.get('skipped', 0))
    if tests == 0: bad.append(f'{cls}: ran 0 tests')
    elif skipped: bad.append(f'{cls}: {skipped} of {tests} skipped')
    else: ran += tests

print(f'{len(classes)} @Testcontainers classes; {len(classes) - len(bad)} ran ({ran} tests), {len(bad)} did not')
if not bad: sys.exit(0)
if not required:
    print('  (not CI and DOMUVAI_REQUIRE_DOCKER unset — a skip is allowed here; is Docker up?)')
    sys.exit(0)
print(f'✗ SKIPPED ITs — {len(bad)} integration test class(es) did not run; CI must reach Docker (#912):')
for b in bad[:25]: print(f'    {b}')
if len(bad) > 25: print(f'    … and {len(bad) - 25} more')
sys.exit(1)
