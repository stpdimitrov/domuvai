#!/usr/bin/env python3
"""The go-live reproduction in one step (ADR-012 §7, PM-FEE-014): post a real fee sheet to the running api's
reproduction endpoint, print the per-cent diff, and exit 0 only when the sheet reproduced to the cent.

    python3 tools/reproduce_sheet.py --api https://api.example --token "$TOKEN" \
        --entrance <uuid> --sheet sheet.csv --spec tariff.json [--mapping mapping.json]

--spec is the dry-run's request without the sheet: period, legalDate, lines and, when a unit is in business use,
businessMultiplier and businessMultiplierDecisionId. --mapping is the confirmed column → field mapping (from
POST …/fee-sheet/profile); without it the profiler's reading of a standard header is used. The record is kept by
the api whatever the outcome. Exit codes: 0 reproduced · 1 not reproduced · 2 the request failed.

Runbook: docs/GOLIVE-REPRODUCTION.md.
"""
import argparse
import json
import sys
import urllib.error
import urllib.request


def build_request(spec: dict, csv: str, mapping: dict | None) -> dict:
    body = dict(spec)
    body["csv"] = csv
    if mapping is not None:
        body["mapping"] = mapping
    return body


def cents(minor: int) -> str:
    sign = "-" if minor < 0 else ""
    return f"{sign}{abs(minor) // 100}.{abs(minor) % 100:02d}"


def render(record: dict) -> str:
    """The record as a human reads it: the verdict, then one line per unit that differs, then what could not be read."""
    r = record["report"]
    out = [
        f"record     {record.get('id')}",
        f"sheet      sha256 {record.get('sheetSha256')}",
        f"versions   law {record.get('lawVersion')} · engine {record.get('engineVersion')} · basis {record.get('basisHash')}",
        f"rows {r['rowsParsed']} · matched {r['matched']} · differing {r['differing']}",
    ]
    if r["differences"]:
        width = max(len("unit"), *(len(d["designation"]) for d in r["differences"]))
        out.append(f"{'unit':<{width}}  {'theirs':>12}  {'ours':>12}  {'delta':>10}")
        for d in r["differences"]:
            out.append(f"{d['designation']:<{width}}  {cents(d['theirMinor']):>12}  {cents(d['ourMinor']):>12}  {cents(d['deltaMinor']):>10}")
    for v in r["violations"]:
        out.append(f"violation  {v}")
    out.append("REPRODUCED to the cent" if r["reproduced"] else "NOT reproduced")
    return "\n".join(out)


def exit_code(record: dict) -> int:
    return 0 if record["report"]["reproduced"] is True else 1


def post(api: str, token: str | None, entrance: str, body: dict) -> dict:
    url = f"{api.rstrip('/')}/api/intake/entrances/{entrance}/fee-sheet/reproductions"
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, data=json.dumps(body).encode("utf-8"), headers=headers, method="POST")
    with urllib.request.urlopen(req) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("--api", required=True, help="the running api's base URL")
    p.add_argument("--token", help="a bearer token of the entrance's manager or board (none with sign-in switched off)")
    p.add_argument("--entrance", required=True, help="the entrance id")
    p.add_argument("--sheet", required=True, help="the firm's fee sheet, CSV")
    p.add_argument("--spec", required=True, help="JSON: period, legalDate, lines[, businessMultiplier, businessMultiplierDecisionId]")
    p.add_argument("--mapping", help="JSON: the confirmed column → field mapping")
    a = p.parse_args(argv)
    with open(a.sheet, encoding="utf-8") as f:
        csv = f.read()
    with open(a.spec, encoding="utf-8") as f:
        spec = json.load(f)
    mapping = None
    if a.mapping:
        with open(a.mapping, encoding="utf-8") as f:
            mapping = json.load(f)
    try:
        record = post(a.api, a.token, a.entrance, build_request(spec, csv, mapping))
    except urllib.error.HTTPError as e:
        print(f"the api refused the reproduction: HTTP {e.code} {e.read().decode('utf-8', 'replace')}", file=sys.stderr)
        return 2
    except urllib.error.URLError as e:
        print(f"the api could not be reached: {e.reason}", file=sys.stderr)
        return 2
    print(render(record))
    return exit_code(record)


if __name__ == "__main__":
    sys.exit(main())
