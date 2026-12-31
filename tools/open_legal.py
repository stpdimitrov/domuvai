#!/usr/bin/env python3
"""Writes docs/OPEN-LEGAL.md: the legal questions with no recommended answer, with where the code handles each.

The questions are the data below; the file:line numbers are looked up in the source, so re-run after code changes:
    python3 tools/open_legal.py
An anchor (file name, text on the line) that matches nothing stops the run: the code moved, so fix the row.
Not a gate: line numbers move with every code change, and a gate would make every two PRs conflict.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "docs/OPEN-LEGAL.md"
SOURCES = ("app/src/main", "law/src/main", "charges/src/main", "kernel/src/main")
ISSUE = "https://github.com/stpdimitrov/domuvai/issues/"

# (question, rules, what the app does meanwhile, anchors, issues). `4.6` etc. are rows of the counsel answers.
ROWS = [
    ("Does the chair keep a power after it is delegated to a firm? (1.3)", "PM-PMC-017",
     "Takes nothing from the chair; staff act only on a checklist, from the recommended answer to 1.2 (released without sign-off)",
     [("Delegation.kt", "TODO(legal): PM-PMC-017"), ("DelegatedPowers.kt", "TODO(legal): PM-PMC-017")], [957]),
    ("From which day does default interest run: without an invitation? (4.6, ЗЗД чл. 84 ал. 1 not read)", "PM-DEBT-006",
     "Accrues from the day after the moved due day, no invitation",
     [("DefaultInterest.kt", "the charge's base walks its credits")], []),
    ("Statutory default interest rate and day basis before 1.01.2026", "PM-DEBT-006",
     "No rate held: a day before 2026 is refused as awaiting value",
     [("Constants.kt", "statutory default interest rate for days before")], []),
    ("May the assembly set another penalty? (4.6)", "PM-DEBT-006",
     "No other penalty is offered; only statutory interest is computed",
     [("DefaultInterest.kt", "class DefaultInterestService")], []),
    ("How is the month split when a unit is sold mid-month? (4.7)", "PM-ORG-011, PM-DEBT-012",
     "Charges post to the unit; no split between seller and buyer is built",
     [("OwnershipService.kt", "Assign a party a title over a unit")], []),
    ("In a closed complex, which statutory charge rules still bind? (4.8)", "PM-ORG-006, PM-ORG-007",
     "Records the registered contract and its standing; no charge rule is switched off",
     [("ManagementContracts.kt", "NOT_CLOSED_COMPLEX,")], []),
    ("The day ЕИСЕС starts operating, from which the 2026 ordinance's terms apply (5.1)", "PM-REG-001, PM-REG-002, PM-PMC-002",
     "No day held; filing tasks use the catalogue's terms, unverified",
     [("Constants.kt", "the day ЕИСЕС starts operating"), ("Constants.kt", "the same start day for the 14-day term"),
      ("Constants.kt", "the same start day for the term of чл. 15"), ("ComplianceSweep.kt", "REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS waits"),
      ("StatedTerms.kt", "TODO(legal): PM-PMC-002")], []),
    ("Municipal deadline for the ЗМДТ чл. 67 ал. 15 statement of users (5.4)", "PM-REG-006",
     "The annual task carries no due day",
     [("Constants.kt", "TODO(legal): PM-REG-006"), ("MunicipalWaste.kt", "const val NO_DUE_DAY")], []),
    ("Form the municipality requires for that statement (5.5)", "PM-REG-006",
     "Records and returns the statement's lines from the book; no municipal template",
     [("MunicipalWasteController.kt", "// Rule: PM-REG-006")], []),
    ("Which reporting duties an association has beyond the чл. 25 ал. 6 exemption (5.6)", "PM-REG-012",
     "No report set is built", [], []),
    ("How long documents must be kept, apart from the technical passport (6.4)", "PM-DOC-005",
     "Nothing is deleted", [("Constants.kt", "TODO(legal): PM-DOC-005")], []),
    ("How long video footage is kept (6.5)", "PM-SEC-009",
     "No retention row is registered", [("Constants.kt", "TODO(legal): PM-SEC-009"), ("Assets.kt", "TODO(legal): PM-SEC-009")], []),
    ("Several debtors for one debt in a чл. 410 packet (7.3)", "PM-DEBT-004",
     "The packet names each owner of the unit with their share; it states no joint or several liability",
     [("EnforcementPacket.kt", "A debtor (PM-DEBT-004)")], [742]),
    ("The custodian entrance's position when a sharing entrance refuses, and whether a decision binds an entrance that voted "
     "against (8.1, 8.3)", "ADR-004", "No shared-facility decision is built; ADR-004 §7 routes repairs to a joint meeting", [], [963]),
    ("Nobody present at the last sitting, or a postponed sitting falling past midnight (9.4)", "PM-GA-013, PM-GA-014",
     "Both are refused", [("Sitting.kt", "TODO(legal): PM-GA-013 — a postponed"), ("Sitting.kt", "TODO(legal): PM-GA-014 — whether the last")], []),
    ("In an association, do absent votes add to the represented share? (9.5)", "PM-GA-017, PM-GA-018",
     "Merges absent owners into the represented share the same way for every entrance; no association variant",
     [("AbsenteeMerge.kt", "fun representedWithBallots")], []),
    ("A proxy limited to some agenda items (9.8)", "PM-GA-009, PM-GA-012",
     "Does not make its principal present for quorum", [("Attendance.kt", "TODO(legal): PM-GA-012 — whether a proxy limited")], []),
    ("Which day decides that a proxy is in the principal's household: appointment, meeting, or both?", "PM-GA-009, PM-GA-011",
     "Both days are asked", [("Proxy.kt", "TODO(legal): PM-GA-009")], []),
    ("Whether the co-signer may stand in for the convenor of a board's assembly, and who counts as convenor", "PM-GA-007",
     "Strictest reading: the certifying member must have held the office that day",
     [("NoticePosting.kt", "TODO(legal): PM-GA-007"), ("AssemblyActs.kt", "TODO(legal): PM-GA-007")], []),
    ("The majority for luxury works that add no value (10)", "PM-MNT-001, PM-VOTE-005",
     "Luxury works are refused as pending; value-adding works are classed useful",
     [("WorkRoute.kt", "TODO(legal): PM-MNT-001"), ("Constants.kt", "TODO(legal): PM-MNT-001")], []),
    ("Inspection intervals for gas, electrical, water, boiler, playgrounds, green areas and parking (11.3, 11.5)",
     "PM-MNT-009, PM-MNT-010", "The date on the certificate is used",
     [("Assets.kt", "TODO(legal): PM-MNT-009"), ("Assets.kt", "TODO(legal): PM-MNT-010")], []),
    ("From when a warranty runs for repairs with no commissioning (11.6)", "PM-MNT-016",
     "No start day is derived", [("WorkRoute.kt", "TODO(legal): PM-MNT-016")], []),
    ("Access to a unit in an emergency, and the form of the request (12.2, 12.3)", "PM-MNT-004",
     "A written request is recorded and kept; no emergency shortcut", [("AccessRequests.kt", "an owner must let into their unit")], []),
    ("Which template of the book and declaration is current (13.9)", "PM-BOOK-001",
     "The book is a read over the registry; no ministry layout is exported", [("Book.kt", "PM-BOOK-001/002")], []),
    ("Easter days, holidays moved off a weekend, declared rest days (13.10)", "PM-SYS-005",
     "Only the fixed holidays are held, so a deadline can end a day early",
     [("Deadlines.kt", "TODO(legal): PM-SYS-005"), ("NoticePeriod.kt", "days declared rest days")], [1091]),
    ("The first day of rules now dated from the catalogue baseline, and the 2009 start dates before 2023 (13.11)",
     "PM-VOTE-003, PM-VOTE-005, PM-VOTE-006, PM-VOTE-007, PM-GOV-010, PM-GOV-011, PM-GOV-012, PM-GA-019, PM-GA-025",
     "Earlier legal dates are refused; no date is invented",
     [("Constants.kt", "the day this majority came into force"), ("Constants.kt", "the day this period came into force"),
      ("Constants.kt", "the day this threshold came into force"), ("Constants.kt", "TODO(legal): PM-GOV-012"),
      ("Minutes.kt", "TODO(legal): PM-GA-019"), ("Execution.kt", "TODO(legal): PM-GA-025")], [1069]),
    ("What applied to absences from 29.09.2023 to 30.12.2023 (4.2)", "PM-FEE-006, PM-FEE-007",
     "Uses the recommended regimes by date", [("Charges.kt", "TODO(legal): PM-FEE-006")], []),
    ("The last day to elect a new manager: by 3 months before expiry, or within the last 3? (13)", "PM-PMC-006",
     "Reminds at 3 months and refuses nothing", [("Constants.kt", "3 months of чл. 19"), ("FirmContract.kt", "TODO(legal): PM-PMC-006")], []),
    ("Payments: do initiation and account information need a licence, or a licensed partner? (14)", "ADR-007",
     "ADR-007 accepted by the owner without counsel; no live initiation until counsel answers", [], []),
    ("The national minimum wage for each period: EUR 620.20 from 2026-01-01 and EUR 660.00 from 2027-01-01, read from secondary sources, not the gazette", "PM-FUND-002",
     "Both held, released by the owner without legal sign-off; before 2026-01-01, no floor is checked",
     [("Constants.kt", "TODO(legal): PM-FUND-002 — read the amount"), ("Constants.kt", "TODO(legal): PM-FUND-002 — read the 2027 amount"), ("FundFloorCheck.kt", "FLOOR_NOT_CHECKED =")], [1181, 1182]),
    ("VAT and tax treatment of the firm's management fee (an accountant's question)", "PM-PMC-009",
     "The amount is stored as entered; no VAT applied",
     [("FirmLedger.kt", "TODO(legal): PM-PMC-009 — the amount"), ("V202612261209__firm_ledger.sql", "TODO(legal): PM-PMC-009")], []),
    ("Whether a professional manager in breach of a filing is fined under чл. 56 ал. 5 instead of ал. 2–3", "PM-SYS-009",
     "Filings are mapped to the chair's paragraphs only", [("PenaltyRisk.kt", "may fall under чл. 56 ал. 5")], []),
    ("Any amendment of ЗУЕС after ДВ 49 of 17.06.2025", "all ЗУЕС rules", "Not covered by the text read", [], []),
]


def lines():
    """Every main source line as (path, number, text)."""
    for top in SOURCES:
        for path in sorted((ROOT / top).rglob("*")):
            if path.suffix in (".kt", ".sql"):
                for n, text in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
                    yield path.relative_to(ROOT).as_posix(), n, text


def main():
    source, used, out = list(lines()), set(), []
    for question, rules, meanwhile, anchors, issues in ROWS:
        where = []
        for name, needle in anchors:
            hits = [(p, n) for p, n, t in source if p.rsplit("/", 1)[1] == name and needle in t]
            if not hits:
                sys.exit(f"✗ no line of {name} holds {needle!r} — fix the row: {question}")
            used.update(hits)
            where += [f"`{p.rsplit('/', 1)[1]}:{n}`" for p, n in hits]
        links = ", ".join(f"[#{i}]({ISSUE}{i})" for i in issues)
        out.append(f"| {question} | {rules} | {meanwhile} | {', '.join(dict.fromkeys(where)) or '— not built'} | {links or '—'} |")

    others = {}
    for p, n, t in source:
        if "TODO(legal)" in t and (p, n) not in used:
            ids = ", ".join(dict.fromkeys(re.findall(r"PM-[A-Z]+-\d{3}", t))) or "(no rule named)"
            others.setdefault(ids, []).append(f"`{p.rsplit('/', 1)[1]}:{n}`")

    OUT.write_text("\n".join([
        "# Open legal questions",
        "",
        "<!-- Generated by tools/open_legal.py. Edit the rows there, then re-run it. -->",
        "",
        "The questions with **no recommended answer**, kept so we know them later (owner, 2026-12-26). "
        "No lawyer's answer is expected: where a recommended answer exists it applies, "
        "`verified: false` ([OWNER-DECISIONS.md](OWNER-DECISIONS.md)). Section numbers in brackets are rows of the "
        "counsel answers of 2026-12-24 (project files, `counsel/recommended-answers.md`). "
        "Line numbers are as of the last run of the script.",
        "",
        "| Question | Rules | What the app does meanwhile | Code | Issue |",
        "|---|---|---|---|---|",
        *out,
        "",
        "## Other `TODO(legal)` markers in main code",
        "",
        "Not matched to a row above: most wait only for a lawyer to confirm a figure or reading already in use. "
        "Check a marker against the counsel answers before treating it as answered.",
        "",
        "| Rules | Where |",
        "|---|---|",
        *[f"| {ids} | {', '.join(where)} |" for ids, where in sorted(others.items())],
        "",
    ]), encoding="utf-8")
    print(f"✓ wrote {OUT.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
