#!/usr/bin/env python3
"""
Seed the demo entrance through the public API only, never SQL, so every write it makes is exercised as a client
makes it (E2E-01 D2). The end-to-end check (tools/check_e2e.py) expects exactly this entrance; a local run uses it
to have something true on screen. Prints the entrance id; with SEED_OWNERS_FILE set, writes there the party id of
each owner it registered, by name — no API read serves them (#249), and a posting act is co-signed by one (WEB-28);
with SEED_TARIFFS_FILE set, the id of each entrance's tariff decision, whose protocol an office-holder posts (PM-DEBT-002).

A second, small entrance holds a business unit reached through the common parts (WEB-16, PM-FEE-010): the charges
screen needs the assembly's multiple for it. No run is issued for it and no figure is seeded — the multiple is the
assembly's, and the check finds one the API accepts.

Seeding is once per database: an entrance already there is left as it is (the accounts' IBANs are unique, so a
second copy could not be made anyway). To seed again, recreate the database.

Usage: seed_demo.py [API_URL]   (default http://localhost:8080)
"""
import json
import os
import sys
import urllib.error
import urllib.request
import uuid

API = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")


def call(method, path, body=None, headers=None):
    request = urllib.request.Request(
        API + path, method=method,
        data=json.dumps(body).encode() if body is not None else None,
        headers={"Content-Type": "application/json", **(headers or {})},
    )
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            raw = response.read().decode()
            return json.loads(raw) if raw else None
    except urllib.error.HTTPError as e:
        sys.exit(f"seed: {method} {path} → {e.code} {e.read().decode()}")


# The tariff decisions, by entrance: a charge falls due a term after the announcement of the decision that set it
# (PM-DEBT-002) — the act of posting its protocol (PM-GA-020), which only an office-holder signed in as a party enters
# (PM-SEC-001). The seed carries no token, so it posts none: with SEED_TARIFFS_FILE set it writes their ids there, and
# the end-to-end run has each entrance's office-holder post them once the API is closed (e2e.yml). The other paper
# decisions stay unposted on purpose: check_e2e reads the latest one as a decision with no announcement act (WEB-91, WEB-92).
tariffs = {}


def iban(bban):
    """A Bulgarian IBAN with a correct mod-97 check (ISO 13616) for a demo BBAN."""
    digits = "".join(str(int(c, 36)) for c in bban + "BG00")
    return f"BG{98 - int(digits) % 97:02d}{bban}"


LABEL = "ул. Шипка 14, вх. Б"
BUSINESS_LABEL = "ул. Шипка 16, вх. А"          # tools/check_e2e.py finds it by this label
existing = {e["label"]: e["id"] for e in call("GET", "/api/registry/entrances")}

if BUSINESS_LABEL not in existing:
    business = call("POST", "/api/registry/entrances",
                    {"label": BUSINESS_LABEL, "managementForm": "GA", "address": "София, ул. Шипка 16"})["entranceId"]
    shop, flat = call("POST", f"/api/registry/entrances/{business}/units", {"units": [
        {"designation": "магазин", "idealParts": "40.000000", "unitType": "SHOP", "businessUse": True},   # no separate entrance
        {"designation": "ап. 1", "idealParts": "60.000000", "unitType": "APARTMENT"},
    ]})["unitIds"]
    for unit, adults in ((shop, 1), (flat, 2)):
        call("POST", f"/api/registry/entrances/{business}/units/{unit}/household",
             {"members": [{"isChildUnder6": False, "validFrom": "2026-01-01"}] * adults})
    # Its tariff, adopted on paper: a run bills the version in force, never amounts of its own (PM-FEE-012)
    decided = call("POST", f"/api/assembly/entrances/{business}/paper-decisions", {
        "decisionText": "Месечни вноски: управление 6,00 € на лице, поддръжка 4,50 € на лице, фонд „Ремонт и обновяване“ 600,00 € на вход; "
                        "магазинът — четирикратно, за стопанска дейност през общите части.",
        "protocolDate": "2026-03-12", "protocolRef": "Протокол на ОС от 12.03.2026, т. 4",
        "archiveLocation": "Папка „Протоколи“ у управителя", "custodian": "Мария Иванова"}, {"Idempotency-Key": str(uuid.uuid4())})["id"]
    tariffs[business] = decided
    call("POST", f"/api/money/entrances/{business}/tariff-versions", {"decisionId": decided, "validFrom": "2026-09", "lines": [
        {"stream": "MANAGEMENT", "key": "PER_PERSON", "rateMinor": 600},
        {"stream": "MAINTENANCE", "key": "PER_PERSON", "rateMinor": 450},
        {"stream": "REPAIR_FUND", "key": "BY_IDEAL_PARTS", "totalMinor": 60_000},
    ], "businessMultiples": [{"unitId": shop, "multiple": 4}]})   # the assembly's figure for the shop, set by the same decision (PM-FEE-010)

if LABEL in existing:
    print(f"seed: {LABEL} is already seeded — left as it is", file=sys.stderr)
    print(existing[LABEL])
    sys.exit(0)

