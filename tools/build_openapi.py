#!/usr/bin/env python3
"""A9, rebuilt by ADR-013 — the HTTP contract for the `api` deployable.

The spec is generated from the running code: `OpenApiContractTest` (the tests gate) asks springdoc
for it and writes app/build/openapi/api-docs.json. This script (the openapi gate) publishes it as
docs/api/openapi.json and adds the one thing the code cannot say — which rules each operation
serves. The build fails when:

- a running operation is not catalogued below (an endpoint that serves no rule);
- a catalogued operation no longer runs (a stale entry fails like a missing one);
- a cited rule ID is absent from rules.json.

Operations designed in A9 but not built yet stay in PLANNED — the design intent, never
published as if it ran. The spec states what runs, nothing more.
"""
import json, sys, pathlib
from openapi_spec_validator import validate

ROOT = pathlib.Path(__file__).resolve().parent.parent
RAW = ROOT / 'app/build/openapi/api-docs.json'
OUT = ROOT / 'docs/api/openapi.json'
RULES = json.loads((ROOT/'docs/rules.json').read_text())
KNOWN = {r['id'] for r in RULES['rules']}

# (method, path exactly as the code serves it) → (summary, the rules the operation serves)
RUNNING = {
 # ---- registry
 ('post', '/api/registry/entrances'):
   ("Register an entrance — founding its building at an address, or joining an existing building — by the deployment's administrator only, as the sign-in says who is asking; anybody else is a 403", ['PM-ORG-001', 'PM-SEC-001']),
 ('get', '/api/registry/entrances'):
   ('List the registered entrances — each person sees those where they hold a role today, the administrator every one, as the sign-in says who is asking; holding none, the list is empty', ['PM-ORG-001', 'PM-SEC-001']),
 ('post', '/api/registry/entrances/{entranceId}/units'):
   ('Add units with their ideal parts — declared, or derived from area and marked DERIVED — entered in the book by the manager or the board of the entrance, as the sign-in says who is asking; anybody else is a 403',
    ['PM-ORG-002', 'PM-ORG-003', 'PM-ORG-009', 'PM-BOOK-005']),
 ('post', '/api/registry/entrances/{entranceId}/management-contracts'):
   ('Record a closed complex\'s management contract — the notary deed, the stored copy, the Registry Agency entry when it is entered — by the deployment\'s administrator; a new record supersedes the latest (409 otherwise), any other management form is a 409; anybody else is a 403', ['PM-ORG-006', 'PM-ORG-007']),
 ('get', '/api/registry/entrances/{entranceId}/management-contracts'):
   ('List a closed complex\'s management contracts, first to latest — read by the deployment\'s administrator; anybody else is a 403', ['PM-ORG-006']),
 ('post', '/api/registry/entrances/{entranceId}/management-contracts/{contractId}/clauses'):
   ('Record a clause of a stored management contract — its clause reference, what it sets its own rule about, an optional note — by the deployment\'s administrator; 409 for any other management form or a reference already recorded, 404 for a contract record the entrance does not hold; anybody else is a 403', ['PM-ORG-006']),
 ('get', '/api/registry/entrances/{entranceId}/management-contracts/{contractId}/clauses'):
   ('List the recorded clauses of a contract record — read by the deployment\'s administrator; anybody else is a 403', ['PM-ORG-006']),
 ('get', '/api/registry/entrances/{entranceId}/units'):
   ('List the units of an entrance — for anyone holding a role in it: an owner, a holder of use, the manager, the board, the controller, the cashier; anybody else is a 403', ['PM-ORG-001', 'PM-ORG-002', 'PM-ORG-003', 'PM-SEC-001']),
 ('post', '/api/registry/entrances/{entranceId}/units/{unitId}/household'):
   ("Register a unit's household — who counts for per-person charges — entered in the book by the manager or the board of the entrance, as the sign-in says who is asking; anybody else is a 403. A member may be named by a party registered in the entrance, so the book names them and a household proxy can be checked; an unknown party, or one of another entrance, is a 400 and nothing is stored", ['PM-FEE-005', 'PM-FEE-008', 'PM-BOOK-005', 'PM-BOOK-002', 'PM-BOOK-011', 'PM-GA-009']),
 ('post', '/api/registry/entrances/{entranceId}/units/{unitId}/owner-user-rights'):
   ("Enter in the book rights a unit's owner and user agreed — the day agreed, the owner and the user (parties of the entrance; an unknown one, or one of another entrance, is the same 400), the terms as a short text and an optional document reference; no split of charges. By the manager or the board, as the sign-in says who is asking; anybody else is a 403. Never edited: a correction is a new entry naming the one it replaces, which then leaves the book", ['PM-BOOK-002', 'PM-BOOK-005', 'PM-BOOK-011', 'PM-SEC-004']),
 ('get', '/api/registry/entrances/{entranceId}/zmdt-statements/draft'):
   ("The statement of the number of users of the entrance's properties under ЗМДТ чл. 67 ал. 15, generated from the book as of the asOf day — each unit's designation and the number of persons the book declares for it, and their total — the data the municipality's template asks for (the template itself is not held). For the manager, the board and the controller (403 to anyone else); entered in the book's access log", ['PM-REG-006', 'PM-SEC-004']),
 ('post', '/api/registry/entrances/{entranceId}/zmdt-statements'):
   ("Store the ЗМДТ statement of users as the GA adopted it — generated from the book as of asOf, for the year named, against the GA decision in force that adopted it (none named, or one not in force of this entrance, is a 400) — with its basis, basis hash, law and engine version. Append-only. By the manager or the board (403 to anyone else)", ['PM-REG-006', 'PM-SEC-004']),
 ('get', '/api/registry/entrances/{entranceId}/zmdt-statements/{year}'):
   ("The year's ЗМДТ statement task: the day it is due as the law holds it — the day the entrance's municipality sets, from law's table, else the national constant's; none while neither is sourced, and a note saying so; with the source it was read from — and the statements adopted for the year, read back from their stored basis. For the manager, the board and the controller, and — read-only, this and no other read — the municipality while the manager's record of its access is in force (403 to anyone else)", ['PM-REG-006', 'PM-SEC-001', 'PM-SYS-002']),
 ('get', '/api/registry/entrances/{entranceId}/common-parts'):
   ('The entrance\'s catalogue of common parts as it stands: each part common by nature (общи по предназначение) or by agreement, with its cost centre where one is named. Read by anyone holding a role in the entrance, as the sign-in says who is asking; anybody else is a 403', ['PM-ORG-008']),
 ('get', '/api/registry/entrances/{entranceId}/common-parts/history'):
   ('Every entry of the catalogue of common parts, corrected and withdrawn ones too, with who entered each and when. Read by anyone holding a role in the entrance; anybody else is a 403', ['PM-ORG-008', 'PM-SEC-004']),
 ('post', '/api/registry/entrances/{entranceId}/common-parts/seed'):
   ('Seed an empty catalogue with the defaults for the building type, all common by nature: roof, façade, stairwell, and the lift shaft WITH_LIFT. By the manager or the board; anybody else is a 403. A catalogue with entries is a 409', ['PM-ORG-008']),
 ('post', '/api/registry/entrances/{entranceId}/common-parts'):
   ('Enter a common part: its name (held once among the parts in force, else a 400), common BY_NATURE or BY_AGREEMENT, and its cost centre where one is named. By the manager or the board; anybody else is a 403', ['PM-ORG-008', 'PM-SEC-004']),
 ('post', '/api/registry/entrances/{entranceId}/common-parts/{partId}/entries'):
   ('Correct a common part — all its particulars restated — or withdraw it from the catalogue. Never edited: a new entry replaces the one in force, which is kept with who entered it and when. By the manager or the board; anybody else is a 403; a correction racing another is a 409', ['PM-ORG-008', 'PM-SEC-004']),
 ('post', '/api/registry/entrances/{entranceId}/container-applications'):
   ("Record an application to the municipality for waste containers — the GA decision in force that resolved it (none named, or one not in force of this entrance, is a 400), the number requested and the day it was filed (on or after the decision). Append-only. By the manager or the board (403 to anyone else)", ['PM-REG-007', 'PM-SEC-004']),
 ('post', '/api/registry/entrances/{entranceId}/container-applications/{applicationId}/acknowledgement'):
   ("Fill a container application's municipal acknowledgement slot — the municipality's reference and the day it acknowledged (on or after filing); once only (409 after). By the manager or the board (403 to anyone else)", ['PM-REG-007', 'PM-SEC-004']),
 ('get', '/api/registry/entrances/{entranceId}/container-applications'):
   ("The entrance's container applications, each with its decision, the number requested, the day filed, its status (SUBMITTED or ACKNOWLEDGED) and the acknowledgement. For the manager, the board and the controller (403 to anyone else)", ['PM-REG-007']),
 ('put', '/api/registry/entrances/{entranceId}/identifiers'):
   ("Enter the building's cadastral identifier and the entrance's own ЕИСЕС identification code and its municipality's EKATTE code (three Latin capitals and two digits, else a 400), each a trimmed text or left out (no format is checked of the first two: no rule gives one) — as the municipal filing names them. A field left out keeps what stands; nothing given is a 400. The code is unique across entrances: one another entrance holds is a 409, naming no entrance. By the manager or the board, as the sign-in says who is asking; anybody else is a 403. Every write is kept with who entered it and when; the answer is what now stands", ['PM-REG-003', 'PM-REG-004', 'PM-REG-006', 'PM-BOOK-005', 'PM-SEC-004']),
 ('put', '/api/registry/entrances/{entranceId}/parties/{partyId}/contact'):
   ("Enter a party's phone and e-mail, each a trimmed text or left out, as the municipal filing names a member of the management body's contacts; a party of another entrance is the same 404 as an unknown one. By the manager or the board, as the sign-in says who is asking; anybody else is a 403. Every write is kept with who entered it and when; contacts are never in a list other residents read", ['PM-REG-003', 'PM-BOOK-005', 'PM-BOOK-011', 'PM-SEC-004']),
 ('post', '/api/registry/entrances/{entranceId}/units/{unitId}/temporary-occupants'):
   ("Enter in the book a temporary occupant of a unit — a display name and the stay's first and last day (the last on or after the first); any stay, with no length cut-off; no identity number or address. By the manager or the board, as the sign-in says who is asking; anybody else is a 403. Never edited: a correction is a new entry naming the one it replaces, which then leaves the book", ['PM-BOOK-002', 'PM-BOOK-005', 'PM-BOOK-011', 'PM-SEC-004']),
 ('post', '/api/registry/entrances/{entranceId}/units/{unitId}/animals'):
   ('Record the animals kept in a unit — entered in the book by the manager or the board of the entrance, as the sign-in says who is asking; anybody else is a 403', ['PM-BOOK-005', 'PM-FEE-009']),
 ('post', '/api/registry/entrances/{entranceId}/units/{unitId}/absences'):
   ('File an absence declaration — the long-absence exemption — entered in the book by the manager or the board of the entrance, with the day the paper was handed in when it came in earlier (never after today, a 400); as the sign-in says who is asking; anybody else is a 403', ['PM-FEE-006', 'PM-FEE-007', 'PM-BOOK-005']),
 ('post', '/api/registry/entrances/{entranceId}/units/{unitId}/household/{memberId}/end'):
   ('Record or correct the day a resident left — their occupancy range closes — entered in the book by the manager or the board of the entrance, as the sign-in says who is asking; anybody else is a 403', ['PM-BOOK-008', 'PM-BOOK-005']),
 ('post', '/api/registry/entrances/{entranceId}/units/{unitId}/household/{memberId}/birth-month'):
   ("Enter a resident's month and year of birth, YYYY-MM, never the day and never after this month, so a child is counted for the management and maintenance charges from the period after their sixth birthday. By the manager or the board, as the sign-in says who is asking; anybody else is a 403. Never edited: a new entry replaces the one in force, which is kept with who entered it and when", ['PM-FEE-005', 'PM-BOOK-005', 'PM-SEC-004']),
 ('post', '/api/registry/entrances/{entranceId}/units/{unitId}/animals/{animalId}/end'):
   ('Record or correct the day an animal left the unit — entered in the book by the manager or the board of the entrance, as the sign-in says who is asking; anybody else is a 403', ['PM-BOOK-005', 'PM-BOOK-008']),
 ('get', '/api/registry/entrances/{entranceId}/book'):
   ('Read the Book of the Condominium as of a date — the id of each party beside the name, never an identity number; only the manager, the board and the controller of the entrance, as the sign-in says who is asking; the read says why, and is logged whether served or refused (403)', ['PM-BOOK-001', 'PM-BOOK-002', 'PM-BOOK-006', 'PM-BOOK-007', 'PM-BOOK-011']),
 ('get', '/api/registry/entrances/{entranceId}/book/extract'):
   ("The Book of the Condominium as of a date as an archival CSV, titled as not the approved template — the ministry-approved layout is not implemented; read by whoever may read the book, the read says why, and is logged whether served or refused (403)", ['PM-BOOK-001', 'PM-BOOK-002', 'PM-BOOK-006', 'PM-BOOK-007', 'PM-SEC-004']),
 ('get', '/api/registry/entrances/{entranceId}/book/access-log'):
   ("Export who read the entrance's book or was refused it, why and when — oldest first; read by whoever may read the book, and logged too", ['PM-BOOK-006', 'PM-BOOK-007']),
 ('post', '/api/registry/entrances/{entranceId}/book/disclosures'):
   ("Disclose the book to the Ministry of Interior on its lawful request — the request recorded with the requesting body, the officer's name and position, the legal basis with the request's reference and date, and the units, all or listed; the extract for those units, as of today in Sofia, is its answer and produced nowhere else; the manager and the board only (403), a missing field a 400 with nothing stored; append-only and logged",
    ['PM-SEC-003', 'PM-SEC-004', 'PM-BOOK-007']),
 ('get', '/api/registry/entrances/{entranceId}/book/disclosures'):
   ("The entrance's disclosures of the book to the Ministry of Interior, oldest first — for the manager, the board and the controller", ['PM-SEC-003', 'PM-BOOK-006']),
 ('get', '/api/registry/entrances/{entranceId}/binding-decisions'):
   ("The entrance's GA decisions, every one, oldest first, each with its day, its text, where it was taken, whether it was adopted and whether it is in force — what binds a new owner, user and occupant; read by those who hold a role in the entrance (403 to anyone else)",
    ['PM-ORG-012', 'PM-SEC-001', 'PM-SEC-002']),
 ('get', '/api/compliance/entrances/{entranceId}/deviations'):
   ("The entrance's documented deviations from a statutory precondition, each with the act it let through, oldest first — compliance reporting, for the manager, the board and the controller (403 to anyone else)",
    ['PM-SYS-006', 'PM-GOV-008']),
 ('get', '/api/compliance/entrances/{entranceId}/health'):
   ("The entrance's legal health on today in Sofia: six checks — overdue statutory tasks, internal rules in force, mandates past term, the technical passport, the fund's adequacy, the year's assembly — each MET, NOT_MET or UNKNOWN with its reason and rule, and the one number 'N of 6 met', with the rule catalogue's version and its legal sign-off state; for the manager, the board and the controller (403 to anyone else)",
    ['PM-SYS-008', 'PM-SYS-011', 'PM-GOV-016', 'PM-GOV-004', 'PM-MNT-005', 'PM-FUND-011', 'PM-GA-001', 'PM-GOV-008', 'PM-LAW-006']),
 ('get', '/api/compliance/risk-board'):
   ("A firm person's portfolio risk board on today in Sofia (professional deployment only, 409 self-managed): one row per entrance where they hold PMC_STAFF with the board delegated by the firm's checklist, each read alone — overdue statutory tasks (count, oldest due day, law and engine versions), office mandates whose last day is this calendar month or held past term, the fund-floor check of the tariff in force (BELOW, NOT_CHECKED or MET) and the debt fallen due in EUR minor units, any fact that cannot be read marked unknown — ranked lexicographically in that order, no weights and no figure across entrances; 403 to anyone holding it in no entrance",
    ['PM-PMC-011', 'PM-PMC-007', 'PM-PMC-014', 'PM-FUND-002']),
 ('get', '/api/compliance/entrances/{entranceId}/penalty-risks'):
   ("The entrance's penalty risk register on today in Sofia: one row per statutory obligation the compliance sweep tracks — whether it is overdue, the ЗУЕС penalty provisions RULES §6 maps it to (or none, unmapped), and its exposure: NOT_OVERDUE, UNMAPPED, AWAITING_VALUE while the fine range is unsourced, or RANGE in EUR minor units from the law module — every row noting the ranges must be verified; for the manager, the board and the controller (403 to anyone else)",
    ['PM-SYS-009', 'PM-GOV-008']),
 ('get', '/api/compliance/entrances/{entranceId}/filings'):
   ("The entrance's municipal filing tasks on today in Sofia — the first filing after an election and each change notice as its own task — with the election day, the due day as the sweep stored it (also the last day to act), the term in force on the election day (length, unit, source, confirmed or not), the ordinance's coming term with its start not set, the status (DUE, OVERDUE, FILED) and, for an open task, whether its packet is complete; open first, then by due day; for the manager, the board and the controller (403 to anyone else)",
    ['PM-REG-001', 'PM-REG-002', 'PM-REG-003', 'PM-REG-008', 'PM-GOV-008']),
 ('get', '/api/compliance/entrances/{entranceId}/filings/{taskId}/packet'):
   ("The packet of one open municipal filing task as of its election day: the building identifier, the form of management, the management body's members and contacts, the repair-fund contribution in force and the certified copy of the protocol (a stored PROTOCOL document, named by protocolDocumentId) — each present or named missing with its reason, complete only when all five are present; for the manager, the board and the controller (403 to anyone else), 404 for no open filing task",
    ['PM-REG-003', 'PM-REG-001', 'PM-REG-002', 'PM-GOV-008']),
 ('post', '/api/compliance/entrances/{entranceId}/founding-filings'):
  ("Record, with its evidence document, a step of the owners' association's filing after its founding meeting: the filing for entry in the municipal register, the receipt of the registration certificate (which raises the BULSTAT application task) or the BULSTAT application; each once, in that order, dated no later than today in Sofia; the step's task is met on that day. For the manager and the board (403 to anyone else), 400 for an incomplete or out-of-order step",
   ['PM-GOV-012']),
 ('get', '/api/compliance/entrances/{entranceId}/founding-filings'):
  ("The steps of the owners' association's filing recorded so far, in order, each as stored with its date, evidence document and basis, and the next step with its due day — from the term in law for the day it counts from; no due day for the certificate, which the authority issues; for the manager, the board and the controller (403 to anyone else)",
   ['PM-GOV-012', 'PM-SEC-001']),
 ('get', '/api/compliance/entrances/{entranceId}/obligations'):
   ("The entrance's compliance calendar: every statutory obligation with its due day, its state today, the role that owns it (the manager, the board where one stands, the control board for the cashbox audit, unless reassigned) and the evidence document named for it; for the manager, the board and the controller (403 to anyone else)",
    ['PM-MNT-006', 'PM-GOV-007', 'PM-GOV-008']),
 ('get', '/api/compliance/obligations/overdue'):
   ("The overdue obligations of every entrance whose calendar the caller may read, the longest overdue first; empty where they may read none",
    ['PM-MNT-006', 'PM-PMC-007', 'PM-GOV-008']),
 ('post', '/api/compliance/entrances/{entranceId}/obligations/{taskId}/records'):
   ("Reassign a calendar obligation to another role, name its evidence document (one stored for the entrance), or both; kept append-only with its basis, the latest of each in force; for the manager and the board (403 to anyone else), 404 for no such obligation, 400 for neither or an unknown document",
    ['PM-MNT-006']),
 ('post', '/api/compliance/entrances/{entranceId}/cashbox-reports'):
   ("File the control board's or the controller's report of a cashbox audit to the general assembly: the audit day (no later than today in Sofia), the period it covers (ending no later than the audit day), the findings and a document stored for the entrance in evidence; kept as filed with its basis, and the year's audit task met once the reports audited in that year reach the law's count; for the control board or controller in office on both the filing day and the audit day (403 to anyone else), 400 for an incomplete report",
    ['PM-GOV-007', 'PM-GOV-008']),
 ('get', '/api/compliance/entrances/{entranceId}/cashbox-reports'):
   ("The entrance's cashbox audit reports, by audit day, each with its period, findings, evidence document, filer and basis; for the manager, the board and the controller (403 to anyone else)",
    ['PM-GOV-007', 'PM-GOV-008']),
 ('post', '/api/compliance/entrances/{entranceId}/association-activity'):
   ("Record the management board's one answer for an ended year: did the association carry on any activity beyond чл. 25 ал. 1, with a document stored for the entrance in evidence; no records the year exempt under чл. 25 ал. 6, yes raises the year's reporting task (no due day); for the management board or the sole manager (403 to anyone else), 400 for a form with no association, an unended or already answered year or an incomplete answer",
    ['PM-REG-012']),
 ('get', '/api/compliance/entrances/{entranceId}/association-activity'):
   ("The association's years, answered or unanswered once ended, each exempt or with a reporting task that may be owed; for the manager, the board and the controller (403 to anyone else)",
    ['PM-REG-012']),
 ('get', '/api/compliance/entrances/{entranceId}/processing-register'):
   ("The records-of-processing register: every category of personal data the platform holds, each with its purposes, the catalogue rules behind each purpose and its legal basis — PENDING_COUNSEL on every one until counsel answers the owner-question it names; the same for every entrance, for its manager, board and controller (403 to anyone else)",
    ['PM-SEC-005', 'PM-SYS-006']),
 ('get', '/api/compliance/entrances/{entranceId}/notices'):
   ("The entrance's notices that an assistant capability was demoted, oldest first: the capability, the class before and after, the day, the releases corrected over the window and the threshold passed, the basis with its hash and versions, and when the asker marked it seen — for whoever may read the entrance's escalations: the manager or the board, or a firm's staff member where delegated (403 otherwise, naming PM-AI-011). Not a legal obligation: no due date, on no calendar. No email or SMS is sent",
    ['PM-AI-014', 'PM-SEC-001']),
 ('get', '/api/compliance/entrances/{entranceId}/escalation-notices'):
   ("The entrance's notices that an interaction was handed to its manager from the assistant, oldest first: the escalation's id and time, never what was asked, with the basis, its hash and versions — "
    "for whoever may read the entrance's escalations (403 otherwise, naming PM-AI-011). No email or SMS is sent",
    ['PM-AI-011', 'PM-SEC-010']),
 ('post', '/api/compliance/entrances/{entranceId}/notices/{noticeId}/seen'):
   ("Mark one demotion notice seen, by whoever may read it (403 otherwise; 404 for a notice not of this entrance): a 201 the first time, a 200 after, when the first mark stands. A row is added beside the notice, which is never edited",
    ['PM-AI-014', 'PM-SEC-004']),
 ('post', '/api/registry/entrances/{entranceId}/book/retention'):
   ("Anonymise residents' links to named persons and animals' passport numbers past their retention window — today in Sofia, irreversible; run by the entrance's manager and board only, and logged whether run or refused (403)",
    ['PM-BOOK-010', 'PM-BOOK-006', 'PM-BOOK-007', 'PM-GOV-008']),
 ('post', '/api/registry/entrances/{entranceId}/book/declarations'):
   ('File a declaration for entry in the book — by its declarant, pending the manager\'s approval, or recorded in their name by the manager, entered as filed; dated by the system, on the template in force',
    ['PM-BOOK-003', 'PM-BOOK-004', 'PM-BOOK-005', 'PM-BOOK-009']),
 ('get', '/api/registry/entrances/{entranceId}/book/declarations'):
   ("The entrance's declarations for the book — or one unit's — each with where it stands: ENTERED, PENDING the manager's approval, APPROVED or REJECTED; read by the manager, board and controller, and by an owner for a unit they hold (its unitId given), and logged whether served or refused (403)", ['PM-BOOK-009', 'PM-SEC-002', 'PM-BOOK-006', 'PM-BOOK-007']),
 ('post', '/api/registry/entrances/{entranceId}/book/declarations/{declarationId}/decision'):
   ("Approve or reject, with a reason, a declaration a resident filed online — by the entrance's manager or board only (403 to anyone else); a decision of its own, the filing untouched; one already answered or entered as filed is a 409", ['PM-BOOK-009', 'PM-BOOK-005', 'PM-SEC-004']),
 ('get', '/api/registry/entrances/{entranceId}/book/declarations/overdue'):
   ("Owners and users past their declaration deadline on a date — names only; read by the entrance's manager, board and controller, as the sign-in says who is asking, and logged whether served or refused (403)", ['PM-BOOK-003', 'PM-BOOK-011', 'PM-BOOK-006', 'PM-BOOK-007']),
 ('post', '/api/registry/parties'):
   ("Register a party — a person or company that can hold a title — in an entrance, whose book alone may name them, by the deployment's administrator, or by the manager or the board of that entrance, as the sign-in says who is asking; anybody else is a 403", ['PM-BOOK-002', 'PM-BOOK-005', 'PM-BOOK-011', 'PM-SEC-001']),
 ('get', '/api/registry/parties/unattached'):
   ("The parties registered in no entrance that the start-up tie could not resolve (#451) — each by id, with the entrances its mandates show it in: none, or more than one; no name, identity number or address. The deployment's administrator only, as the sign-in says who is asking; anybody else is a 403", ['PM-BOOK-002', 'PM-BOOK-011', 'PM-SEC-001']),
 ('post', '/api/registry/entrances/{entranceId}/units/{unitId}/titles'):
   ('Record a title to a unit — effective-dated, with its share, naming a party of the entrance (one of another entrance is answered as unknown, 400) — entered in the book by the manager or the board of the entrance, as the sign-in says who is asking; anybody else is a 403, the owner themself included', ['PM-ORG-005', 'PM-ORG-011', 'PM-BOOK-005', 'PM-BOOK-011']),
 ('get', '/api/registry/entrances/{entranceId}/owners'):
   ("The owners and users of an entrance's units as of a date — each party's id beside the name, never an identity number; read by the entrance's manager, board and controller, as the sign-in says who is asking, and logged whether served or refused (403)", ['PM-ORG-011', 'PM-BOOK-011', 'PM-BOOK-006', 'PM-BOOK-007']),
 ('get', '/api/registry/me/units'):
   ("The units the person signed in holds or lives in on a date — their own titles (owner or user) and, as occupant (OCC), the units the book's household says they live in, one row per unit and role; each with the entrance's label, the unit's designation and type, and for a title their own share and the ideal parts that share stands for (absent for an occupant); no co-owner, name, identity number or address. The party is the one the sign-in is tied to, never a parameter; nobody asking is a 401, a login tied to no party gets an empty list", ['PM-ORG-011', 'PM-ORG-005', 'PM-SEC-002', 'PM-SEC-001', 'PM-BOOK-011']),
 # ---- assembly
 ('post', '/api/assembly/entrances/{entranceId}/assemblies'):
   ('Convene a general assembly as a draft — by the signed-in holder of the office stated (board, manager, control board), in force today; urgency is recorded with its justification; a date no notice could be in time for is blocked',
    ['PM-GA-002', 'PM-GA-004', 'PM-GA-005', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda'):
   ('Put an item on the agenda, bound to the majority the law has in force for its type — by the office that convened it (the convenor, or their successor in it); after posting it voids the notice; tagged, or not, as accepting the ballots of absent owners',
    ['PM-VOTE-004', 'PM-GA-006', 'PM-GA-017', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/removal'):
   ('Take the controller\'s report item, which the agenda template put there, off a draft or posted agenda — by the office that convened the assembly, saying why; the reason is kept, and a posted notice is void', ['PM-GOV-007', 'PM-GA-006', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/votes'):
   ("Record how an owner present at the sitting voted on an item — one row per unit they own, weighed by their title share of its ideal parts — or correct it by a reversal that says why; by whoever runs the assembly, as the sign-in says who is asking; anybody else is a 403. Sent under an Idempotency-Key: the same request again records nothing more and is answered with the votes it first made, even once the item has closed; the same key for another request is a 409",
    ['PM-VOTE-001', 'PM-VOTE-014', 'PM-ORG-005', 'PM-SEC-001', 'PM-SYS-014']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots'):
   ("Enter an absent owner's ballot on an item tagged for them whose sitting decided to hold absentee voting on it (otherwise a 409 naming PM-GA-017), after its sitting and by day 7 — from a handwritten-signed declaration, with its reference and the SHA-256 of its scan, or from the generated ballot document signed with a qualified electronic signature (signature QES, the document's SHA-256, the signature artefact attached as qes, base64, with the enterer's confirmation that its certificate names the owner): accepted only when the provider's validation reports a qualified signature over that hash, from an issuer on the EU trusted list, on a certificate valid at signing, signed within the absentee window, and the certificate's name is the owner's of record — anything less, or QES with nothing attached, is a 409 naming PM-GA-018, and with no provider configured a 503; the validation is kept beside the ballot, never the artefact; one row per unit they own, weighed by their title share; once per owner; an owner represented at the sitting is a 400; by whoever runs the assembly, as the sign-in says who is asking; anybody else, the owner included, is a 403. Sent under an Idempotency-Key: the same request again enters nothing more and is answered with the rows it first made, even once day 7 has passed; the same key for another request is a 409",
    ['PM-GA-017', 'PM-GA-018', 'PM-SEC-001', 'PM-SYS-014']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots/validation'):
   ("Validate a QES ballot without recording it, so that whoever enters it sees the certificate's name before confirming that it names the owner: the owner, choice, ballot document's SHA-256, day received and signature artefact (base64) of the record call, on a ballot that call would take. Answers the signer's name as the certificate states it, the provider, the signing time and the verdict of each of the four checks (ballot hash, qualified signature, signing time, signer's name), acceptable when all pass; nothing is stored. Nothing attached is a 409 naming PM-GA-018, and so is a caller from whom the owner's name of record is withheld, who is given no name; with no provider configured a 503. For whoever runs the assembly, as the sign-in says who is asking; anybody else, the owner included, is a 403. Each answered call is entered in the book's access log as the record call's read of the name is",
    ['PM-GA-018', 'PM-GA-017', 'PM-SEC-001', 'PM-SEC-004']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots/document'):
   ("The ballot document an absent owner signs with a qualified electronic signature for one choice on an item — the text the platform generates for that owner, sitting and choice, and its SHA-256, the hash the signature must be over; on an item tagged for absentee ballots, closed, whose sitting decided to hold absentee voting on it (otherwise a 409 naming PM-GA-017); for whoever runs the assembly, as the sign-in says who is asking; anybody else, the owner included, is a 403",
    ['PM-GA-018', 'PM-GA-017', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots'):
   ("How each absent owner voted on an item, ballot by ballot in the order entered — their choice for each unit, its weight and the declaration it came from; for the manager, the board and the controller only, as the sign-in says who is asking; anybody else, the owner whose ballot it is included, is a 403 naming PM-SEC-002, and every read is entered",
    ['PM-SEC-001', 'PM-SEC-002', 'PM-SEC-004', 'PM-GOV-008']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-merge'):
   ("Merge the absent owners' ballots on an item tagged for them into its tally, after day 7 — the votes in effect and every ballot against the majority the item was bound to, the absent owners' parts added to the represented share; stored once as a decision superseding the provisional one, with its own basis; entered even with no ballot, as an eligible item is FINAL only once merged; by whoever runs the assembly, as the sign-in says who is asking; anybody else is a 403 Sent under an Idempotency-Key: the same request again stores nothing more and is answered with the merge it first made, even though the item is merged; the same key for another request is a 409",
    ['PM-VOTE-013', 'PM-GA-017', 'PM-SEC-001', 'PM-SYS-014']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/decision'):
   ("Close an item at the opened sitting and store its decision, PROVISIONAL — the votes in effect tallied on ideal parts against the majority the item was bound to, on its own denominator, the result line to 2 decimals; no vote on the item after it; by whoever runs the assembly, as the sign-in says who is asking; anybody else is a 403 Sent under an Idempotency-Key: the same request again stores nothing more and is answered with the decision it first made, even though the item is closed; the same key for another request is a 409. The decision may state its term, a calendar date (statedTerm), stored with it and part of the request; no body states none. It may carry a fund spending mark (spending): the purpose — WORKS, PASSPORT_MEASURE or GA_PURPOSE — and a ceiling in EUR cents only where one was voted, more than nothing; stored with it, never edited, part of the request. It may carry a remission mark (remission): the units whose debt it remits, each once, each with a ceiling in EUR cents only where one was voted; stored with it, never edited, part of the request. It may carry a standing authorisation (standingAuthorisation) letting the management board decide urgent repairs and non-deferrable expenses without a further meeting: a cap in whole EUR cents, required and more than nothing, and the last day it is valid only where one was set, never before the sitting's day — a 400 otherwise; stored with it, never edited, part of the request On an item tagged for absentee ballots it may state that the sitting decided to hold absentee voting on it (absenteeHeld), recorded in the minutes; only then are absent owners' ballots entered and merged, and stating it on any other item is a 409 naming PM-GA-017.",
    ['PM-VOTE-002', 'PM-VOTE-011', 'PM-VOTE-012', 'PM-VOTE-014', 'PM-VOTE-016', 'PM-GA-025', 'PM-FUND-006', 'PM-DEBT-010', 'PM-VOTE-009', 'PM-SEC-001', 'PM-SYS-014', 'PM-GA-017']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/decision'):
   ("An item's stored decision — the majority applied, the tally on ideal parts, the represented share, the sitting, the result line to 2 decimals naming its denominator, the status on today's legal date — PROVISIONAL until day 7 after the sitting and the 30 days after the protocol's posting have closed, then FINAL — an item tagged for absentee ballots only once they are merged, then shown as the merged decision naming the one it supersedes — with each window's last day and the final day; never how each owner voted; for anyone holding a role in the entrance, as the sign-in says who is asking; anybody else is a 403, an item not closed a 404",
    ['PM-VOTE-011', 'PM-VOTE-013', 'PM-VOTE-016', 'PM-GA-023', 'PM-SEC-001', 'PM-SEC-002']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/votes'):
   ("How each owner voted on an item, row by row in the order recorded — corrections, what they reverse and whether a row is in effect; for the manager, the board and the controller only, as the sign-in says who is asking; anybody else is a 403 naming PM-SEC-002. Each row carries the owner's name beside the id, given by the book and entered in its access log once a read",
    ['PM-VOTE-014', 'PM-SEC-001', 'PM-SEC-002', 'PM-GOV-008', 'PM-BOOK-006', 'PM-BOOK-007', 'PM-BOOK-011']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/schedule'):
   ('Move the meeting — by whoever runs the assembly; blocked when no notice could be in time; a posted notice is void and the assembly a draft again. Moved to another day, every item is bound again to the majority and quorum rows in force on that day, each binding kept with its basis; refused when an item has no row in force then',
    ['PM-GA-004', 'PM-GA-006', 'PM-SYS-002', 'PM-GA-012', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-posting'):
   ('Record the posting act with its photograph — signed by whoever runs the assembly (the convenor, or their successor in the office), co-signed by an owner that day; the only way an assembly becomes NOTICED; refused when posted too close to the meeting',
    ['PM-GA-004', 'PM-GA-005', 'PM-GA-006', 'PM-GA-007', 'PM-SYS-013', 'PM-SEC-001', 'PM-AI-002']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-drafts'):
   ("The assembly's agent-drafted notices, newest first: those whose grounding cites the assembly, and those released for it. Each with when it was proposed, whether its text as drafted states everything a notice must (else what it lacks), and its release — who, when, the office and the hash of the exact content approved. For whoever runs the assembly in the office it was convened in; anybody else is a 403. Read only",
    ['PM-AI-002', 'PM-AI-010', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-drafts/{proposalId}'):
   ("The release screen of an agent-drafted notice: the draft, read through the agent's published proposals in the asker's scope, offered only once it states everything a notice must — the meeting's date and hour in Sofia, its place, every agenda item, who convenes it — in Bulgarian; a draft that lacks any is a 422 naming each lack. For whoever runs the assembly in the office it was convened in, while its notice is not posted; anybody else is a 403",
    ['PM-AI-010', 'PM-AI-002', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-releases'):
   ("Release an agent-drafted notice — as drafted, or edited: the release keeps who released it, when, the office held at that moment, the proposal and the hash it was drafted with, and the exact content approved with its hash. Validated as the release screen is (a 422 naming each lack); a draft of another kind is a 400, one already released a 409. The released notice is then posted by the posting act, which names the release; a posting of agent origin without one is refused by the database",
    ['PM-AI-002', 'PM-AI-010', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-posting'):
   ("Enter the day the assembly's protocol was posted (чл. 16 ал. 7), and the visible, publicly accessible place it was posted at — the notice that the minutes were drawn up; a new posting without its place is a 400 naming PM-GA-020. The time to seek annulment of its decisions runs from it, and the answer carries its last day (the law's number, in force on the posting's day). Once, on a day from the opened sitting's to today; by whoever runs the assembly, as the sign-in says who is asking; anybody else is a 403 Sent under an Idempotency-Key: the same request again enters nothing more and is answered with the posting it first made, even though it is entered; the same key for another request is a 409. Posting it announces the decisions: each one adopted gets its execution task, in the same transaction — a replay opens none",
    ['PM-GA-020', 'PM-GA-023', 'PM-GA-025', 'PM-SEC-001', 'PM-SYS-014']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-posting'):
   ("The assembly's protocol posting as entered: its day, the place it was posted at (absent on a posting entered before the place was asked), and the last day to seek annulment of its decisions (the law's number, in force on the posting's day). A protocol not yet posted is a 404. For the entrance's owners, users, manager, board, controller and cashier; anybody else is a 403",
    ['PM-GA-020', 'PM-GA-023', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/posted-notices'):
   ("What the law has posted at the entrance for everyone who lives there, newest assembly first: each assembly's invitation in force as posted (the day it was posted, the date and hour, place and full agenda it stated — a voided notice is not listed), and each protocol posting entered, newest first — an assembly's, or a paper decision's as its latest correction stands, with the paper protocol's reference (its day, its place, and the decisions it announced, those taken by that day only: agenda order, text, status — PROVISIONAL while absentee ballots await their merge, else ADOPTED, REJECTED or ANNULLED on the merge's outcome once merged, with mergedAfterPosting where the merge came after the posting day — the day taken and the term stated). No register, proxy, vote, tally, name, party id or ideal part. For the entrance's owners, users, occupants, manager, board, controller and cashier, as the sign-in says who is asking; anybody else is a 403 naming PM-SEC-001",
    ['PM-SEC-001', 'PM-SEC-002', 'PM-GA-004', 'PM-GA-006', 'PM-GA-017', 'PM-GA-020', 'PM-VOTE-013']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-archive'):
   ("Record where the paper original of the sitting's protocol is kept and who keeps it — both required, a 400 naming PM-DOC-007 without one. Each move is a new record; the latest stands, the earlier ones are kept. By the management board or the manager; anybody else is a 403. An assembly none of whose sittings opened has no protocol: a 409. Sent under an Idempotency-Key: the same request again records nothing more; the same key for another request is a 409",
    ['PM-GA-022', 'PM-DOC-007', 'PM-SEC-001', 'PM-SYS-014']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-archive'):
   ("Where the protocol's paper original is kept: the current record, its history oldest first, and missing true while none is recorded. Read as an assembly is; the custodian's name only to a reader of the offices, and each read that serves it is entered. No protocol (no sitting opened) is a 404",
    ['PM-GA-022', 'PM-DOC-007', 'PM-SEC-002', 'PM-SEC-004']),
 ('get', '/api/assembly/entrances/{entranceId}/execution-tasks'):
   ("The entrance's execution tasks, by due day — one per decision adopted, opened as its protocol was posted — a sitting's, or a paper decision's (then under the paper decision's id, its text the subject, no assembly or item named): the decision, its item's text, the term it states, the day it is to be executed by (that term, or the law's days from the posting) and how that was reached, with the catalogue and engine versions; where its execution stands today (RUNNING, or STAYED while a court's stay is in force — a challenge pauses nothing) and the acts of a court entered against it. The due day stays the posting's, stay or no stay. For anyone holding a role in the entrance; anybody else is a 403",
    ['PM-GA-024', 'PM-GA-025', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/execution-tasks/{taskId}/court-acts'):
   ("Enter a court's act against an execution task: a CHALLENGE filed, a STAY ordered, or the LIFTING of a stay (naming the stay it lifts) — the court, the case number and the day, no later than today; a stay is lifted once, on or after its order. Never edited. A challenge leaves the task RUNNING; a stay makes it STAYED from its order's day until it is lifted. By whoever runs the task's assembly — on a paper decision's task, by whoever may post its protocol (the manager, the board, the controller) — as the sign-in says who is asking; anybody else is a 403 Sent under an Idempotency-Key: the same request again enters nothing more and is answered with the act it first entered; the same key for another request is a 409",
    ['PM-GA-024', 'PM-SEC-001', 'PM-SYS-014']),
 ('get', '/api/assembly/entrances/{entranceId}/decisions/{decisionId}/expulsion'):
   ("The execution of a passed expulsion as recorded: the decision, the person it names, the written warning under чл. 45 ал. 2 ЗС (the day it was given, to whom, the stored document and its SHA-256) and the court filing (the day, the court, the case reference) with that warning attached. A decision that is not an expulsion is a 404. For anyone holding a role in the entrance; anybody else is a 403",
    ['PM-DEBT-005', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/decisions/{decisionId}/expulsion/warning'):
   ("Record the written warning under чл. 45 ал. 2 ЗС executing a passed EXPULSION decision (one tallied without the respondent's ideal parts): the day it was given — on or after the decision, no later than today — and a document stored for the entrance; it is addressed to the person the decision names. Once per decision, never edited. Any other decision is a 409 naming PM-DEBT-005. By whoever runs the decision's assembly; anybody else is a 403. Sent under an Idempotency-Key: the same request again records nothing more and is answered with the warning it first recorded; the same key for another request is a 409",
    ['PM-DEBT-005', 'PM-VOTE-006', 'PM-SEC-001', 'PM-SYS-014']),
 ('post', '/api/assembly/entrances/{entranceId}/decisions/{decisionId}/expulsion/filing'):
   ("Record the court filing executing a passed EXPULSION decision: the day, the court and the case reference — only once its written warning is on record, on or after the warning's day and no later than today, and answered with that warning attached; a filing before the warning is a 409 naming PM-DEBT-005. Once per decision, never edited. By whoever runs the decision's assembly; anybody else is a 403. Sent under an Idempotency-Key: the same request again records nothing more and is answered with the filing it first recorded; the same key for another request is a 409",
    ['PM-DEBT-005', 'PM-SEC-001', 'PM-SYS-014']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/proxies'):
   ('Appoint one\'s own proxy for an assembly, signed in as its principal — or, running the assembly, record a written authorisation handed over, with its SHA-256; agent, scope and form — a lawyer\'s authorisation with the lawyer\'s bar registration as stated and no notarisation, a household member as the book has them on the day of appointing and of the assembly; refused past the limit one person may represent, with the limit shown. Sent under an Idempotency-Key: the same request again registers nothing more and is answered with the proxy it first made, even once the assembly takes no more proxies or its agent is at the limit; the same key for another request is a 409',
    ['PM-GA-009', 'PM-GA-010', 'PM-GA-011', 'PM-SEC-001', 'PM-SYS-014']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/proxies'):
   ("List the proxies registered for an assembly — for anyone holding a role in the entrance: an owner, a holder of use, the manager, the board, the controller, the cashier; anybody else is a 403. The principal's and the agent's names go beside their ids to the manager, the board and the controller only — one ask of the book, entered in its access log once a read; withheld, the field is absent and nothing is entered", ['PM-GA-009', 'PM-SEC-001', 'PM-BOOK-006', 'PM-BOOK-007', 'PM-BOOK-011']),
 ('post', '/api/assembly/entrances/{entranceId}/petitions'):
   ('Open a petition to convene an assembly — by the signed-in owner, who signs it; anybody else is a 403', ['PM-GA-003', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/petitions/{petitionId}/signatures'):
   ('Sign a petition — the signed-in owner, for themselves, once; anybody else is a 403', ['PM-GA-003', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/petitions/{petitionId}'):
   ("Read a petition as weighed today — the share its signatories own against the threshold, or why it cannot be weighed — read as an assembly is: for anyone holding a role in the entrance; anybody else is a 403",
    ['PM-GA-003', 'PM-ORG-005', 'PM-ORG-011', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/petitions/{petitionId}/assembly'):
   ('The owners convene on their petition — once, by the signed-in signatory, when it is unlocked and the demand was not met', ['PM-GA-003', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/attendance'):
   ('Enter a person in the register of the sitting — an owner, or a registered proxy\'s representative; in person or by video; kept by whoever runs the assembly. Sent under an Idempotency-Key: the same request again enters nobody more and is answered with the line it first made — also on a later day, and with the line as it stands now; the same key for another request is a 409',
    ['PM-GA-012', 'PM-GA-016', 'PM-SEC-001', 'PM-SYS-014']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/attendance/{attendanceId}/identity-verification'):
   ('Record that a remote participant was reliably identified, and how — from then on their presence counts', ['PM-GA-016', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/attendance'):
   ("Read the register of the sitting — each line, whether it counts, and whom it makes present — for anyone holding a role in the entrance: an owner, a holder of use, the manager, the board, the controller, the cashier; anybody else is a 403. The attendee's name and the names of those the line brings go beside their ids to the manager, the board and the controller only — one ask of the book, entered in its access log once a read; withheld, the field is absent and nothing is entered", ['PM-GA-012', 'PM-GA-016', 'PM-SEC-001', 'PM-BOOK-006', 'PM-BOOK-007', 'PM-BOOK-011']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/quorum'):
   ('The quorum meter of the sitting the assembly is at — the share of all ideal parts its register makes present against that sitting\'s threshold in force, from when it may open, or why it cannot be weighed; and the sittings weighed so far — for anyone holding a role in the entrance: an owner, a holder of use, the manager, the board, the controller, the cashier; anybody else is a 403. Who owns the share behind a higher quorum is named to the manager, the board and the controller only',
    ['PM-GA-012', 'PM-GA-013', 'PM-GA-014', 'PM-GA-015', 'PM-ORG-005', 'PM-ORG-011', 'PM-SEC-001', 'PM-SEC-002']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/minutes/documents'):
   ("The notice, the attendance sheet, a ballot per item, the protocol and an extract per decided item — every one rendered from the one stored dataset the minutes are read from, so the protocol's agenda is the notice's byte for byte and nothing is typed twice. Read and entered as the minutes are: to the manager, the board and the controller only, anybody else is a 403; 404 while no sitting opened", ['PM-GA-026', 'PM-SEC-002', 'PM-SEC-004', 'PM-SYS-003']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/minutes'):
   ("What the minutes of the sitting that opened must record — its day, the place, the agenda, the register with the ideal parts each line brought and the represented share, each item's tally as closed and its decision — which of the six are missing, and whether none is. With each person's holding in it: to the manager, the board and the controller only, anybody else is a 403; 404 while no sitting opened. Each decision says whether the sitting decided to hold absentee voting on its item (absenteeHeld)", ['PM-GA-021', 'PM-ORG-005', 'PM-SEC-001', 'PM-SEC-002', 'PM-GA-017']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/sittings'):
   ('Weigh the quorum of the sitting the assembly is at, once, and open the assembly if it is met — by whoever runs it: the first not before the hour the notice stated, the postponed one an hour after the first fell short at the reduced share, the last on the following day at any share',
    ['PM-GA-012', 'PM-GA-013', 'PM-GA-014', 'PM-GA-015', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies'):
   ('List an entrance\'s assemblies, the one meeting latest first — each one\'s status, hour and the capacity it was convened in, read as one assembly is', ['PM-GA-002', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/years/{year}'):
   ('Whether the entrance held its general assemblies in a calendar year — a sitting opened on its quorum on a Sofia day of that year — how many against how many the law asks, and the first — read as an assembly is', ['PM-GA-001', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}'):
   ('Read an assembly with its agenda — for anyone holding a role in the entrance: an owner, a holder of use, the manager, the board, the controller, the cashier; anybody else is a 403. Once a sitting opened, the last day to draw up its minutes and whether they are overdue; until drawing up has its own record, the posting of the protocol stands for it. Once the notice is posted, how it was delivered: the posting act first, and the electronic sends recorded beside it', ['PM-GA-002', 'PM-GA-005', 'PM-GA-019', 'PM-SYS-007', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-sends'):
   ("Record that one of the assembly's notices was also sent electronically (EMAIL, PORTAL or SMS): when, and to how many — delivery evidence beside the posting act, never instead of it. Which notice: NOTICE (the default), the notice of the assembly, or PROTOCOL, its protocol's posting — the announcement of its decisions; any other is a 400. Only once that notice's posting act exists: before it, or a send dated before it (for the protocol, before its posting's day in Sofia), is a 409 and the assembly stays DRAFT; a send never changes the assembly's state. By whoever may record that posting act — the notice's by the one running the assembly, the protocol's by whoever runs it as they post it — as the sign-in says who is asking; anybody else is a 403. Sent under an Idempotency-Key: the same request again records nothing more and is answered with the send it first made; the same key for another request is a 409. Nothing is sent from here",
    ['PM-GA-008', 'PM-SYS-007', 'PM-PMC-018', 'PM-SYS-013', 'PM-SYS-014', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-deliveries'):
   ("The assembly's send history: every notice it posted, each with its delivery record — the posting act (its id, its day in Sofia, the instant where one is recorded, the place where one is named, who posted it) and the electronic sends recorded beside it. Each posting of its notice, oldest first — one the assembly voided by a later change too, marked not in force — then its protocol's posting. None while nothing is posted. Read as an assembly is; anybody else is a 403; an assembly not of this entrance is a 404",
    ['PM-PMC-018', 'PM-SYS-007', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/notice-sends'):
   ("Record that a paper decision's protocol posting was also sent electronically (EMAIL, PORTAL or SMS): when, and to how many — delivery evidence beside the posting act, never instead of it. Only once the posting is entered: before it, or a send before its day in Sofia, is a 409. By whoever may enter that posting (the manager, the board or the controller); anybody else is a 403. Sent under an Idempotency-Key: the same request again records nothing more and is answered with the send it first made; the same key for another request is a 409. Nothing is sent from here",
    ['PM-PMC-018', 'PM-SYS-007', 'PM-SYS-013', 'PM-SYS-014', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/notice-deliveries'):
   ("A paper decision's send history: its protocol's posting act with the electronic sends recorded beside it; none while it is not posted. Read as an assembly is; anybody else is a 403",
    ['PM-PMC-018', 'PM-SYS-007', 'PM-SEC-001']),
 ('post', '/api/assembly/entrances/{entranceId}/paper-decisions'):
   ("Record a decision the general assembly took on paper, from its protocol: the decision's text, the protocol's date (not in the future) and reference, where the paper original is kept and who keeps it, all required. Claims no sitting, tally or majority; it is never changed. Only the deployment's administrator, as the sign-in says who is asking; anybody else is a 403 naming PM-SEC-001. Sent under an Idempotency-Key: the same request again records nothing more and is answered with the record it first made; the same key for another request is a 409. The decision may carry a fund spending mark (spending): the purpose — WORKS, PASSPORT_MEASURE or GA_PURPOSE — and a ceiling in EUR cents only where one was voted, more than nothing. It may carry a remission mark (remission): the units whose debt it remits, each once, each with a ceiling in EUR cents only where one was voted. It may carry a standing authorisation (standingAuthorisation): a cap in whole EUR cents, required and more than nothing, and the last day it is valid only where one was set, never before the protocol's date — a 400 otherwise. It may state its term (statedTerm), the calendar date it is to be executed by. It may carry a delegation mark (delegation): the ideal parts in favour of delegating the executive powers to a professional manager, in percent of all of them, as a plain decimal string read exactly (a JSON number or a malformed string is a 400), more than nothing and at most 100 — checked against the law's delegation majority in force on the protocol's date; a mark that falls short, or a protocol dated before any such majority is in force, is a 422 naming PM-GOV-010 and nothing is recorded. A marked decision is answered as taken under the delegation item, so the firm's mandate can rest on it",
    ['PM-FEE-012', 'PM-GA-022', 'PM-DOC-007', 'PM-FUND-006', 'PM-DEBT-010', 'PM-VOTE-009', 'PM-GA-025', 'PM-GOV-010', 'PM-PMC-004', 'PM-SEC-001', 'PM-SEC-004', 'PM-SYS-014']),
 ('get', '/api/assembly/entrances/{entranceId}/paper-decisions'):
   ("List the decisions recorded from paper protocols, the latest protocol first — read as an assembly is; who keeps the paper original is named only to those who read the entrance's mandates; anybody else is a 403. A record a correction supersedes is left out, its correction standing in its place (supersedes and correctionReason name what it corrects and why); withSuperseded=true lists it too, as it was recorded, with supersededBy naming its correction",
    ['PM-GA-022', 'PM-DOC-007', 'PM-SEC-001', 'PM-SEC-002', 'PM-SEC-004']),
 ('post', '/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/corrections'):
   ("Correct a mis-recorded paper decision: a new record (decision, as for recording one) that supersedes it, with a reason, required — a 400 without one. The corrected record is never changed: it stays, read as superseded, and the published reads (whether it stands behind a charge, its marks, its announcement, the entrance's history) answer the correction in its place, saying the record was superseded. What was issued on it — a tariff version, a charge run — stays as issued; nothing is reissued or voided. A record is superseded once: a second correction of it is a 409 naming PM-SEC-004 (its correction is corrected in turn). Another entrance's or an unknown record is a 404. Only the deployment's administrator, as for recording one; anybody else is a 403 naming PM-SEC-001. Sent under an Idempotency-Key: the same request again records nothing more and is answered with the correction it first made; the same key for another request is a 409",
    ['PM-SEC-004', 'PM-FEE-012', 'PM-SEC-001', 'PM-SYS-014']),
 ('post', '/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/protocol-posting'):
   ("Enter the day a paper decision's protocol was posted, and the visible, publicly accessible place it was posted at — the notice that the minutes were drawn up, the act that delivers the decision (no electronic message stands for it); a posting without its place is a 400 naming PM-GA-020. The answer carries the last day to seek annulment (the law's number, in force on the posting's day, as for a sitting's posting). Once, on a day from the protocol's date to today; a second posting is a 409. By the manager, the board or the controller, as the sign-in says who is asking; anybody else is a 403. Sent under an Idempotency-Key: the same request again enters nothing more and is answered with the posting it first made; the same key for another request is a 409. Posting it announces the decision: it gets its execution task, in the same transaction, due on the term it states or the law's days from the posting's day — a replay opens none",
    ['PM-GA-020', 'PM-SYS-013', 'PM-GA-025', 'PM-SEC-001', 'PM-SYS-014']),
 ('get', '/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/protocol-posting'):
   ("A paper decision's protocol posting as entered: its day, the place it was posted at, and the last day to seek annulment. None entered is a 404. Read as an assembly is; anybody else is a 403",
    ['PM-GA-020', 'PM-SEC-001']),
 ('get', '/api/assembly/entrances/{entranceId}/paper-decisions/reads'):
   ("Read the log of who read a paper decision's custodian, oldest first: each entry's party and login, when, its outcome and rule, and whether it read a custodian or this log — never a name. Only the manager, the board and the controller; this read is itself entered in the log, and is among what it returns. An owner, the administrator, anybody else, and any read with sign-in switched off is a 403 naming PM-SEC-002, and enters nothing",
    ['PM-SEC-001', 'PM-SEC-002', 'PM-SEC-004', 'PM-GOV-008']),
 # ---- identity
 ('get', '/api/identity/me'):
   ("Who is asking — the login's subject and the registered party it is tied to, or none; a 401 with no token. Who, never what they may do", ['PM-SEC-001']),
 ('get', '/api/identity/deployment'):
   ("The deployment's mode — SELF_MANAGED (an owner-manager, no company) or PROFESSIONAL (a firm) — and the features it switches on beyond the statutory ones, which both have: PROFESSIONAL_MANAGER, the firm's mandate and its register entry. Any signed-in user; nothing personal", ['PM-PMC-014']),
 ('post', '/api/identity/logins'):
   ("Tie a login of the api's own issuer to a registered party — only the deployment's administrator, as the sign-in says who is asking; anybody else is a 403. On the record, refusals too", ['PM-SEC-001', 'PM-SEC-004']),
 ('post', '/api/identity/logins/untie'):
   ("Untie a login — only the deployment's administrator; an issuer may be named to clear what a changed issuer URL left. On the record, refusals too", ['PM-SEC-001', 'PM-SEC-004']),
 ('get', '/api/identity/entrances/{entranceId}/mandates'):
   ("Every mandate in force in an entrance on a date, and how each stands — in term, an election due and by when, or acting past term and since when. Read by the entrance's manager, board and controller and by the administrator (403 otherwise). Each office-holder's id, and beside it the name to the book's readers only — the manager, the board and the controller — entered in the book's access log; the administrator gets the ids. Which board member chairs the board is marked. The remuneration the GA set for each office, with its decision — 0 where it resolved to pay nothing; absent where none is recorded (not set). For the manager and each board member, the day their election is due by — the mandate's own expiry — and the calendar days left to it from today in Sofia, negative once past. No task is stored or sent", ['PM-BOOK-006', 'PM-BOOK-007', 'PM-BOOK-011', 'PM-FUND-004', 'PM-GOV-004', 'PM-GOV-005', 'PM-GOV-008', 'PM-GOV-015', 'PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/mandates'):
   ("Record a mandate of an entrance from its protocol — manager, board member, controller, cashier or the firm; only the deployment's administrator, as the sign-in says who is asking. A new manager or board ends the mandates it succeeds. A board member's mandate may be marked the chair of the board, one chair in force at a time (409 otherwise). It may carry the remuneration the GA set — EUR minor units per month or year and the decision; 0 is the GA's resolution to pay nothing. The firm's own mandate (PMC) is recorded only in a professional deployment — 409 naming PM-PMC-014 in a self-managed one — and on a passed decision of the delegation item in that entrance, kept on it — 409 naming PM-PMC-004 and nothing stored otherwise. The firm's mandate, as every mandate, has a last day — a 400 naming PM-PMC-006 without one — and nothing renews it; a term past the cap in force on its first day is recorded with a warning naming PM-PMC-006, never refused. On the record, refusals too", ['PM-FUND-004', 'PM-GOV-004', 'PM-GOV-010', 'PM-GOV-015', 'PM-PMC-004', 'PM-PMC-006', 'PM-PMC-014', 'PM-SEC-001', 'PM-SEC-004', 'PM-SEC-011']),
 ('post', '/api/identity/entrances/{entranceId}/mandates/board'):
   ("Record a management board elected as one act from its protocol — every member's mandate or none; only the deployment's administrator. An even number of members, or fewer than the law's minimum on the board's first day, is a 400 naming PM-GOV-003, and so is nothing stored; a member holding no title as owner or user is a 400 naming PM-GOV-006. One member may be marked the chair, and the remuneration the GA set given for every member. The board ends the mandates it succeeds. On the record, refusals too", ['PM-FUND-004', 'PM-GOV-003', 'PM-GOV-004', 'PM-GOV-006', 'PM-GOV-015', 'PM-SEC-001', 'PM-SEC-004', 'PM-SEC-011']),
 ('get', '/api/identity/entrances/{entranceId}/staff-assignments'):
   ("Every staff assignment of the entrance, past ones among them, earliest first — the firm's mandate it serves under, the firm, the person, the first day, the day it runs up to (none: while the firm's mandate is in force), the firm's written assignment and the day it ended. Read by the entrance's manager, board and controller (403 naming PM-PMC-007 otherwise, the administrator included). An assignment grants nothing by itself: PMC_STAFF is derived from it and the firm's mandate on the day asked", ['PM-PMC-007', 'PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/staff-assignments'):
   ("Record that the firm put one of its people on this entrance under its own mandate here, from the firm's written assignment — only the deployment's administrator (403 naming PM-PMC-007 otherwise), in a professional deployment only (409 naming PM-PMC-014). The person is never the firm itself; the assignment begins no earlier than the firm's mandate. Kept as recorded; on the record, refusals too", ['PM-PMC-007', 'PM-PMC-014', 'PM-SEC-001', 'PM-SEC-004']),
 ('post', '/api/identity/entrances/{entranceId}/staff-assignments/{assignmentId}/end'):
   ("Record the day a staff assignment ended, once (409 after), a day not in the future, with the firm's written act — only the deployment's administrator. From that day the person holds no PMC_STAFF in the entrance. On the record, refusals too", ['PM-PMC-007', 'PM-SEC-004', 'PM-SEC-011']),
 ('get', '/api/identity/entrances/{entranceId}/municipal-access'):
   ("Every municipal access of this entrance, ended ones among them, the latest recorded first — its id, the party given access, the first and last day, the end where one was recorded, the login that recorded it and when, and its status today in Sofia (ACTIVE, UPCOMING or ENDED). No name is looked up. Only the entrance's manager or board, as for recording one (403 naming PM-SEC-001 otherwise)", ['PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/municipal-access'):
   ("Record that a party — the municipality — may read this entrance's export from a first day through an optional last day — only the entrance's manager or board (403 naming PM-SEC-001 otherwise). Kept as recorded, with the login that recorded it. While it is in force the party holds MUN in this entrance only, which reads the adopted ЗМДТ statement of users and nothing else", ['PM-SEC-001', 'PM-REG-006', 'PM-SEC-004']),
 ('post', '/api/identity/entrances/{entranceId}/municipal-access/{accessId}/end'):
   ("Record the last day a municipal access runs, once (409 after) — only the entrance's manager or board. From the next day the party holds no MUN in the entrance. A row of its own: the access is never edited", ['PM-SEC-001', 'PM-SEC-004']),
 ('get', '/api/identity/entrances/{entranceId}/mandates/delegated-powers'):
   ("Every checklist of powers the general assembly delegated to a firm under its mandate in the entrance, earliest first — the mandate, the day it is in force from (until a later checklist of the same mandate), the powers (each an action of the policy's matrix) and the GA decision. Read by whoever reads the entrance's mandates (403 otherwise)", ['PM-PMC-005', 'PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/mandates/{mandateId}/delegated-powers'):
   ("Record the checklist of powers delegated to the firm under its mandate, in force from a day — only the deployment's administrator (403 otherwise), in a professional deployment only (409 naming PM-PMC-014). A power must be an action a firm's staff line of the matrix names and marked delegable by the law on that day — otherwise a 400 naming PM-PMC-017 and nothing stored; until counsel names a delegable act, every power is refused. A change is a new checklist from a later day (409 otherwise); nothing is edited. A firm's staff member may do an action only while its power is on the checklist in force that day", ['PM-PMC-005', 'PM-PMC-014', 'PM-PMC-017', 'PM-SEC-001', 'PM-SEC-004']),
 ('get', '/api/identity/entrances/{entranceId}/mandates/service-tiers'):
   ("Every tier of a firm's service catalogue the entrance's firm's mandates named, earliest first — the mandate, the day it is in force from (until a later tier of the same mandate), the tier's name and its services, each with the kind and class of item it covers and a response or resolution target in hours or Sofia calendar days, as the contract states it. Read by whoever reads the entrance's mandates (403 otherwise)", ['PM-PMC-012', 'PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/mandates/{mandateId}/service-tiers'):
   ("Record the tier of the firm's service catalogue its mandate names, in force from a day, with each service's target — contractual, stored as stated, never a legal number. Only the deployment's administrator (403 otherwise), in a professional deployment only (409 naming PM-PMC-014). A change is a new tier from a later day (409 otherwise); nothing is edited", ['PM-PMC-012', 'PM-PMC-014', 'PM-SEC-001', 'PM-SEC-004']),
 ('get', '/api/identity/entrances/{entranceId}/service-breaches'):
   ("The entrance's SLA breach report as at now: the firm's mandate in force today, the tier it names, and every open defect report or work order whose response or resolution target has passed (BREACHED) or passes within the next day (DUE_SOON) — so a breach is seen before the client raises it. Read by whoever reads the entrance's work orders (403 otherwise); empty in a self-managed deployment", ['PM-PMC-012', 'PM-PMC-014', 'PM-MNT-001']),
 ('get', '/api/identity/entrances/{entranceId}/mandates/refusals'):
   ("Every refusal to serve on the board recorded in an entrance, the earliest day first — the party, the day, the protocol and the statutory ground. Read by whoever reads the entrance's mandates (403 otherwise). Whether the GA accepted it is not said", ['PM-GOV-009', 'PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/mandates/refusals'):
   ("Record a refusal to serve on the board — the party, the day, the protocol and the ground; only the deployment's administrator, as a mandate is. Only on a statutory ground: reason LASTING_ILLNESS or PROLONGED_ABSENCE; none or any other is a 400 naming PM-GOV-009, and nothing is stored. Added, never changed. On the record, refusals too", ['PM-GOV-009', 'PM-SEC-001', 'PM-SEC-004']),
 ('get', '/api/identity/entrances/{entranceId}/mandates/firm-contract'):
   ("The firm's management contract in force in the entrance on a day — today in Sofia unless ?on=<day>: the firm's own mandate, its first and last day, the cap on its term in force on its first day, a warning naming PM-PMC-006 where it runs past that cap, and the legal note that automatic renewal is not applied. No firm's mandate in force that day, or a self-managed deployment, and none is given. Read by whoever reads the entrance's mandates (403 otherwise)", ['PM-PMC-006', 'PM-PMC-014', 'PM-SEC-001']),
 ('get', '/api/identity/entrances/{entranceId}/mandates/firm-onboarding'):
   ("The onboarding checklist of the firm managing the entrance on a day — today in Sofia unless ?on=<day>: the firm's own mandate in force and its items. The DATA_AGREEMENT item (PM-SEC-006) is open until the firm's data role (PROCESSOR or CONTROLLER) and the agreement's evidence document are both recorded, naming what is missing (DATA_ROLE, AGREEMENT); the last record made by that day stands. No firm's mandate in force that day, or a self-managed deployment, and there are no items. Read by whoever reads the entrance's mandates (403 otherwise)", ['PM-SEC-006', 'PM-PMC-014', 'PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/mandates/{mandateId}/data-agreement'):
   ("Record the firm's data role — PROCESSOR or CONTROLLER — and the evidence document of the corresponding agreement on the firm's own mandate, either still missing but never both (400 otherwise); only the deployment's administrator, as the register entry is. Any other office's mandate is a 400 naming PM-SEC-006; a self-managed deployment is a 409 naming PM-PMC-014. Added, never changed: the latest record is how it stands. No text of the agreement is generated. On the record, refusals too", ['PM-SEC-006', 'PM-PMC-014', 'PM-SEC-001', 'PM-SEC-004']),
 ('get', '/api/identity/entrances/{entranceId}/mandates/pm-registration'):
   ("How the register entry of the professional manager running the entrance stands on a day — today in Sofia unless ?on=<day>: VALID up to and including its last valid day, EXPIRED from the day after, MISSING where the firm's mandate carries none — EXPIRED or MISSING is the company profile's blocking banner. Beside it, the firm's liability insurance on that day: COMPLIANT, or NON_COMPLIANT naming each breach — GAP (a day without cover), LATE_CONCLUSION, LATE_SUBMISSION — with the policies that stand; the two terms are read from the law in force. With an entry, its renewal on that day: due on the valid-until, the last day to apply, the reminder stage in days before it, the term in force or the ordinance's coming one with its start not set. No firm's mandate in force that day, or a self-managed deployment, and no status is given. Read by whoever reads the entrance's mandates (403 otherwise). The register is not consulted online", ['PM-PMC-001', 'PM-PMC-002', 'PM-PMC-003', 'PM-PMC-014', 'PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/mandates/{mandateId}/pm-insurance'):
   ("Record a professional liability insurance policy on the firm's own mandate — insurer, policy number, first and last day of cover, the day concluded (not after today in Sofia) and the day submitted, if it was; only the deployment's administrator, as the register entry is. Any other office's mandate is a 400 naming PM-PMC-003; a self-managed deployment is a 409 naming PM-PMC-014. Added, never changed: a correction names the record it supersedes. On the record, refusals too", ['PM-PMC-003', 'PM-PMC-014', 'PM-SEC-001', 'PM-SEC-004']),
 ('post', '/api/identity/entrances/{entranceId}/mandates/{mandateId}/pm-registration'):
   ("Record the professional manager's entry in the register kept in the ЕИСЕС on the firm's own mandate — the trader's ЕИК, the registration number, the last day it is valid and, optionally, the day the certificate was received, from which the insurance term of PM-PMC-003 runs; only the deployment's administrator, as a mandate is. Any other office's mandate is a 400 naming PM-PMC-001; a self-managed deployment is a 409 naming PM-PMC-014. Added, never changed: a renewed certificate is a new entry that supersedes the last. On the record, refusals too", ['PM-PMC-001', 'PM-PMC-014', 'PM-SEC-001', 'PM-SEC-004']),
 ('get', '/api/identity/entrances/{entranceId}/association'):
   ("The owners' association's founding agreement as stored — name, seat, purpose, decision-making order, each body's composition and mandate, the founding owners with their ideal parts on the day agreed, the threshold then in force and the basis hash, the BULSTAT registration that stands (null while none is) and applicantEligible — false, with its reason naming PM-REG-005, while no BULSTAT is recorded; 204 where none is recorded. Read by whoever reads the entrance's mandates (403 otherwise)", ['PM-GOV-013', 'PM-REG-005', 'PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/association/document'):
   ("Generate the association agreement's document from the stored agreement — name, seat, purpose, decision-making order, each body's composition and mandate, the founders with their ideal parts — in Bulgarian only (400 for another language), laid out from the stored fields and no other clause, and keep it as evidence (an ASSOCIATION_AGREEMENT document of the agreement) with its SHA-256 hash: 201 when stored now, 200 with the document already stored when the agreement gives the same bytes. 409 naming PM-GOV-013 and the missing fields where the stored agreement lacks any; 404 where none is recorded. By the manager or the board, who record the association's founding evidence, each a registered person, its author (403 otherwise, the administrator included)", ['PM-GOV-013', 'PM-SYS-003', 'PM-GOV-012']),
 ('post', '/api/identity/entrances/{entranceId}/association/bulstat'):
   ("Record the association's BULSTAT registration — the ЕИК/BULSTAT code (9 or 13 digits with a valid check digit), the day registered (not before the agreement, not after today in Sofia) and the registering authority's reference, each required (400 otherwise); only the deployment's administrator, as the agreement is; 409 naming PM-REG-005 where no agreement is recorded. Added, never changed: a correction is a new entry that supersedes the last. On the record, refusals too", ['PM-REG-005', 'PM-SEC-001', 'PM-SEC-004']),
 ('post', '/api/identity/entrances/{entranceId}/association'):
   ("Record the owners' association's founding agreement — name, seat, purpose, decision-making order, its bodies' composition and mandate, the founding owners and the day agreed, each required (400 otherwise); only the deployment's administrator, as a mandate is. The founders' ideal parts as owners on that day, read from the registry, must reach the founding threshold in force then — short is a 422 naming PM-GOV-011, and nothing is stored. Only for an entrance managed as ASSOCIATION or GA+ASSOCIATION, once (409 otherwise). Added, never changed. On the record, refusals too", ['PM-GOV-011', 'PM-GOV-013', 'PM-SEC-001', 'PM-SEC-004']),
 ('post', '/api/identity/entrances/{entranceId}/mandates/{mandateId}/end'):
   ("Record the day a mandate ended — once; only the deployment's administrator. On the record, refusals too", ['PM-GOV-004', 'PM-SEC-001', 'PM-SEC-004', 'PM-SEC-011']),
 ('get', '/api/identity/entrances/{entranceId}/internal-rules'):
   ("Every version of an entrance's internal rules, the first one first, each with its text, the text's SHA-256, the protocol that adopted it and the day it is in force from; with ?on=<day>, the one in force that day alone, a 404 when there is none. Read by the entrance's owners, users, manager, board and controller and by the administrator; anybody else is a 403", ['PM-GOV-017', 'PM-SEC-001']),
 ('get', '/api/identity/entrances/{entranceId}/internal-rules/standing'):
   ("Whether an entrance's internal rules are missing on a day — today in Sofia unless ?on=<day>: missing when no version is in force that day, a version that begins later not yet governing; otherwise the version's number and first day. Never a 404 for a missing version. Read by whoever reads the versions; anybody else is a 403", ['PM-GOV-016', 'PM-SEC-001']),
 ('post', '/api/identity/entrances/{entranceId}/internal-rules'):
   ("Record the next version of an entrance's internal rules from the protocol that adopted it — only the deployment's administrator, as the sign-in says who is asking. In force from a day later than the last version's (409 otherwise) until the next one's; never edited or deleted. On the record, refusals too. It may say whether a notice at the entrance may list the units that owe; unsaid, it may not", ['PM-GOV-017', 'PM-SEC-001', 'PM-SEC-004', 'PM-DEBT-011']),
 # ---- policy
 ('get', '/api/policy/entrances/{entranceId}/subject-requests'):
   ("An entrance's data subjects' requests, each with the right invoked, the day received, the day it is due — the period in force that day, in Sofia calendar days, off a non-working day — the day answered and whether it was, or still open is, late. Read by the manager, the board and the controller (403 otherwise); every read is on the record", ['PM-SEC-007', 'PM-SEC-004']),
 ('post', '/api/policy/entrances/{entranceId}/subject-requests'):
   ("Record a data subject's request as received — ACCESS, RECTIFICATION, ERASURE or OBJECTION, the day received (not after today in Sofia) and its reference; by the manager or the board (403 otherwise). Added, never changed. On the record, refusals too", ['PM-SEC-007', 'PM-SEC-004']),
 ('post', '/api/policy/entrances/{entranceId}/subject-requests/{requestId}/answer'):
   ("Record the day a request was answered — once (409 otherwise), between its receipt and today; by the manager or the board. On the record, refusals too", ['PM-SEC-007', 'PM-SEC-004']),
 ('get', '/api/policy/entrances/{entranceId}/breaches'):
   ("An entrance's personal-data breaches, each with the moment detected, the moment it is reportable by — elapsed hours from detection, the number in force that day — the moment reported and whether it was, or still unreported is, late. Read by the manager, the board and the controller (403 otherwise); every read is on the record", ['PM-SEC-008', 'PM-SEC-004']),
 ('post', '/api/policy/entrances/{entranceId}/breaches'):
   ("Record a personal-data breach — the moment it was detected, which starts the clock (not in the future), and what happened; by the manager or the board (403 otherwise). Nothing is sent. Added, never changed. On the record, refusals too", ['PM-SEC-008', 'PM-SEC-004']),
 ('post', '/api/policy/entrances/{entranceId}/breaches/{incidentId}/report'):
   ("Record the moment a breach was reported to the supervisory authority — once (409 otherwise), between its detection and now; by the manager or the board. On the record, refusals too", ['PM-SEC-008', 'PM-SEC-004']),
 # ---- maintenance
 ('get', '/api/maintenance/entrances/{entranceId}/assets'):
   ("The entrance's asset register on today in Sofia: each lift, boiler, gas, electrical, water, fire-safety or other installation with its service contracts and inspections, each inspection with the compliance task its next-due day became, owed by the manager, in that task's state today; the building profile and the features it states present with no asset registered; compliant only with no lapse — never inspected, failed, past its next-due day, or, for a lift, no service contract with a licensed body in force; a fire-safety asset is judged besides on its evacuation signage, its escape routes kept clear and — unless its building's class is one the law exempts — its evacuation plan. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-006', 'PM-MNT-007', 'PM-MNT-008', 'PM-MNT-009', 'PM-MNT-010', 'PM-GOV-008']),
 ('post', '/api/maintenance/entrances/{entranceId}/assets/profile'):
   ("Record the entrance's building profile — whether it has a playground, a common green area and parking, all three stated (400 otherwise; 404 for an unknown entrance). The latest recorded stands; only a feature stated present may be registered as an asset, and a present one with none registered is listed as missing. Assets already registered stay. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-010']),
 ('post', '/api/maintenance/entrances/{entranceId}/assets'):
   ("Register an asset of the common parts — its type and what it is, and for a fire-safety asset optionally its building's class of functional fire hazard (400 otherwise, or for a class on any other type; 404 for an unknown entrance). A playground, common green area or parking only where the entrance's building profile states it present (400 otherwise). Its first inspection becomes a compliance calendar task due the day of registration, so an asset never inspected shows overdue; the first inspection recorded meets it. A camera (video surveillance of the common parts) only with its lawful basis, a general-assembly decision and its signage's stored document (400 otherwise, or for these on any other type; 404 for an unknown document), the decision one the assembly answers as passed and a footage retention held in force today by the law (409 otherwise — none is configured, so none is registered, never a default); it owes no inspection, and the platform stores no footage. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-008', 'PM-MNT-009', 'PM-MNT-010', 'PM-SEC-009']),
 ('get', '/api/maintenance/entrances/{entranceId}/access-requests'):
   ("The entrance's requests to owners for access to their unit, each with its unit's owners in force today (party ids only), its answer, escalation and any request to the mayor and the mayor's order, and its status today in Sofia — awaiting the answer, granted, refused, unanswered past its due day, escalated, the mayor's order due, overdue past its due day, or made. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-004']),
 ('post', '/api/maintenance/entrances/{entranceId}/access-requests'):
   ("Ask a unit's owners for access for works on the common parts: the work order and unit (404 if not the entrance's; 400 if the unit has no owner on record), the purpose — survey, design, measurement, construction or installation — the day notice was given (not after today) and its document, the day the answer is due and the day access is needed. No notice period is held, so the due day is the one stated (400 without it). By the manager or the board (403 otherwise). Never changed", ['PM-MNT-004']),
 ('post', '/api/maintenance/entrances/{entranceId}/access-requests/{requestId}/answer'):
   ("Record the owner's answer, once: granted, or refused with its reason (400 otherwise), on a day between the notice and today. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-004']),
 ('post', '/api/maintenance/entrances/{entranceId}/access-requests/{requestId}/escalation'):
   ("Escalate a request refused, or unanswered past its due day (400 otherwise), once: how it is escalated and its document. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-004']),
 ('post', '/api/maintenance/entrances/{entranceId}/access-requests/{requestId}/mayor-request'):
   ("Take a refusal of access to works the general assembly approved to the mayor, once (400 otherwise): the refusal record as a document, its day, the owners other than the unit's who signed it with the board — the count the law holds — and the day of the request with its document. The order is due the law's month from the request, rolled off a non-working day; a recommended answer, not confirmed by counsel. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-004']),
 ('post', '/api/maintenance/entrances/{entranceId}/access-requests/{requestId}/mayor-order'):
   ("Record the mayor's order on a refused access, once, after a request to the mayor (400 otherwise): its day, between the request and today, and its document. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-004']),
 ('get', '/api/maintenance/entrances/{entranceId}/violations'):
   ("The entrance's violation register: each record of works that impair the load-bearing structure or the architectural appearance, or seize common parts, with its unit if known, the day it was seen, its photos, the version of the internal rules in force that day (none when none was), and every change of its status — confirmed with the constative protocol, then remedied or referred. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-011']),
 ('post', '/api/maintenance/entrances/{entranceId}/violations'):
   ("Record a violation: its kind, what was seen, the day (not after today), at least one photo (evidence documents; 404 if not the entrance's) and the unit if known (404 if not the entrance's). The internal rules in force on that day are cited. Open until confirmed. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-011']),
 ('post', '/api/maintenance/entrances/{entranceId}/violations/{violationId}/steps'):
   ("Move a violation on, once per status: confirmed by its constative protocol (400 without it), then remedied or referred — never both, nothing after (400 otherwise), on a day between the last step and today. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-011']),
 ('get', '/api/maintenance/entrances/{entranceId}/shared-facilities'):
   ("The facilities the entrance holds as custodian, and those of other custodians whose share agreements name it — read through the agreement's grant, each read logged as a disclosure in the custodian's book. Each agreement: its purpose, the manager's statement whether the entrances are separate condominiums, its basis (each assembly separately, or one joint meeting with every entrance's representatives, who was present, their votes and the majority applied — a recommended answer, not confirmed by counsel), every entrance's share and decision, and an entrance whose representatives voted against flagged: binding effect unconfirmed. Read by the manager, the board and the controller (403 otherwise)", ['PM-ORG-010']),
 ('post', '/api/maintenance/entrances/{entranceId}/shared-facilities'):
   ("Hold a facility shared with other entrances as its custodian: an asset of the entrance's register (404 if not the entrance's) — a playground, green area or parking among them — and its name. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-010', 'PM-ORG-010']),
 ('post', '/api/maintenance/entrances/{entranceId}/shared-facilities/{facilityId}/agreements'):
   ("Record a share agreement for a facility the entrance holds: two or more entrances, shares summing to exactly 100%, each entrance's own assembly decision. A repair of a shared part between separate condominiums is decided by the joint meeting only (400 on a separate basis); a joint meeting seats an equal number of representatives per entrance and stands on the law's majority of those present, in force on its day (400 otherwise). By the manager or the board (403 otherwise). Never changed", ['PM-ORG-010']),
 ('get', '/api/maintenance/entrances/{entranceId}/tender-settings'):
   ("The entrance's own tender settings, each dated: the amount in EUR minor units above which an approval needs quotes, and how many. Practice, not statute — the entrance's numbers, not legal ones. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-013']),
 ('post', '/api/maintenance/entrances/{entranceId}/tender-settings'):
   ("Record a tender setting from a day: the threshold in EUR minor units (from 0) and the number of quotes needed above it (from 1; 400 otherwise). The latest effective on a day is in force; with none, no minimum applies. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-013']),
 ('get', '/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/tender'):
   ("A work order's tender, for comparison: its quotes from the lowest amount up, the setting in force today, how many more quotes an approval of the lowest still needs, and the approval once recorded with its basis hash, catalogue and engine version. Read by the manager, the board and the controller (403 otherwise; 404 for an unknown order)", ['PM-MNT-013']),
 ('post', '/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/tender/quotes'):
   ("Attach a quote: the contractor, the amount in EUR minor units (more than 0) and its evidence document (404 if not the entrance's); 409 once the tender is approved. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-013']),
 ('post', '/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/tender/approval'):
   ("Approve the tender, once (409 after): by the general assembly — a decision it passed (400 otherwise) — or by the board — its decision's reference and the evidence document of its minutes, only for works under a standing authorisation (400 otherwise) — choosing one of the order's quotes. Above the threshold of the setting in force today, 409 unless at least its number of quotes is attached. By the manager or the board (403 otherwise)", ['PM-MNT-013']),
 ('post', '/api/maintenance/entrances/{entranceId}/defect-reports'):
   ("Report a defect, as an owner or user of the entrance (403 otherwise): its location — a unit of the entrance (404 otherwise) or a named common part, one of the two — what it is, and at least one photograph (evidence's documents with a capture time; 400 otherwise, 404 if not the entrance's). Never changed", ['PM-MNT-014']),
 ('get', '/api/maintenance/entrances/{entranceId}/defect-reports/mine'):
   ("The caller's own defect reports — nobody else's — each with its status, its urgency class once triaged, the work order raised from it, the day it is due under the entrance's SLA in force on the day reported, and whether it is overdue. Read by owners and users (403 otherwise)", ['PM-MNT-014']),
 ('get', '/api/maintenance/entrances/{entranceId}/defect-reports'):
   ("The entrance's defect reports, as the reporter sees theirs, with who reported each. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-014']),
 ('post', '/api/maintenance/entrances/{entranceId}/defect-reports/{reportId}/triage'):
   ("Triage a report to an urgency class (EMERGENCY, URGENT or ROUTINE); the latest triage decides the SLA. By the manager or the board (403 otherwise); 409 once resolved", ['PM-MNT-014']),
 ('post', '/api/maintenance/entrances/{entranceId}/defect-reports/{reportId}/work-order'):
   ("Raise a work order from a report, once (409 after or once resolved), in the class given — the work order's own route follows (PM-MNT-001). By the manager or the board (403 otherwise)", ['PM-MNT-014', 'PM-MNT-001']),
 ('post', '/api/maintenance/entrances/{entranceId}/defect-reports/{reportId}/resolution'):
   ("Resolve a report, once (409 after): the SLA is measured to the day in Sofia it was resolved. By the manager or the board (403 otherwise)", ['PM-MNT-014']),
 ('get', '/api/maintenance/entrances/{entranceId}/defect-sla-settings'):
   ("The entrance's own SLA settings per urgency class, each dated: Sofia calendar days from the day reported to resolve. Practice, not statute — the entrance's numbers, not legal ones. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-014']),
 ('post', '/api/maintenance/entrances/{entranceId}/defect-sla-settings'):
   ("Record an SLA for an urgency class from a day, in calendar days (from 0; 400 otherwise). The latest effective on the day reported applies; with none, a report has no due day. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-014']),
 ('get', '/api/maintenance/entrances/{entranceId}/energy-programmes'):
   ("The entrance's energy-efficiency renovation programmes (state or EU): each application with the owners' association it stood on, its basis hash, catalogue and engine version, and every stage reached in order — application, audit, works, monitoring — with its day, evidence documents and, for the works, the linked work orders. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-012']),
 ('post', '/api/maintenance/entrances/{entranceId}/energy-programmes'):
   ("Open a programme application: the programme's name and reference, state or EU, the day filed (not after today) and at least one evidence document (404 if not the entrance's). Refused with 409 unless an owners' association is agreed and registered with BULSTAT by that day. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-012']),
 ('post', '/api/maintenance/entrances/{entranceId}/energy-programmes/{programmeId}/stages'):
   ("Record the next stage, once each and only in order — audit, then works, then monitoring (400 otherwise) — on a day between the last stage and today, with at least one evidence document (the audit report, the contract, the acceptance protocol, the monitoring report); the works may link the entrance's work orders (404 if not its). By the manager or the board (403 otherwise). Never changed", ['PM-MNT-012']),
 ('post', '/api/maintenance/entrances/{entranceId}/assets/{assetId}/contracts'):
   ("Record an asset's service contract — the contractor, from when and until when if it states an end; for a lift the licensed body's reference is required (400 otherwise). By the manager or the board (403 otherwise). Never changed", ['PM-MNT-007']),
 ('post', '/api/maintenance/entrances/{entranceId}/assets/{assetId}/inspections'):
   ("Record an inspection — its day (not after today in Sofia, not before the latest recorded), the inspector or body, the certificate (404 if not the entrance's), the outcome and the next-due day as the certificate states it; no statutory interval is held, so without one it is refused (400). A fire-safety asset also records its evacuation signage, its evacuation plan (refused, 400, for a building of a class the law exempts) and its escape routes kept clear, each with its evidence and the day it states. The next obligation becomes a compliance calendar task with its basis, basis hash, law and engine version; the previous inspection's task is met by this one. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-006', 'PM-MNT-007', 'PM-MNT-008', 'PM-MNT-009']),
 ('get', '/api/maintenance/entrances/{entranceId}/plan-summary'):
   ("What the entrance's owners and holders of a right of use see of its outstanding plans: the repair plan in force today in Sofia — its version, the decision that adopted it, the day, its years and its items, none before the first is adopted — and each work not completed, with only its description, class, state and the day it was raised; no actor, contractor, price history, earlier version or document. Reads only. Read by the entrance's owners and users (403 otherwise)", ['PM-ORG-012', 'PM-MNT-001', 'PM-SEC-001']),
 ('get', '/api/maintenance/entrances/{entranceId}/repair-plans'):
   ("The entrance's plan for repairs, reconstruction and conversion of the common parts: the version in force today in Sofia — the latest the general assembly adopted by then, none before the first — and each of its years with the plan's total in EUR minor units beside the budget adopted for that year and the fund's projected contributions, none where there is none; and every version adopted, never changed. Posts nothing. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-015', 'PM-FEE-013', 'PM-FUND-011', 'PM-GOV-008']),
 ('post', '/api/maintenance/entrances/{entranceId}/repair-plans'):
   ("Record the plan, or an amendment to it, as the general assembly adopted it — its passed decision by id (409 otherwise, and 409 if that decision already adopted a version), the day (not after today in Sofia, not before the version it amends), the years it covers, and its items, each with the common part, whether it is repair, reconstruction or conversion, the works' class, a year within the plan's and an estimate above zero in EUR minor units (400 otherwise). Stored as the next version, with its basis, basis hash, law and engine version. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-015', 'PM-MNT-001']),
 ('get', '/api/maintenance/entrances/{entranceId}/technical-passports'):
   ("The entrance's technical passports on today in Sofia: NONE without one; else the latest issued is VALID to the end of the validity it states — none encoded from the law — and EXPIRED after; each passport with the assembly decision that commissioned it, its issuer, document and measures, every measure with its deadline, fund estimate in EUR minor units and the compliance task it became, in that task's state today. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-005', 'PM-GOV-008']),
 ('post', '/api/maintenance/entrances/{entranceId}/technical-passports'):
   ("Record a technical passport the general assembly commissioned — its passed decision by id (409 otherwise), the issue day (not after today in Sofia), the issuer, the stored document (404 if not the entrance's), the validity it states if any, and its remedial measures, each with the deadline the passport states and a fund estimate above zero in EUR minor units (400 otherwise). Each measure becomes a scheduled compliance task, with its basis, basis hash, law and engine version. By the manager or the board (403 otherwise). Never changed", ['PM-MNT-005']),
 ('get', '/api/maintenance/entrances/{entranceId}/work-orders'):
   ("An entrance's work orders, oldest first: each with its class, the route the class decides on the day it was raised — the assembly cannot refuse (necessary), the manager under a standing authorisation (urgent), or the law's majority with its denominator (useful), none yet while counsel is asked (luxury) — its status and its history. Read by the manager, the board and the controller (403 otherwise)", ['PM-MNT-001', 'PM-VOTE-005', 'PM-VOTE-008', 'PM-VOTE-009', 'PM-GOV-008']),
 ('post', '/api/maintenance/entrances/{entranceId}/work-orders'):
   ("Raise a work order: what the works are and their class — NECESSARY, URGENT, USEFUL or LUXURY, required (400 otherwise); by the manager or the board (403 otherwise). A defect names the completed works it is a defect of (409 where they are not completed): raised within their warranty it is routed to their contractor — CONTRACTOR_WARRANTY, nothing from the fund; outside it, its class's route. Added, never changed", ['PM-MNT-001', 'PM-MNT-016']),
 ('post', '/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/assembly-decision'):
   ("Record the general assembly's decision on a work order, by its id: a passed decision approves it — a useful order only under its class's majority (409 otherwise), a luxury one under none yet (409); a decision against a necessary or urgent order escalates it, never closes it. An order taken under a standing authorisation is decided only by the decision on its own ratification item (409 otherwise): passed, ratified; against, escalated. A defect within warranty takes none (409). By the manager or the board", ['PM-MNT-001', 'PM-MNT-002', 'PM-MNT-003', 'PM-MNT-016', 'PM-VOTE-008']),
 ('post', '/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/completion'):
   ("Record that an order's works are completed — the contractor, the day (from the order's raising to today in Sofia, 400 otherwise) and the warranty the contract gives in whole months, and, optionally, the category of the works and the day they were commissioned (from completion to today) — once (409 otherwise). A warranty shorter than the law's least for the category, from commissioning, is recorded and warned of, never refused; with no commissioning day none is computed, the start being open (a recommended answer, not confirmed by counsel). Completed only for works approved, taken under a standing authorisation or owed under warranty (409). By the manager or the board (403 otherwise). Never changed", ['PM-MNT-016']),
 ('post', '/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/urgent-take'):
   ("Take urgent works under the standing authorisation of a general assembly decision, named by its id and in force today (409 naming PM-MNT-003 otherwise, or for any other class, or once taken): recorded as funded from the repair fund — no money is posted — and an item to ratify it is put before the next assembly, carried onto the agenda of the next draft. By the manager or the board (403 otherwise)", ['PM-MNT-003', 'PM-VOTE-009']),
 # ---- law
 ('get', '/api/law/version'):
   ('The rule catalogue and engine versions in force — the pair every computed record is stamped with', ['PM-SYS-010']),
 # ---- money
 ('post', '/api/money/charge-runs/preview'):
   ('Compute a charge run from a stated basis, metered consumption included — nothing is stored',
    ['PM-FEE-001', 'PM-FEE-010', 'PM-FEE-012', 'PM-FEE-017', 'PM-ORG-002', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/charge-runs/preview'):
   ("Compute a charge run from the entrance's registered units and the stated meter readings — nothing is stored; a fund contribution below the floor in force is a warning, in words and as fundFloor with the units below it; with no floor in force fundFloor says it was not checked", ['PM-FEE-001', 'PM-FEE-014', 'PM-FEE-017', 'PM-FUND-002', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/charge-runs'):
   ('Issue a charge run — stored with its basis, meter readings included, never altered afterwards. A period already billed is a 409; so is a unit whose fund contribution is below the floor in force on the legal date; so is, in a professional deployment, an entrance no fee sheet of which has reproduced to the cent through the dry-run (ADR-012 §7) — previews are never gated',
    ['PM-FEE-012', 'PM-FEE-014', 'PM-FEE-015', 'PM-FEE-016', 'PM-FEE-017', 'PM-FUND-002', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/charge-runs'):
   ("The periods the entrance has a charge run issued for, the newest first: each run's header, no amount and no person; for the manager, the board and the controller", ['PM-BOOK-012', 'PM-FEE-014', 'PM-SEC-002']),
 ('get', '/api/money/entrances/{entranceId}/charge-runs/{period}/headcount'):
   ("The units whose billed persons, in an issued period, are not the persons the book declares for it — nothing is changed; for the book's readers", ['PM-BOOK-012', 'PM-BOOK-006', 'PM-BOOK-007', 'PM-SEC-004']),
 ('get', '/api/money/units/{unitId}/statement'):
   ("The unit's itemised statement, showing how each number was derived — a metered line with its reading and item; a receivable that was a lev amount before the euro shows both amounts: the original stotinki, the rate as text and the euro cents it became. Each line carries its chargeLineId (what a credit or debit note names), the notes on it and what stands of it after them, the issued amount unchanged", ['PM-FEE-015', 'PM-FEE-016', 'PM-FEE-017', 'PM-FEE-018', 'PM-SEC-002']),
 ('get', '/api/money/units/{unitId}/arrears'):
   ("The unit's arrears, aged as of a date, with the day its oldest open debt fell due and how far its dunning has come", ['PM-DEBT-001', 'PM-DEBT-002', 'PM-DEBT-009', 'PM-SEC-002']),
 ('get', '/api/money/units/{unitId}/arrears-by-owner'):
   ("The unit's arrears split at each change of its owners, one block per owner period with what was charged, settled and is "
    "still owed for the debts dated in it — a debt stays with whoever owned the unit on its own date, a credit with the debt it "
    "settled; nothing is posted or moved. No day: the Sofia today. Read as the unit's arrears are", ['PM-DEBT-012', 'PM-SYS-004', 'PM-SEC-002']),
 ('get', '/api/money/units/{unitId}/open-debts'):
   ("The debts a payment valued on the date can settle, the oldest first, each with its date, the day it fell due and "
    "what is outstanding — the dates a payer can designate. Not the arrears of that date: a credit recorded after it has "
    "already closed its debt here, so for a past date this can show less than the arrears read", ['PM-DEBT-008', 'PM-DEBT-002', 'PM-SEC-002']),
 ('get', '/api/money/units/{unitId}/default-interest'):
   ("The unit's statutory default interest on its arrears up to a day (no day: the Sofia today), per charge and in total — "
    "each charge's unpaid remainder from the day after it fell due, a partial payment lowering the base from its value date — "
    "with its basis, basis hash, law and engine version; computed, never posted; a 409 naming PM-DEBT-006 while the law holds "
    "no rate, never a zero — read as the unit's arrears are", ['PM-DEBT-006', 'PM-DEBT-002', 'PM-SYS-004', 'PM-SEC-002']),
 ('get', '/api/money/entrances/{entranceId}/arrears'):
   ("The entrance's arrears as of a date in one read — every unit that owes, aged, largest first, each with the day "
    "its oldest open debt fell due and how far its dunning has come — and their total", ['PM-DEBT-001', 'PM-DEBT-002', 'PM-DEBT-009', 'PM-SEC-002']),
 ('get', '/api/money/entrances/{entranceId}/arrears-notice'):
  ("What may be posted at the entrance about its arrears on a day (no day: the Sofia today): the designations of the units "
   "that owe, only where the internal rules in force permit it, else none — never a name, never an amount. Read as the "
   "entrance's arrears are", ['PM-DEBT-011', 'PM-SYS-004', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/fund-accounts'):
   ("Register the entrance's repair-fund account; opened in the manager's name, its holder must stand on a manager's or board member's mandate of the entrance that day, and the account stores it", ['PM-FUND-001', 'PM-FUND-004', 'PM-FUND-005', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/fund-accounts'):
   ("List the entrance's fund accounts — for the manager, the board, the controller and the entrance's owners; an owner reads them without the holder's party id or mandate", ['PM-FUND-001', 'PM-FUND-004', 'PM-SEC-001', 'PM-GOV-008', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/tariff-versions'):
   ("Record a tariff version — the lines and metered prices the entrance's assembly adopted, under a passed decision of "
    "the entrance (its protocol id), and the months it is in force; never altered, a changed tariff is a new version — "
    "for the manager and the board. A management or maintenance key other than per person rests on a passed "
    "running-cost split decision shown to meet the law's majority (keyDecisionId, else the version's own), or 409. A "
    "closed complex may instead rest the version on a clause (contractClause) recorded on its registered management "
    "contract in force on the first month's first day, kept with the contract's hash; any other entrance is a 400 "
    "(catalogue v1.10: the owner's assumption A3, released without legal sign-off)", ['PM-FEE-012', 'PM-ORG-006', 'PM-FEE-002', 'PM-FEE-003', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/tariff-versions'):
   ("The entrance's tariff versions, the latest begun first, each with its decision or contract clause and months — or, for a period, the "
    "one in force then: the latest begun by that month unless its own last month has passed", ['PM-FEE-012', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/budgets'):
   ("Record the entrance's annual budget for a calendar year — one line per charge kind (management, maintenance, the "
    "repair fund), each a budgeted income and expense in EUR minor units — under a passed decision of the entrance; one "
    "per year, never altered — for the manager and the board", ['PM-FEE-013', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/budgets/{year}/vs-actual'):
   ("The year's budget against the entrance's postings dated in that year — per charge kind, the income credited and the "
    "expense debited, each with its variance (actual less budget); a kind whose expenses money does not post yet "
    "(management, maintenance) says so — read as the fund is", ['PM-FEE-013', 'PM-GOV-008', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/annual-accounts'):
   ("Record the general assembly's approval of an ended calendar year's accounts, as the passed decision of the entrance "
    "that approved them: the year's postings per charge kind (income credited, expense debited) beside its budget where "
    "one is recorded, frozen with their basis; one per year, never altered — for the manager and the board",
    ['PM-FEE-013', 'PM-REG-011', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/annual-accounts/{year}'):
   ("The approved accounts of a year as the assembly approved them, and whether the year's postings still sum to them "
    "(`matchesLedger` false once a posting is dated into the year since) — read as the fund is",
    ['PM-FEE-013', 'PM-REG-011', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/monthly-reports/{month}'):
   ("Generate and archive an ended month's income and expense report from the entrance's journal — the income and "
    "expense lines by account, their totals, and each bank account and the cash box at the month's start and end — "
    "frozen with its basis and the hash that stamps it; one per month, never altered — for the manager and the board",
    ['PM-REG-009', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/monthly-reports/{month}/posting'):
   ("Record that a month's issued report was posted at a visible, publicly accessible place — the day (from its issue "
    "to today) and the place; once — for the manager and the board", ['PM-REG-009', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/monthly-reports/{month}'):
   ("A month's report as archived, its posting if recorded, and whether the month's postings still sum to it "
    "(`matchesLedger`) — read as the fund is", ['PM-REG-009', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/monthly-reports/{month}/corrections'):
   ("Record a documented correction of a month's issued report: the figures as the journal now holds them, stored as a "
    "new snapshot citing the one it supersedes, the reason, and the journals posted since that moved them; refused when "
    "nothing changed or a changed line no journal since explains — never an overwrite — for the manager and the board",
    ['PM-SYS-012', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/monthly-reports/{month}/export'):
   ("Re-export a month's report: the snapshot in force as stored — the original, or its latest correction — the same "
    "figures and hash on every export whatever the journal holds since — read as the fund is", ['PM-SYS-012', 'PM-SEC-002']),
 ('get', '/api/money/entrances/{entranceId}/monthly-reports/{month}/snapshots'):
   ("Every snapshot of a month's report, the original first, each correction with the snapshot it supersedes, its "
    "reason and the journals it cites — read as the fund is", ['PM-SYS-012', 'PM-SEC-002']),
 ('get', '/api/money/entrances/{entranceId}/income-expense-book'):
   ("The income and expenses book from one month to another: each month's figures as the journal holds them, beside "
    "the month's report where one is issued and whether they match it exactly — read as the fund is",
    ['PM-REG-010', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/fund/measures'):
   ("Record a remedial measure of the building's technical passport the fund is planned against — a code (the text a "
    "passport-measure disbursement names), a title, the planned year, the estimated cost in EUR minor units and the "
    "passport reference; one per code, never altered — for the manager and the board", ['PM-FUND-011', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/fund/adequacy'):
   ("The fund projected year by year, from this month to the last year a measure is planned for: the available balance, "
    "plus the tariff's billed fund contribution, less each measure's remaining cost; a year closing below zero is flagged "
    "underfunded with its gap, and the assumptions are stated — read as the fund is", ['PM-FUND-011', 'PM-FUND-009', 'PM-SEC-002']),
 ('get', '/api/money/entrances/{entranceId}/journal'):
   ("The entrance's double-entry journal from one date to another, both included — each journal whole, its legs "
    "summing to zero, with what wrote it where money knows; optionally only the journals that touch one account",
    ['PM-FUND-005', 'PM-PMC-008', 'PM-SEC-002']),
 ('get', '/api/money/entrances/{entranceId}/operating-account'):
   ("The operating account — its IBAN and holder, and what the ledger holds as paid into it, apart from the fund's "
    "account and the cash box; outflows are not recorded yet, and the response says so — read as the fund is", ['PM-FUND-004', 'PM-FEE-019', 'PM-GOV-008', 'PM-SEC-002']),
 ('get', '/api/money/entrances/{entranceId}/fund'):
   ('The repair and renewal fund — its balance, what is committed, and what is available net of committed but unpaid disbursements — for the manager, the board, the controller and the owners of the entrance; an owner reads it without the party ids', ['PM-FUND-004', 'PM-FUND-009', 'PM-GOV-008', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/fund/disbursements'):
   ('Sign off a disbursement from the repair fund, by the holder of its account, who is the sign-in — purpose WORKS, PASSPORT_MEASURE (naming the measure) or GA_PURPOSE; on a GA decision, or for WORKS as an emergency with its justification — one of the two',
    ['PM-FUND-006', 'PM-FUND-007', 'PM-FUND-008', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/fund/disbursements/{disbursementId}/pay'):
   ("Record that the fund's bank paid a signed-off disbursement — exactly its amount, once, on the bank's value date; by the party holding the fund's account, who is the sign-in",
    ['PM-FUND-007', 'PM-FUND-009', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/fund/disbursements/{disbursementId}/cancel'):
   ("Withdraw a signed-off, unpaid disbursement — by the party holding the fund's account, who is the sign-in, with the reason", ['PM-FUND-007', 'PM-FUND-009', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/fund/handover-statements'):
   ("Issue the repair fund's handover statement at a change of manager or management company — opening, received and paid out in the period, and closing, from the ledger, beside the bank's own balance and the difference; with the unpaid disbursements the incoming side inherits; stored as issued, with its canonical basis and that basis's hash, and the sign-in's party as who recorded it",
    ['PM-FUND-010', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/fund/handover-statements'):
   ("The entrance's fund handover statements as issued, newest first — a correction never hides the one it corrects; read as the fund is, an owner without the two parties, the recorder or the basis", ['PM-FUND-010', 'PM-GOV-008', 'PM-SEC-002']),
 ('get', '/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}'):
   ('A fund handover statement as it was issued — its canonical basis checked against the hash it was issued with; read as the fund is, an owner without the two parties, the recorder or the basis', ['PM-FUND-010', 'PM-GOV-008', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}/signatures'):
  ("One side signs a fund handover statement's basis hash through the provider-neutral signing port (ADR-015) — only the party the statement names on that side, signed in as that party; once a side; a signature over another hash is refused and not recorded; no signing provider configured is a 503; the statement reads SIGNED only with both sides", ['PM-FUND-010', 'PM-SEC-004']),
 ('get', '/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}/signatures'):
  ("A fund handover statement's signatures as recorded, and whether it is SIGNED by both parties or still only issued; read as the fund is, an owner without who signed", ['PM-FUND-010', 'PM-GOV-008', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}/paper-act'):
  ("The outgoing side signed the handover act on paper: recorded by the incoming party the statement names, or by the administrator, with the evidence document's reference and the statement's hash it covers. Once per statement, never changed. It counts as the outgoing side's signature for releasing the open-handover block on fund payments", ['PM-GOV-018', 'PM-SEC-004']),
 ('get', '/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}/paper-act'):
  ("A fund handover statement's paper act as recorded; read as the fund is, an owner without who recorded it; 404 when none", ['PM-GOV-018', 'PM-GOV-008', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/payments'):
   ('Record a payment — oldest debt first unless the payer designates one; the rule applied is stored',
    ['PM-DEBT-008', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/payments/{paymentId}'):
   ("A payment's allocation — the rule applied and what each debt received", ['PM-DEBT-008', 'PM-SEC-002']),
 ('post', '/api/rail/entrances/{entranceId}/units/{unitId}/payment-intents'):
  ("Initiate a payment from one's own unit into the entrance's fund account, through the sandbox rail only (ADR-007: no live provider until counsel answers) — by an owner, user or occupant of the unit; the destination is the entrance's fund account, never asked; the amount in whole euro cents, a fraction refused; 201 when recorded, 200 when the Idempotency-Key already holds this intent of this asker, 409 when it holds another or another person's; the sign-in stored as who initiated it",
   ['PM-SEC-001', 'PM-SEC-002', 'PM-PMC-007', 'PM-FEE-016']),
 ('post', '/api/money/entrances/{entranceId}/remissions'):
   ("Record a remission the general assembly decided — against a passed decision of the entrance (its protocol) whose remission mark names the unit — a 400 otherwise — and, where it voted a ceiling for the unit, with the unit's earlier remissions under that decision never past it — a 409; never more than the unit's open debt, settling the oldest debt first; a balanced journal debiting REMITTED, shown as a remission on the statement and the arrears — by the manager or the board, the sign-in stored as who recorded it",
    ['PM-DEBT-010', 'PM-SEC-001']),
 ('get', '/api/money/entrances/{entranceId}/common-income'):
   ("The entrance's common parts' income and its uses, newest day first, each with its amount, day, account, source or GA decision and its basis, basis_hash, law_version and engine_version as stored; who recorded it is not listed; read as the fund is, by the manager, the board, the controller and the entrance's owners",
    ['PM-FEE-020', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/common-income'):
   ("Record an income from letting or advertising on the entrance's common parts — LETTING or ADVERTISING, into one of the entrance's own accounts (OPERATING, REPAIR_RENEWAL or CASH), never a firm's; it cites its source, the letting or advertising contract, a passed GA decision of the entrance, or both — a 400 otherwise; dated never after today; a balanced journal crediting INCOME:COMMON_PARTS, kept with its basis, never edited — by the manager or the board, the sign-in stored as who recorded it",
    ['PM-FEE-020', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/common-income/uses'):
   ("Record a use of the common parts' income — only as a passed GA decision of the entrance decided it, cited with its purpose — a 400 otherwise; never more than the income credited by its day less every earlier use — a 409; a balanced journal debiting EXPENSE:COMMON_PARTS and crediting the account it was paid from, kept with its basis, never edited — by the manager or the board, the sign-in stored as who recorded it",
    ['PM-FEE-020', 'PM-SEC-001']),
 ('post', '/api/money/entrances/{entranceId}/charge-notes'):
   ("Issue a credit or debit note against an issued charge line of the entrance — the charge itself is never altered; the note states its reason, is dated on or after the charge and never after today, and is kept with its basis, never edited; a credit note never more than what stands of the line (as issued, plus its debit notes, less its credit notes) — a 409; a balanced journal of its own: a credit note settles the line's open debts oldest first and credits what was already paid to the unit's ADVANCE, a debit note raises a new debt dated on the note; in a professional deployment a debit note for an entrance no fee sheet of which has reproduced to the cent through the dry-run is a 409 (ADR-012 §7) — a credit note is never gated — by the manager or the board, the sign-in stored as who issued it",
    ['PM-FEE-014', 'PM-FEE-015', 'PM-SEC-001']),
 ('post', '/api/money/firms/{firmId}/invoices'):
   ("Issue a management-fee invoice of the firm to an entrance it manages that day — the condominium or its association — numbered in the firm's own series, gapless from 1 and separate from every entrance's documents; one balanced journal in the firm's own ledger (debit FIRM_RECEIVABLE, credit FIRM_MANAGEMENT_FEE_REVENUE), nothing posted to any entrance's journal; the amount as entered, no VAT applied until an accountant confirms it; kept with its basis, never edited; an entrance the firm does not manage, or a self-managed deployment, is a 409 — by the deployment's administrator, the sign-in stored as who issued it",
    ['PM-PMC-009', 'PM-PMC-014', 'PM-SEC-001']),
 ('get', '/api/money/firms/{firmId}/invoices'):
   ("The firm's own invoice series, in the order of its numbers — read by the deployment's administrator; empty in a self-managed deployment, which has no firm",
    ['PM-PMC-009', 'PM-PMC-014']),
 ('post', '/api/money/entrances/{entranceId}/dunning-steps'):
   ("Record a dunning step on a unit's open debt — REMINDER, FORMAL_NOTICE, DECISION, ART_410, in that order: a step "
    "whose predecessor is not on record in the unit's running escalation, or for a unit owing nothing on its day, is a 409; "
    "a DECISION cites a passed GA decision of the entrance, every other step a document the evidence module stores for it — "
    "a 400 otherwise — by the manager or the board, the sign-in stored as who recorded it; ART_410 is closed to a firm's staff", ['PM-DEBT-009', 'PM-SEC-001', 'PM-PMC-017']),
 ('get', '/api/money/entrances/{entranceId}/units/{unitId}/dunning-steps'):
   ("A unit's complete escalation history — each step, its day, its evidence, when and by whom it was recorded — "
    "read by the manager, the board and the controller", ['PM-DEBT-009', 'PM-SEC-002']),
 ('post', '/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates'):
   ("Issue a certificate of the unit's outstanding obligations, for use on sale — dated today in Sofia, signed by the "
    "sign-in's party, its figure the unit's arrears on that day frozen at issue, a later posting never changing it — by the "
    "manager or the board; the issue is logged", ['PM-DEBT-007', 'PM-SYS-004', 'PM-SEC-004', 'PM-PMC-017']),
 ('get', '/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates'):
   ("A unit's certificates of outstanding obligations, the latest first, each as issued — read as the unit's charges are, "
    "by its owner, the manager, the board and the controller; the read is logged", ['PM-DEBT-007', 'PM-SEC-002', 'PM-SEC-004']),
 ('get', '/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates/{certificateId}'):
   ("One certificate of outstanding obligations as issued — its frozen figure, its day, its signatory and what pins its "
    "basis; read as the unit's charges are, the read logged", ['PM-DEBT-007', 'PM-SEC-002', 'PM-SEC-004']),
 ('post', '/api/money/entrances/{entranceId}/units/{unitId}/enforcement-packets'):
   ("Issue a чл. 410 ГПК application packet for the unit in one call — the passed decision cited, its tally and the act of "
    "its announcement, and the itemised claim of its debts past due grouped by the debtor each is attributed to (the "
    "convention its charge run recorded and the registry's dated ownership, never today's owners), or one debtor's claim "
    "alone — frozen at issue, by the manager or the board; 409 without the announcement act, a passed decision, an owner "
    "or a claim; the issue is logged", ['PM-DEBT-003', 'PM-DEBT-004', 'PM-DEBT-012', 'PM-SYS-004', 'PM-SEC-004', 'PM-PMC-017']),
 ('get', '/api/money/entrances/{entranceId}/units/{unitId}/enforcement-packets'):
   ("A unit's чл. 410 ГПК packets, the latest first, each as issued — read as the entrance's arrears are, by the manager, "
    "the board and the controller; the read is logged", ['PM-DEBT-003', 'PM-SEC-002', 'PM-SEC-004']),
 ('get', '/api/money/entrances/{entranceId}/units/{unitId}/enforcement-packets/{packetId}'):
   ("One чл. 410 ГПК packet as issued — its frozen contents, its debtors named from the book (the serving entered in the "
    "book's access log), what pins its basis; the read is logged", ['PM-DEBT-004', 'PM-SEC-002', 'PM-SEC-004', 'PM-BOOK-007']),
 # ---- evidence
 ('post', '/api/evidence/entrances/{entranceId}/handover-packs'):
   ("Export the entrance's handover pack in one call — a zip of the book as of today in Sofia, the assembly's decisions "
    "and the stored protocols, every journal, the fund as it stands, the contracts on file and the compliance history, "
    "with a manifest hashing each file — each part read through its own module; stored with its basis hash, law and "
    "engine versions and who exported it. By whoever may read every part (the manager, the board, the controller); "
    "nothing commercial is consulted", ['PM-PMC-010', 'PM-BOOK-007', 'PM-SYS-004', 'PM-SEC-001']),
 ('get', '/api/evidence/entrances/{entranceId}/handover-packs'):
   ("The entrance's exported handover packs, oldest first — who exported each, when, of which day, its manifest and "
    "hashes: the audit trail of what was handed over; read by whoever may export one", ['PM-PMC-010', 'PM-SEC-001']),
 ('post', '/api/evidence/entrances/{entranceId}/case-files'):
   ("Export the case file of one matter — an arrears claim or an expulsion case (matter), of the entity its documents name "
    "(entityRef, <type>:<uuid>, e.g. the debtor's unit): a zip of every document of it, every version, oldest first, each "
    "byte for byte under a numbered name with its signature validation report beside it, and an index (number, date in "
    "Sofia, kind, title, file, SHA-256). By whoever reads every document and the arrears of the entrance (the manager, the "
    "board, the controller; 403 otherwise); 400 for an entityRef not <type>:<uuid>; 404 when the matter has no document. Each export is entered in an insert-only "
    "log — who, which matter, which documents, the hashes", ['PM-DOC-006', 'PM-DOC-008', 'PM-SEC-004']),
 ('post', '/api/evidence/entrances/{entranceId}/constative-protocols'):
   ("Draw the constative protocol of a recorded violation (violationId, from the maintenance register, still open): its "
    "text in Bulgarian only (language BG, or 400), stored as a CONSTATIVE_PROTOCOL document of the violation with the "
    "breach — who (breachingPartyId), what and when from the register, where (location). Its signatories are fixed that "
    "day by the governance in office: every member of the board, or, with no board, the manager and the law's number of "
    "owners or users (409 with neither). By the manager or the board (403 otherwise); 404 for no such violation",
    ['PM-DOC-003', 'PM-SYS-003']),
 ('get', '/api/evidence/entrances/{entranceId}/constative-protocols/{documentId}'):
   ("A constative protocol: who must sign it, the signatures recorded, and whether it is complete — read as the violation "
    "register is, by the manager, the board and the controller", ['PM-DOC-003']),
 ('post', '/api/evidence/entrances/{entranceId}/constative-protocols/{documentId}/signatures'):
   ("Sign a constative protocol as oneself — the sign-in's party, over the document's hash: a board member of a board's "
    "protocol; the manager, or an owner or user of the entrance that day, of a manager's (403 for anyone else). Once per "
    "person, and no more owners or users than the law's number (409); never changed. Returns the protocol, complete "
    "once every required signature is recorded", ['PM-DOC-003', 'PM-SEC-004']),
 ('post', '/api/evidence/entrances/{entranceId}/documents'):
   ("Upload a document (multipart: the file, its kind, the entity it belongs to as <type>:<uuid>): stored unchanged under "
    "its SHA-256 with its author — the sign-in's party — and the moment stored; a re-upload names the version it supersedes "
    "and is a new version, never an overwrite (409 if that version has a newer one). Of one of the typed kinds only (400 "
    "otherwise); a protocol with where its paper original is and who keeps it; a defect photo is an image with its capture "
    "time; a constative protocol with the breach as a JSON part `breach` (partyId, description, occurredAt, location — all "
    "four, or 400). By the manager or the board, of any kind; by an owner or user, only a defect photo of the entrance (403 "
    "otherwise). Larger than the deployment's limit is a 413, a media type it does not accept a 400. A signed document may "
    "come with its signature validation report: the validator's output file as part `signatureReport`, with "
    "signatureValidator, signatureValidatedAt and signatureResult — all four or 400; kept as sent with its hash, never "
    "validated or recomputed here",
    ['PM-DOC-001', 'PM-DOC-002', 'PM-DOC-004', 'PM-DOC-007', 'PM-DOC-008', 'PM-DOC-009', 'PM-MNT-011', 'PM-MNT-014']),
 ('get', '/api/evidence/entrances/{entranceId}/documents'):
   ("The entrance's documents, every version, oldest first — metadata only, filtered by entity and kind: every one for "
    "the manager, the board and the controller; for an owner or user only those they uploaded (403 for anybody else)",
    ['PM-DOC-001', 'PM-MNT-014']),
 ('get', '/api/evidence/entrances/{entranceId}/documents/{documentId}/content'):
   ("A document's bytes exactly as stored, as an attachment of its media type — the original, never a re-encoded copy; "
    "read as the list is (404 for one not among those the caller reads)", ['PM-DOC-009', 'PM-MNT-014']),
 ('get', '/api/evidence/entrances/{entranceId}/documents/{documentId}/signature-report'):
   ("The signature validation report stored with a document at upload, byte for byte, as an attachment — never a fresh "
    "validation; read as the document is (404 when there is none, or for a document not among those the caller reads)",
    ['PM-DOC-008']),
 # ---- agent
 ('post', '/api/agent/entrances/{entranceId}/ask'):
   ("Ask the entrance's assistant a question — by an owner, a holder of use, the manager, the board, the controller or the cashier (403 otherwise, naming PM-AI-006), as the sign-in says who is asking: the person it acts for is the token's issuer and subject, never the body. Answered from the entrance's own records only, read through their owners' reads as the asker: the statement of the unit named (unitId), or else of the asker's own units, and the internal rules in force today. A unit of another entrance is a 403 naming PM-AI-006 before anything is read; a unit the asker may not read is a 403 naming the read's rule; both are kept as evidence. A source the asker may not read on the way is said in the answer and kept. The model is off, so the question is not interpreted: a grounded answer (grounded true means only that records were read) is a fixed template listing the records it cites (sourceIds) and saying it does not interpret the question; nothing read is the fixed sentence that it is not in this building's records (grounded false). Every call is kept in agent.interaction. Every answer — and the body of a refusal (403) or failure (500) once kept — names its interactionId and carries the disclosure: that an automated assistant answers, in one fixed wording whose form is unconfirmed, and the route to hand the interaction to the manager",
    ['PM-AI-005', 'PM-AI-006', 'PM-AI-007', 'PM-AI-011', 'PM-SEC-002', 'PM-GOV-017']),
 ('post', '/api/agent/entrances/{entranceId}/escalations'):
   ("Hand one of one's own interactions with the assistant to the entrance's human manager, by the interactionId every answer carries in its disclosure — "
    "by whoever may ask the assistant there (403 otherwise, naming PM-AI-011), as the sign-in says who is asking. Another person's interaction is a 403 naming "
    "PM-AI-006; one not kept in this entrance is a 404. Once per interaction: the first is a 201, the same again writes nothing and is a 200 with the first escalation "
    "(created false). An escalated answer is counted in the capability's escalation rate per model version; an escalated refusal or failure is listed, not counted",
    ['PM-AI-011', 'PM-AI-006', 'PM-AI-014']),
 ('get', '/api/agent/entrances/{entranceId}/escalations'):
   ("The entrance's escalations from the assistant, open and closed, oldest first: the interaction, the capability, the asker's own question (never the answer they were told), who handed it on and when, when it was first marked read, "
    "and when and why it was closed — for the manager or the board, or a firm's staff member where the firm's checklist delegates it (403 otherwise, naming PM-AI-011). Every read is kept with the escalations it showed",
    ['PM-AI-011', 'PM-SEC-004', 'PM-PMC-005']),
 ('post', '/api/agent/entrances/{entranceId}/escalations/{escalationId}/read'):
   ("Mark one escalation read, by the manager or the board; not a firm's staff (403 otherwise, naming PM-AI-011; 404 for one not of this entrance): "
    "a 201 the first time, a 200 after, when that person's first mark stands. A row is added beside the escalation, which is never edited",
    ['PM-AI-011', 'PM-SEC-004']),
 ('post', '/api/agent/entrances/{entranceId}/escalations/{escalationId}/close'):
   ("Close one escalation with a reason, by the manager or the board; not a firm's staff (403 otherwise, naming PM-AI-011; 400 for no reason or one over 500 characters; 404 for one not of this entrance): "
    "once — a 201, and a 200 after, when the first close and its reason stand. The reason is stored sealed. A row is added beside the escalation, which is never edited",
    ['PM-AI-011', 'PM-SEC-004', 'PM-SEC-010']),
 ('get', '/api/agent/entrances/{entranceId}/interactions/{interactionId}/evidence'):
   ("One interaction's evidence as the log keeps it — the question asked, the prompt sent, the model's reply, the output and what was released — each opened "
    "and checked against the hash kept beside it; the records retrieved, the model, the basis with its hash, the catalogue (lawVersion) and engine versions, and who released the output and when, with the release's content hash and whether the text was corrected (no release, an empty list), all as stored; for the manager or the board (403 otherwise, naming PM-AI-007; no firm's staff line: the act is on no delegable list). "
    "One not kept in this entrance is a 404. Every attempt by a signed-in person is kept, append-only: who asked, which interaction, when, and how it was decided — served in its role, or refused citing its rule. A refused one shows nothing",
    ['PM-AI-007', 'PM-SEC-004']),
 ('post', '/api/agent/entrances/{entranceId}/processing-mode'):
   ("Record where the entrance's personal data may meet a model — EXTERNAL_EU, LOCAL_ONLY or OFF — in force from today in Sofia, with a reason, by the manager or the board, "
    "or a firm's staff member where the firm's checklist delegates it (403 otherwise, naming PM-AI-013), as the sign-in says who is asking. EXTERNAL_EU needs a model provider's "
    "processing agreement in force today (409 naming PM-AI-013) and, in a professional deployment, the firm's agreement with the condominium on file (409 naming PM-SEC-006). Added only",
    ['PM-AI-013', 'PM-SEC-006', 'PM-SEC-004']),
 ('get', '/api/agent/entrances/{entranceId}/processing-mode'):
   ("The entrance's processing mode in force today in Sofia — OFF when none is recorded, or when EXTERNAL_EU lacks an agreement in force — the mode last recorded for today, "
    "and every record in order: the role it was recorded in (never the login), from when and why. For the manager, the board or the controller, or a firm's staff member where delegated (403 otherwise)",
    ['PM-AI-013', 'PM-SEC-004']),
 ('post', '/api/agent/provider-agreements'):
   ("Record a model provider's processing agreement (GDPR art. 28) for the deployment — the provider, its locality (EXTERNAL_EU or LOCAL), the agreement's reference, the SHA-256 "
    "of the signed document, and its validity from validFrom to validTo (exclusive; none is open; validTo equal to validFrom withdraws it) — by the deployment's administrator only (403 otherwise). Added only: an agreement "
    "that ends is a new record with its end, and a provider stands as its latest record from on or before a day, so a record dated before the provider's latest is refused (409 naming PM-AI-013). No provider is chosen by the platform",
    ['PM-AI-013', 'PM-SEC-004']),
 ('get', '/api/agent/provider-agreements'):
   ("Every model provider's processing agreement the deployment recorded, in the order recorded — for the deployment's administrator only (403 otherwise)",
    ['PM-AI-013']),
 # ---- intake
 ('post', '/api/intake/entrances/{entranceId}/fee-sheet/profile'):
   ("Profile a sheet's columns — propose a mapping onto the domain fields, to confirm — by the manager or the board of the entrance, as the sign-in says who is asking (403 otherwise)",
    ['PM-ORG-002', 'PM-BOOK-002', 'PM-BOOK-005', 'PM-SEC-001']),
 ('post', '/api/intake/entrances/{entranceId}/fee-sheet/dry-run'):
   ("Dry-run a fee sheet — recompute every bill and compare it with the sheet's own figures — by the manager or the board of the entrance, as the sign-in says who is asking (403 otherwise)",
    ['PM-ORG-002', 'PM-FEE-014', 'PM-BOOK-005', 'PM-SEC-001']),
 ('post', '/api/intake/entrances/{entranceId}/fee-sheet/reproductions'):
   ("Record a go-live reproduction of a real fee sheet (ADR-012 §7): run the dry-run unchanged and append its whole report — the sheet's SHA-256, each unit's delta, "
    "who and when, the basis, catalogue and engine versions — whether it reproduced or not; by the manager or the board of the entrance, as the sign-in says who is asking (403 otherwise)",
    ['PM-FEE-014', 'PM-SEC-004', 'PM-BOOK-005', 'PM-SEC-001']),
 ('get', '/api/intake/entrances/{entranceId}/fee-sheet/reproductions'):
   ("Every recorded go-live reproduction of the entrance's fee sheets, newest first — by the manager or the board of the entrance, as the sign-in says who is asking (403 otherwise)",
    ['PM-FEE-014', 'PM-BOOK-005', 'PM-SEC-001']),
 ('get', '/api/intake/entrances/{entranceId}/fee-sheet/go-live'):
   ("The go-live verdict of the entrance, as the gate itself answers it (ADR-012 §7): whether this deployment holds real billing to it (PROFESSIONAL only), whether a covered sheet has reproduced to the cent, and which record opened it — by the manager or the board of the entrance, as the sign-in says who is asking (403 otherwise)",
    ['PM-FEE-014', 'PM-BOOK-005', 'PM-SEC-001']),
 ('post', '/api/intake/entrances/{entranceId}/imports'):
   ('Record a source-file import: run the dry-run and store its verdict and content hash — by the manager or the board of the entrance, as the sign-in says who is asking (403 otherwise)', ['PM-DOC-001', 'PM-BOOK-005', 'PM-SEC-001']),
 ('get', '/api/intake/imports/{id}'):
   ('Read an import record — its verdict, content hash and, when a commit or a revert was blocked, why — by the manager or the board of the entrance, as the sign-in says who is asking (403 otherwise)', ['PM-DOC-001', 'PM-BOOK-005', 'PM-SEC-001']),
 ('post', '/api/intake/imports/{id}/commit'):
   ('Ask for a reviewed import to be committed into the registry, by the manager or the board of the entrance of the import — the record names the party of the sign-in — units, households and owners; answers COMMITTING, '
    'and the record then reads COMMITTED or COMMIT_BLOCKED; '
    'what needs a declaration is returned for a person to record, never adopted',
    ['PM-ORG-001', 'PM-ORG-002', 'PM-DOC-001', 'PM-BOOK-002', 'PM-FEE-005', 'PM-FEE-008',
     'PM-ORG-011', 'PM-BOOK-011', 'PM-FEE-007', 'PM-BOOK-005', 'PM-SEC-001']),
 ('post', '/api/intake/imports/{id}/revert'):
   ('Ask for a committed import to be reverted wholesale, with its reason, by the manager or the board of the entrance of the import — the record names the party of the sign-in — answers REVERTING; the record then reads REVERTED or REVERT_BLOCKED', ['PM-DOC-001', 'PM-BOOK-005', 'PM-SEC-001']),
}

# Designed in A9, not built yet — method, path as designed, module, summary, rules. Never published.
PLANNED = [
 ('post', '/entrances/{entrance_id}/mandates', 'identity-org',
  'Record an election', ['PM-GOV-003', 'PM-GOV-004', 'PM-GOV-005']),
 ('post', '/assemblies/{assembly_id}/notice', 'assembly',
  'Generate the notice document and send the electronic notification beside the posting', ['PM-GA-008', 'PM-SYS-013']),
 ('post', '/agenda-items/{agenda_item_id}/votes', 'assembly',
  'Cast or record a vote', ['PM-GA-009', 'PM-GA-018', 'PM-VOTE-014', 'PM-ORG-005']),
 ('post', '/assemblies/{assembly_id}/protocol', 'assembly',
  'Draw up the protocol and announce it, starting the appeal clock',
  ['PM-GA-019', 'PM-GA-020', 'PM-GA-021', 'PM-GA-023']),
 ('get', '/charge-runs/{charge_run_id}', 'money',
  'Read a charge run and its basis', ['PM-FEE-014', 'PM-FEE-018']),
 ('post', '/units/{unit_id}/obligations-certificate', 'money',
  'Issue a dated certificate of outstanding obligations, for a sale', ['PM-DEBT-007']),
 ('post', '/entrances/{entrance_id}/arrears/{unit_id}/enforcement-packet', 'money',
  'Compose the чл. 410 packet: decision, proof of announcement, itemised claim',
  ['PM-DEBT-003', 'PM-DEBT-004', 'PM-DEBT-009']),
 ('get', '/entrances/{entrance_id}/compliance-tasks', 'compliance',
  'Statutory obligations due and overdue', ['PM-MNT-006', 'PM-SYS-011']),
 ('post', '/entrances/{entrance_id}/filings', 'compliance',
  'File with the municipality or ЕИСЕС; open until acknowledged', ['PM-REG-001', 'PM-REG-004', 'PM-REG-008']),
 ('get', '/documents/{document_id}', 'evidence',
  'Read a stored document and its hash', ['PM-DOC-001', 'PM-DOC-005']),
]

# Idempotent creates whose code answers 201 when it records and 200 when the key already holds the same act (ResponseEntity
# carries the status, so springdoc publishes only the create's). Each names the status whose body a replay repeats.
REPLAYED = {('post', '/api/rail/entrances/{entranceId}/units/{unitId}/payment-intents'): '201'}

TAGS = {
 'registry': 'Entrances, units, households, ownership, the Book of the Condominium. Owns ORG and BOOK.',
 'law': 'The rule catalogue and engine versions in force. Dated constants live in the pure `law` module.',
 'money': 'Charges, the fund, arrears. Owns FEE, FUND and DEBT.',
 'policy': "Who may do what (ADR-002), and the personal-data clocks: data subjects' requests and breaches. Owns SEC.",
 'maintenance': 'Work orders, their class and the route it decides; the technical passport and its measures; the repair plan and its amendments; the asset register and its inspections; requests to owners for access to their units; the violation register; energy-efficiency renovation programmes; tendering with quotes; defect reports from residents and their SLA. Owns MNT.',
 'rail': "Payment initiation into an entrance's own fund account (ADR-007): the platform never holds money; sandbox only until counsel answers.",
 'intake': "Importing a firm's existing records. Owns no rules — it enforces ORG and BOOK on the way in.",
}


def publish(raw):
    problems = []
    running = {(m, p): op for p, ops in raw['paths'].items() for m, op in ops.items()}
    for m, p in sorted(running):
        if len(p.split('/')) < 4 or p.split('/')[1] != 'api':
            problems.append(f'off-contract path: {m.upper()} {p} — every endpoint lives under /api/<module>/ (ADR-013 §2.4)')
    for key in sorted(running.keys() - RUNNING.keys()):
        problems.append(f'uncatalogued: {key[0].upper()} {key[1]} — add it to RUNNING with the rules it serves')
    for key in sorted(RUNNING.keys() - running.keys()):
        problems.append(f'stale: {key[0].upper()} {key[1]} is catalogued but does not run — remove it or move it to PLANNED')
    cited = [(f'{m.upper()} {p}', rules) for (m, p), (_, rules) in RUNNING.items()]
    cited += [(f'{m.upper()} {p}', rules) for m, p, _, _, rules in PLANNED]
    for op, rules in cited:
        if not rules: problems.append(f'no rules: {op} — every operation serves at least one rule')
        problems += [f'unknown rule: {op} cites {r}, absent from rules.json' for r in rules if r not in KNOWN]
    if problems: return None, problems

    for (method, path), status in REPLAYED.items():   # a replay answers the create's body with 200: one schema per status
        responses = running[(method, path)]['responses']
        responses.setdefault('200', {**responses[status], 'description': 'Already recorded under this Idempotency-Key — the same body, nothing done again'})
    for (method, path), op in running.items():
        summary, rules = RUNNING[(method, path)]
        module = path.split('/')[2]
        op['tags'] = [module]
        op['summary'] = summary
        op['x-rules'] = rules
        op['operationId'] = (method + path.removeprefix('/api').replace('/', '_')
                             .replace('{', '').replace('}', '').replace('-', '_'))
    raw.pop('servers', None)
    raw['info'] = {
      'title': 'domuvai api',
      'version': '0.1.0',
      'summary': 'Управление на етажна собственост по ЗУЕС',
      'description':
        'Generated from the running code (ADR-013): it states what runs, nothing more. Each '
        'operation names the rules it serves in `x-rules`. Operations designed but not built yet '
        'are listed in `tools/build_openapi.py` (PLANNED), not here.',
    }
    used = sorted({op['tags'][0] for op in running.values()})
    raw['tags'] = [{'name': t, 'description': TAGS.get(t, '')} for t in used]
    return raw, []


def canonical(node):
    """The same code always writes the same contract: springdoc lists a union's members in no fixed order (#1339), so
    each `oneOf`/`anyOf` is ordered by its members' own canonical text. A union's order carries no meaning."""
    if isinstance(node, dict):
        out = {k: canonical(v) for k, v in node.items()}
        for key in ('oneOf', 'anyOf'):
            if isinstance(out.get(key), list):
                out[key] = sorted(out[key], key=lambda m: json.dumps(m, sort_keys=True, ensure_ascii=False))
        return out
    if isinstance(node, list):
        return [canonical(v) for v in node]
    return node


def main():
    if not RAW.exists():
        print(f'NO RAW SPEC — {RAW} is written by OpenApiContractTest; run ./gradlew test (gate 1/9)')
        return 1
    spec, problems = publish(canonical(json.loads(RAW.read_text())))
    if problems:
        print('CONTRACT FAILURE — the catalogue and the running code disagree:')
        for p in problems: print(f'  {p}')
        return 1
    validate(spec)                       # fails loudly if the spec is not valid OpenAPI 3.1
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(spec, indent=2, ensure_ascii=False, sort_keys=True) + '\n')
    rules = {r for _, rs in RUNNING.values() for r in rs}
    print(f'OK  {len(RUNNING)} operations running · {len(spec["tags"])} modules · {len(rules)} rules cited · '
          f'{len(PLANNED)} planned · generated from the code (ADR-013) · valid OpenAPI 3.1')
    return 0

if __name__ == '__main__':
    sys.exit(main())