entrance = call("POST", "/api/registry/entrances",
                {"label": LABEL, "managementForm": "GA", "address": "София, ул. Шипка 14"})["entranceId"]

# (designation, ideal parts — summing to 100%, adults, children under 6)
UNITS = [("ап. 1", "18.500000", 2, 0), ("ап. 2", "16.250000", 2, 1), ("ап. 3", "15.750000", 1, 0),
         ("ап. 4", "17.000000", 2, 2), ("ап. 5", "16.500000", 2, 0), ("ап. 6", "16.000000", 1, 0)]
unit_ids = call("POST", f"/api/registry/entrances/{entrance}/units", {"units": [
    {"designation": d, "idealParts": parts, "separateEntrance": False, "unitType": "APARTMENT"} for d, parts, _, _ in UNITS
]})["unitIds"]

for unit, (_, _, adults, children) in zip(unit_ids, UNITS):
    members = [{"isChildUnder6": False, "validFrom": "2026-01-01"}] * adults + [{"isChildUnder6": True, "validFrom": "2026-01-01"}] * children
    call("POST", f"/api/registry/entrances/{entrance}/units/{unit}/household", {"members": members})


def party(name):
    return call("POST", "/api/registry/parties", {"entranceId": entrance, "fullName": name})["partyId"]


OWNERS = [["Иван Петров"], ["Елена Колева", "Георги Колев"], ["Мария Иванова"], ["Стефан Димов"], ["Надя Тодорова"], ["Петър Георгиев"]]
parties = {}
for unit, names in zip(unit_ids, OWNERS):
    for name in names:
        parties[name] = parties.get(name) or party(name)
        call("POST", f"/api/registry/entrances/{entrance}/units/{unit}/titles",
             {"partyId": parties[name], "share": str(1 / len(names)), "titleRole": "OWN", "validFrom": "2020-01-01"})

manager = parties["Мария Иванова"]  # the домоуправител, who holds both accounts (чл. 50)
incoming = party("Красимир Ангелов")  # the manager taking over at the handover
# The fund's account is the condominium's (чл. 50 ал. 3), opened on the manager's mandate (PM-FUND-004). The demo's sign-in is off, so the record names nobody (GOV-03).
# Its first day stays before those of the end-to-end run's offices: mandates are recorded in the order they began, and its first board member ends this one.
call("POST", f"/api/identity/entrances/{entrance}/mandates", {
    "body": "BM", "partyId": manager, "validFrom": "2026-03-12", "validTo": "2027-03-12", "protocolRef": "Протокол на ОС от 12.03.2026, т. 2"})
call("POST", f"/api/money/entrances/{entrance}/fund-accounts", {
    "purpose": "REPAIR_RENEWAL", "iban": iban("UNCR70001512998102"), "holderName": "Етажна собственост ул. Шипка 14, вх. Б", "holderKind": "CONDOMINIUM", "holderPartyId": manager})
call("POST", f"/api/money/entrances/{entrance}/fund-accounts", {
    "purpose": "OPERATING", "iban": iban("UNCR70001512345678"), "holderName": "Мария Иванова", "holderKind": "MANAGER", "holderPartyId": manager})

# The assembly's decisions, as it took them on paper: recorded from the protocol, so the runs and disbursements below
# cite decisions of this entrance (PM-FEE-012, PM-FUND-007, DEC-01). The demo's sign-in is off, so a record names nobody.
# A decision that spends fund money carries its spending mark, its purpose and any ceiling voted (PM-FUND-006)
def paper_decision(text, item, spending=None):
    body = {"decisionText": text, "protocolDate": "2026-03-12", "protocolRef": f"Протокол на ОС от 12.03.2026, т. {item}",
            "archiveLocation": "Папка „Протоколи“ у управителя", "custodian": "Мария Иванова"}
    if spending:
        body["spending"] = spending
    return call("POST", f"/api/assembly/entrances/{entrance}/paper-decisions", body, {"Idempotency-Key": str(uuid.uuid4())})["id"]

tariff = paper_decision("Месечни вноски: управление 6,00 € на лице, поддръжка 4,50 € на лице, фонд „Ремонт и обновяване“ 600,00 € на вход.", 4)
tariffs[entrance] = tariff

# The tariff version adopted under that decision, in force from September: the runs bill it, never amounts of their own (PM-FEE-012)
call("POST", f"/api/money/entrances/{entrance}/tariff-versions", {"decisionId": tariff, "validFrom": "2026-09", "lines": [
    {"stream": "MANAGEMENT", "key": "PER_PERSON", "rateMinor": 600},
    {"stream": "MAINTENANCE", "key": "PER_PERSON", "rateMinor": 450},
    {"stream": "REPAIR_FUND", "key": "BY_IDEAL_PARTS", "totalMinor": 60_000},
]})

# The firm's fee sheet for September, reproduced to the cent through the dry-run and recorded (ADR-012 §7): a professional
# deployment stores no charge run before it (PM-FEE-014). The sheet's fees are the tariff above, worked by hand.
THEIR_FEES_MINOR = [13_200, 11_850, 10_500, 12_300, 12_000, 10_650]
sheet = "\n".join(["designation,ideal_parts,occupants,fee_minor"] +
                  [f"{d},{parts},{adults},{fee}" for (d, parts, adults, _), fee in zip(UNITS, THEIR_FEES_MINOR)])
reproduction = call("POST", f"/api/intake/entrances/{entrance}/fee-sheet/reproductions", {
    "period": "2026-09", "legalDate": "2026-09-01", "csv": sheet, "lines": [
        {"stream": "MANAGEMENT", "key": "PER_PERSON", "decisionId": tariff, "rateMinor": 600},
        {"stream": "MAINTENANCE", "key": "PER_PERSON", "decisionId": tariff, "rateMinor": 450},
        {"stream": "REPAIR_FUND", "key": "BY_IDEAL_PARTS", "decisionId": tariff, "totalMinor": 60_000},
    ]})
if not reproduction["report"]["reproduced"]:
    sys.exit(f"seed: the fee sheet did not reproduce: {reproduction['report']}")

# September's charges, billed on that version — the same basis the charges screen previews
call("POST", f"/api/money/entrances/{entrance}/charge-runs", {"period": "2026-09", "legalDate": "2026-09-01"})

# Payments: four units pay into the fund's account, two into the operating one
for unit, amount, into in zip(unit_ids, [30_000, 25_000, 20_000, 30_000, 4_000, 3_000],
                              ["REPAIR_RENEWAL"] * 4 + ["OPERATING"] * 2):
    call("POST", f"/api/money/entrances/{entrance}/payments",
         {"unitId": unit, "amountMinor": amount, "receivedInto": into, "valueDate": "2026-09-10"},
         {"Idempotency-Key": str(uuid.uuid4())})

# October's run on the same version. The units that overpaid in September now hold an advance against a new debt,
# so the debts screen has something to net (WEB-18): a payment settles only debts raised by its own date, and an
# advance is not applied to a later charge.
call("POST", f"/api/money/entrances/{entrance}/charge-runs", {"period": "2026-10", "legalDate": "2026-10-01"})

# Disbursements from the fund: works on a GA decision, paid; an emergency; a measure, cancelled; one committed
base = f"/api/money/entrances/{entrance}/fund/disbursements"
roof = call("POST", base, {"amountMinor": 48_000, "purpose": "WORKS",
                           "decisionId": paper_decision("Ремонт на покрива от фонд „Ремонт и обновяване“.", 3, {"purpose": "WORKS", "ceilingMinor": 50_000})}, {"Idempotency-Key": str(uuid.uuid4())})
call("POST", f"{base}/{roof['id']}/pay", {"paidOn": roof["committedOn"]}, {"Idempotency-Key": str(uuid.uuid4())})
call("POST", base, {"amountMinor": 12_500, "purpose": "WORKS",
                    "emergencyJustification": "теч от покрива над ап. 6 след бурята"}, {"Idempotency-Key": str(uuid.uuid4())})
lift = call("POST", base, {"amountMinor": 9_900, "purpose": "PASSPORT_MEASURE",
                           "decisionId": paper_decision("Мярка 4.2 от техническия паспорт — асансьорна уредба.", 5, {"purpose": "PASSPORT_MEASURE"}),
                           "passportMeasure": "ТП 2019, мярка 4.2 — асансьорна уредба"}, {"Idempotency-Key": str(uuid.uuid4())})
call("POST", f"{base}/{lift['id']}/cancel", {"reason": "изпълнителят се отказа"}, {"Idempotency-Key": str(uuid.uuid4())})
last = call("POST", base, {"amountMinor": 30_000, "purpose": "GA_PURPOSE",
                           "decisionId": paper_decision("Разход за цел, решена от общото събрание.", 6, {"purpose": "GA_PURPOSE"})}, {"Idempotency-Key": str(uuid.uuid4())})

# The handover to the incoming manager, dated on the last commitment — so every open one is inherited, even if the
# seed ran across midnight — with the bank's balance matching the ledger
fund = call("GET", f"/api/money/entrances/{entrance}/fund")
call("POST", f"/api/money/entrances/{entrance}/fund/handover-statements", {
    "handoverOn": last["committedOn"], "from": "2026-01-01", "outgoingPartyId": manager, "incomingPartyId": incoming,
    "bankBalanceMinor": fund["balanceMinor"]}, {"Idempotency-Key": str(uuid.uuid4())})

if os.environ.get("SEED_OWNERS_FILE"):
    with open(os.environ["SEED_OWNERS_FILE"], "w") as out:
        json.dump({name: parties[name] for names in OWNERS for name in names}, out, ensure_ascii=False)
if os.environ.get("SEED_TARIFFS_FILE"):
    with open(os.environ["SEED_TARIFFS_FILE"], "w") as out:
        json.dump(tariffs, out)
print(entrance)
