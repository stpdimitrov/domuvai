package zues.law

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * @zues/law — the only place a legal number exists. ADR-001.
 *
 * No clock, no HTTP. Every lookup takes the legal date as an argument, so a
 * charge run cannot have its constants change mid-flight, and reproducing a past
 * charge means resolving the value in force on that date.
 */

/** YYYY-MM-DD, a Europe/Sofia calendar day (PM-SYS-004). */
typealias LegalDate = String

const val CATALOGUE_VERSION: String = "1.10"

/** Bumped whenever the pure functions change, so a receipt pins the code too. ADR-001 amendment. */
const val ENGINE_VERSION: String = "0.47.0"   // 0.47.0: the fund's floor from 2027-01-01 is 1% of the national minimum wage of EUR 660.00 (ПМС № 235/2026), so 6.60 a month; 6.21 before (PM-FUND-002) · 0.46.0: the non-working calendar gains Orthodox Good Friday to Easter Monday, by the Julian computus, and from 2017-01-01 the working day or days that stand in for a fixed holiday on a Saturday or Sunday; a deadline or a sitting landing on one rolls past it, and an ordinary assembly is not set on one (PM-SYS-005, PM-GA-014, PM-GA-004) · 0.45.0: before 2023-09-29 an absent unit pays the reduced share its tariff's decision set, as an exact part of a person (PM-FEE-006) · 0.44.0: an enforcement packet's basis carries its decision's text sealed under the entrance's key, never the words; a basis the one-off sealing re-stores from an older engine keeps the hash of the text it was written with (PM-SEC-010) · 0.43.0: a management-fee invoice's basis carries its description sealed under the billed entrance's key, never the words; a basis the one-off sealing re-stores from an older engine keeps the hash of the text it was written with (PM-SEC-010) · 0.42.0: a paper decision's basis carries its text sealed under the entrance's key, never the words (PM-SEC-010) · 0.41.0: a charge note's, a report correction's and a handover statement's basis carry a reason or an emergency's justification sealed under the entrance's key, never the words (PM-SEC-010) · 0.40.0: a share agreement's basis carries each representative's name sealed under the entrance's key, never the name; an inspection's and a passport measure's calendar tasks name no inspector or issuer (PM-SEC-010) · 0.39.0: a paper decision's basis carries who keeps its original sealed under the entrance's key, never the name (PM-SEC-010) · 0.38.0: the fund's floor is in force from 2026-01-01, 1% of the national minimum wage of EUR 620.20 (ПМС № 243/2025), so 6.21 a month; none before (PM-FUND-002) · 0.37.0: a charge whose decision states a term falls due on that day, rolled off a weekend or holiday to the next working day; where none is stated the payment term in force applies as before, and an arrear and its interest basis name which set the due day (PM-DEBT-001, PM-DEBT-002, PM-GA-025) · 0.36.0: an unposted assembly states the last Sofia day to post its ordinary notice, the inverse of the earliest meeting day under the law in force on the day of posting and never rolled off a weekend or holiday, or the last instant to post its urgent notice (PM-GA-004, PM-GA-005) · 0.35.0: the constative protocol of a breach is signed by every member of the board in office on the day it is drawn, or, with no board, by the manager and the law's number of owners or users, each a person other than the manager (PM-DOC-003) · 0.34.0: a video-surveillance asset of the common parts is registered only with its lawful basis, a passed general-assembly decision and its signage evidence, and with the footage retention the law row in force that day holds — none held, none registered (PM-SEC-009) · 0.33.0: the municipal-register filing of an association is due a number of days after its founding meeting, and its BULSTAT application a number of days after the certificate, each rolled off a non-working day (PM-GOV-012) · 0.32.0: a document is deleted once the retention period its kind has in force has passed since it was stored, never before a later date it was marked with; a kind with no period in force is kept (PM-DOC-005) · 0.31.0: a charge run counts a child for the management and maintenance charges from the period after the sixth birthday, read from the month of birth on record, the hand-set flag where none is; the basis names, per resident, which (PM-FEE-005) · 0.30.0: a fire-safety asset tracks its evacuation signage, evacuation plan and escape routes, each recorded with its evidence and due the day it states; an evacuation plan is not owed by a building of a class the law exempts (Ф1.3, Ф1.4); the extinguishers' most days between checks is a maximum, never rolled forward to a working day (PM-MNT-008) · 0.29.0: a lev amount dated before the euro converts at the fixed rate row, stotinki divided by the rate and rounded half up to the cent, integer in and out; one dated on or after the changeover is refused (PM-FEE-016) · 0.28.0: a charge run's basis names every dated law row it read — code, value as text, in-force-from, source, verified — collected from the reads, and a past run recomputes from those rows alone (PM-LAW-002, PM-FEE-014) · 0.27.0: the controller owes a cashbox audit in every calendar year a controller is in office, its task met by the controller's report (PM-GOV-007) · 0.26.0: an inspection due day counted from the law's interval, and an access answer due day counted from a held notice period, roll off a weekend or holiday (PM-SYS-005, PM-MNT-007, PM-MNT-008, PM-MNT-004) · 0.25.0: the 2027-H1 ECB reference rate, 2.90, so days from 2027-01-01 to 2027-06-30 bear interest (PM-DEBT-006) · 0.24.0: the firm's contract cap is read from чл. 19 ал. 8 from 2023-09-29, a longer term counted to the cap; a new manager is reminded of within the 3 months before the contract ends (чл. 19 ал. 9, from 2023-12-31); the municipal filing terms and the registration renewal's last day to apply are held under Наредба РД-02-20-1, their start open, and the renewal is reminded of before that last day (PM-PMC-006, PM-REG-001, PM-REG-002, PM-PMC-002) · 0.23.0: from 2026-01-01 the default interest rate is the ECB main refinancing rate on the half-year's first day (1 January or 1 July) plus 8 points, 1/360 of it a day; a half-year with no reference rate bears none (PM-DEBT-006) · 0.22.00.22.0: a repair of a part shared by entrances is decided by their joint meeting — an equal number of representatives per entrance, at least two thirds of those present; a facility's cost is split across its participating entrances by the agreement's shares before any per-unit split (PM-ORG-010) · 0.21.0: a fine range per paragraph of чл. 55–56в ЗУЕС, per natural person or legal entity where the paragraph splits it, with чл. 55 ал. 4's repeat tier; the register maps the municipal filings to чл. 56 ал. 2–3, the lapsed registration to чл. 55 ал. 4 with its repeat tier, and the missing insurance to чл. 56в (PM-SYS-009) · 0.20.0: a declared absence exempts only before 2023-09-29; from 2023-12-31 a unit used up to 30 days in the calendar year pays as for one person; a business unit with nobody registered pays as for one person times the multiple, and the multiple carries the decision that chose it (PM-FEE-006, PM-FEE-007, PM-FEE-010) · 0.19.0: a contract warranty shorter than the least the law sets for its category of works, from commissioning, is warned of; a refused access to approved works goes to the mayor, whose order is due one month after the request (PM-MNT-016, PM-MNT-004) · 0.18.0: a lift is first inspected 24 months after entering service, then every 12 months, and function-checked at its maker's interval or every 30 days; fire extinguishers are checked at most every 30 days; a check is its own kind of inspection beside the periodic one; a heating appliance is checked before each heating season (PM-MNT-007, PM-MNT-008, PM-MNT-009) · 0.17.0: every decision for which чл. 17 sets its own majority is its own item type — a right of use or change of purpose 100% of all parts; remitting or rescheduling debts at least 75%; advertising, technical installations, district heating, gas, water, electricity, EV charging, electing the board (manager), outsourcing maintenance more than 50%; the split of running costs at least 51%, all of all parts (т. 6–8 from 2023-09-29); letting common parts more than 50% of those represented (from 2009-05-01); absent owners vote in writing on the т. 4 and т. 6 types too (PM-VOTE-004, PM-VOTE-010, PM-GA-017) · 0.16.0: the quorum, the postponed quorum and the concentration rule are read on the assembly's legal date from the rows ДВ 82/2023 dates (67%/33% before, none before 2023-12-31 for the concentration); absent owners vote in writing only on items under чл. 17 ал. 2 т. 3–6 from 2023-12-31; the petitioners convene once 10 days from serving their demand have passed (PM-GA-003, PM-GA-012, PM-GA-013, PM-GA-015, PM-GA-017) · 0.15.0: an ordinary assembly meets on the eighth day after posting at the earliest and never on a statutory holiday, and its last sitting rolls off a weekend or holiday to the next working day (PM-GA-004, PM-GA-014, PM-SYS-005) · 0.14.0: a personal-data breach is reportable a number of elapsed hours after its detection (PM-SEC-008) · 0.13.0: a data subject's request is due a number of calendar days after its receipt (PM-SEC-007) · 0.12.0: a fine range per penalty provision, both ends dated, none while either is unsourced (PM-SYS-009) · 0.11.0: a statutory term counted in months, rolled off a non-working day as a term in days is (PM-REG-001, PM-SYS-005) · 0.10.0: statutory default interest walks the dated rate day by day (PM-DEBT-006) · 0.9.0: an expulsion is counted without the respondent's ideal parts, on both sides of the ratio (PM-VOTE-006) · 0.8.0: the fund's floor, a share of the minimum wage rounded up to the cent (PM-FUND-002) · 0.7.0: one owner's ideal parts are weighed as the quorum is, and a unit is voted whole within the rounding of every title of it, by every owner of it (PM-GA-015, PM-VOTE-011, PM-ORG-005) · 0.6.0: a petition is weighed as the quorum is, a unit capped, and whole when every owner signed (PM-GA-003, PM-ORG-005) · 0.5.0: a unit whose every owner is present is represented whole, and a vote against REPRESENTED counts it so (PM-GA-012, PM-VOTE-011) · 0.4.0: a unit voted whole counts whole against TOTAL (PM-VOTE-011) · 0.3.0: metered consumption lines (PM-FEE-017) · 0.2.0: a concierge line in maintenance (PM-FEE-011); a decision on every line (PM-FEE-003)

data class Constant(
    val code: String,
    val value: String,
    val inForceFrom: LegalDate,
    val source: String,
    val verified: Boolean,
    val rule: String? = null,
    val todoLegal: String? = null,
)

internal val CONSTANTS: List<Constant> = listOf(   // Rule: PM-LAW-007 — append-only: a new figure is a new dated row, never an edit
    Constant("EUR_BGN_RATE", "1.95583", "2026-01-01", "euro adoption", true),
    Constant("CHILD_AGE_NOT_COUNTED", "6", "2009-01-01", "чл. 51 ал. 2 ЗУЕС", true, rule = "PM-FEE-005"),
    Constant(
        "ABSENCE_EXEMPTION_DAYS", "30", "2009-01-01", "чл. 51 ал. 2 ЗУЕС", false, rule = "PM-FEE-006",
        todoLegal = "Confirm whether absence gives full exemption or a reduced share, and the exact day count.",
    ),
    Constant(
        // PM-FEE-007 — "MUST NOT apply it retroactively beyond the configured window." The
        // window is a policy number, not one the statute states, so it is unverified: the
        // value below is a placeholder counsel must confirm, never an asserted legal figure.
        "ABSENCE_DECLARATION_GRACE_DAYS", "30", "2009-01-01", "чл. 51 ЗУЕС", false, rule = "PM-FEE-007",
        todoLegal = "Confirm the grace window for filing an absence declaration after the absence " +
            "ends, and whether it is set by statute or by GA decision.",
    ),
    // PM-FEE-007 — from 31.12.2023 the declaration of time not using the unit is due 15 days from the change, as for
    // occupants (чл. 7 ал. 3 with ал. 2 т. 5 и 6). The 30 above has no basis in the text; it stays for earlier periods.
    Constant(
        "ABSENCE_DECLARATION_GRACE_DAYS", "15", "2023-12-31", "чл. 7 ал. 3 с ал. 2 т. 5 и 6 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24",
        false, rule = "PM-FEE-007",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: confirm the 15-day term from 31.12.2023. The book counts it from the change (REG-11, #1032).",
    ),
    // PM-FEE-006 — what a declared absence does to a unit's per-person share, by period (recommended answer of 2026-12-24,
    // "Read first" 1 and §4.2): EXEMPTION — more than ABSENCE_EXEMPTION_DAYS absent exempts (чл. 51 ал. 3, before ДВ 82/2023);
    // NONE — ал. 3 is repealed from 29.09.2023, and what applied until 31.12.2023 is not stated, so nothing is exempted or
    // reduced (the strictest reading); ONE_PERSON — from 31.12.2023 a unit used up to ONE_PERSON_USE_DAYS in the calendar
    // year pays as for one person (ал. 1).
    Constant(
        "ABSENCE_REGIME", "EXEMPTION", "2009-01-01", "чл. 51 ал. 3 ЗУЕС, before ДВ 82/2023; recommended answer 2026-12-24", false,
        rule = "PM-FEE-006",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: confirm that the absence exemption applies to periods before 29.09.2023.",
    ),
    Constant(
        "ABSENCE_REGIME", "NONE", "2023-09-29", "чл. 51 ал. 3 ЗУЕС repealed, ДВ 82/2023; recommended answer 2026-12-24", false,
        rule = "PM-FEE-006",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: what applied to absences between 29.09.2023 and 31.12.2023 is not stated; none is exempted.",
    ),
    Constant(
        "ABSENCE_REGIME", "ONE_PERSON", "2023-12-31", "чл. 51 ал. 1 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false,
        rule = "PM-FEE-006",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: confirm that a unit used up to 30 days in the calendar year pays as for one person from 31.12.2023.",
    ),
    Constant(
        "ONE_PERSON_USE_DAYS", "30", "2023-12-31", "чл. 51 ал. 1 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false,
        rule = "PM-FEE-006",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: confirm the 30 days of use in the calendar year.",
    ),
    Constant("OCCUPANT_THRESHOLD_DAYS", "30", "2009-01-01", "чл. 7 ал. 2 т. 6, чл. 51 ЗУЕС", true, rule = "PM-FEE-008"),
    Constant("ANIMAL_OCCUPANT_EQUIVALENT", "1", "2009-01-01", "чл. 51 ЗУЕС", true, rule = "PM-FEE-009"),
    Constant(
        "BUSINESS_USE_MULTIPLIER_MIN", "3", "2009-01-01", "чл. 51 ал. 3 ЗУЕС", false, rule = "PM-FEE-010",
        todoLegal = "Confirm the multiplier range and who chooses within it — GA decision or statute.",
    ),
    Constant(
        "BUSINESS_USE_MULTIPLIER_MAX", "5", "2009-01-01", "чл. 51 ал. 3 ЗУЕС", false, rule = "PM-FEE-010",
        todoLegal = "Confirm the multiplier range and who chooses within it — GA decision or statute.",
    ),
    // PM-FEE-010 — the multiple is чл. 51 ал. 5 и 6 in the present text, in force from 29.09.2023 (the rows above cite the
    // repealed ал. 3 and stay for earlier periods). Recommended answer of 2026-12-24, §4.3.
    Constant(
        "BUSINESS_USE_MULTIPLIER_MIN", "3", "2023-09-29", "чл. 51 ал. 5 и 6 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false,
        rule = "PM-FEE-010",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: confirm the 3–5 range, chosen by a reasoned assembly decision.",
    ),
    Constant(
        "BUSINESS_USE_MULTIPLIER_MAX", "5", "2023-09-29", "чл. 51 ал. 5 и 6 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false,
        rule = "PM-FEE-010",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: confirm the 3–5 range, chosen by a reasoned assembly decision.",
    ),
    // PM-FEE-010 — a unit paying the multiple with nobody registered pays as for this many persons, times the multiple:
    // never zero. By analogy with чл. 51 ал. 1 and ал. 9 т. 1, so from ал. 1's date. Before it, no row: the count stands.
    Constant(
        "BUSINESS_UNIT_MIN_PERSONS", "1", "2023-12-31", "by analogy with чл. 51 ал. 1 и ал. 9 т. 1 ЗУЕС; recommended answer 2026-12-24",
        false, rule = "PM-FEE-010",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: confirm that a business unit with nobody registered pays as for one person, times the multiple.",
    ),
    // PM-DEBT-002 — where a decision sets no execution term, obligations fall due 14 days after
    // it is announced. A clear statutory figure, so it is confirmed.
    Constant("PAYMENT_TERM_DAYS", "14", "2009-01-01", "чл. 38 ал. 1 ЗУЕС", true, rule = "PM-DEBT-002"),
    // PM-BOOK-003 — owners and users declare for the book within 15 days of acquiring title or use.
    // The statute states the figure, so it is confirmed; it runs through statutoryDeadline (PM-SYS-005).
    Constant("BOOK_DECLARATION_DAYS", "15", "2009-01-01", "чл. 7 ал. 3 ЗУЕС", true, rule = "PM-BOOK-003"),
    // PM-BOOK-004 — the declaration is on the template the minister approves (чл. 7 ал. 7), so the
    // template is dated and versioned like any legal value, and each declaration records the version
    // in force on its filing date. Which order is current is not in this repository: the value is a
    // placeholder identifier, unconfirmed, never an asserted order number.
    Constant(
        "BOOK_DECLARATION_TEMPLATE", "ministry-template-1", "2009-01-01", "чл. 7 ал. 7 ЗУЕС", false, rule = "PM-BOOK-004",
        todoLegal = "Record the currently approved declaration template — the minister's order under чл. 7 " +
            "ал. 7 ЗУЕС (number, date, effective date) — as a dated entry; `ministry-template-1` is a placeholder.",
    ),
    // PM-BOOK-010 — the book keeps personal data only while its basis lasts, then anonymises it, with
    // a window per field group, in months from the day the stay ended. No statute sets these: the
    // owner's default (2026-09-28) is 3 months where no law says otherwise, unconfirmed until counsel
    // does. Former owners and users have no entry — a claim for charges they owe outlives their title.
    Constant(
        "BOOK_RETENTION_HOUSEHOLD_MONTHS", "3", "2026-09-28", "GDPR art. 5(1)(e); owner decision 2026-09-28", false,
        rule = "PM-BOOK-010",
        todoLegal = "Confirm no statute requires keeping a former occupant's link to a named person longer than 3 months.",
    ),
    Constant(
        "BOOK_RETENTION_ANIMAL_MONTHS", "3", "2026-09-28", "GDPR art. 5(1)(e); owner decision 2026-09-28", false,
        rule = "PM-BOOK-010",
        todoLegal = "Confirm no statute requires keeping a departed animal's veterinary passport number longer than 3 months.",
    ),
    // PM-GA-004 — the notice is posted at least 7 days before the meeting. The statute states the figure. How the
    // days are counted — whether the day of posting counts — is the caller's reading, stated where it is applied.
    Constant("GA_NOTICE_DAYS", "7", "2009-01-01", "чл. 13 ал. 1 ЗУЕС", true, rule = "PM-GA-004"),
    // PM-GA-004 — the day an ordinary assembly may meet at the earliest, in Sofia calendar days after the day of posting:
    // the 7 days read as whole days between the two, so the eighth day after posting. The recommended answer of 2026-12-24
    // (counsel letter §13, "Earliest ordinary assembly"), not confirmed by counsel. One row: the catalogue dates no other count.
    Constant(
        "GA_NOTICE_EARLIEST_DAY", "8", "2009-01-01", "чл. 13 ал. 1 ЗУЕС; recommended answer 2026-12-24, §13", false, rule = "PM-GA-004",
        todoLegal = "Recommended answer, not confirmed by counsel: confirm that neither the day of posting nor the day of the " +
            "meeting counts towards the 7 days, so that the earliest ordinary meeting day is the day of posting + 8.",
    ),
    // PM-GA-005 — in urgent cases the notice may be posted as late as 24 hours before. Unconfirmed.
    Constant(
        "GA_URGENT_NOTICE_HOURS", "24", "2009-01-01", "чл. 13 ЗУЕС", false, rule = "PM-GA-005",
        todoLegal = "Confirm the shortened notice period for urgent cases, its unit (elapsed or clock hours), what counts as " +
            "urgent, and whether a notice re-posted after a change keeps the shortened period.",
    ),
    // PM-GA-010 — how many owners one person may represent at an assembly. The catalogue says "commonly 3". Unconfirmed.
    Constant(
        "GA_PROXY_MAX_PRINCIPALS", "3", "2009-01-01", "чл. 14 ЗУЕС", false, rule = "PM-GA-010",
        todoLegal = "Confirm the maximum number of owners one person may represent (RULES.md §7, question 2), and whether " +
            "it counts owners, units or authorisations.",
    ),
    // PM-GOV-004 — the management board's and the manager's mandate runs no longer than this, in years. The statute
    // states the figure, so it is confirmed.
    Constant("MANDATE_TERM_YEARS", "2", "2009-01-01", "чл. 19, чл. 21 ЗУЕС", true, rule = "PM-GOV-004"),
    // PM-GOV-003 — the fewest members a management board has. The statute states the figure, so it is confirmed. That the
    // count is odd is the rule's structure, not a number: it is the engine's, beside the rule.
    Constant("BOARD_MIN_MEMBERS", "3", "2009-01-01", "чл. 19 ЗУЕС", true, rule = "PM-GOV-003"),
    // PM-GOV-004 (acceptance) — how many days before a mandate's term ends the election is called due. The statute names
    // no such period: it is the catalogue's reminder, a product number. Unconfirmed.
    Constant(
        "MANDATE_ELECTION_REMINDER_DAYS", "60", "2009-01-01", "PM-GOV-004's acceptance — a product reminder, not a statutory period", false,
        rule = "PM-GOV-004",
        todoLegal = "Confirm that the statute sets no period before a mandate's end within which the election must be called " +
            "(PM-GOV-005 says only: no later than the expiry date); if it does, this is that period, not a reminder.",
    ),
    // PM-GOV-007 — the control board, or the single controller, is elected for a term of this many years.
    Constant("CONTROL_TERM_YEARS", "2", "2009-01-01", "чл. 24 ЗУЕС", true, rule = "PM-GOV-007"),
    // PM-GOV-007 — the control board, or the single controller, audits the cashbox at least this many times a year,
    // and reports to the general assembly. Read as the calendar year, as PM-GA-001's assembly is counted.
    Constant("CASHBOX_AUDITS_PER_YEAR", "1", "2009-05-01", "чл. 24 ЗУЕС", true, rule = "PM-GOV-007"),
    // PM-DOC-003 — with no management board, the constative protocol is signed by the manager and this many owners or users.
    Constant("CONSTATIVE_PROTOCOL_OWNER_SIGNATORIES", "2", "2009-05-01", "чл. 57 ЗУЕС", true, rule = "PM-DOC-003"),
    // The cashier's term. The catalogue names none: no rule gives the cashier a term of office. The schema capped every
    // mandate alike before the cap moved here (AUD-01), so the cashier keeps that cap until counsel says. Unconfirmed.
    Constant(
        "CASHIER_TERM_YEARS", "2", "2009-01-01", "no statutory source — the schema's former cap on every mandate, kept pending counsel", false,
        todoLegal = "Confirm whether the cashier has a term of office at all, and its length — the catalogue gives the " +
            "board and the manager one (PM-GOV-004) and the controller one (PM-GOV-007), and the cashier none.",
    ),
    // PM-PMC-006 — the firm's management contract term SHOULD be capped at this many months (the catalogue: "2 years",
    // 2023 amendments). A SHOULD: a longer term is flagged, never refused. Dated from the start of the record, the
    // strictest reading, since the catalogue names the amendment but not the day it came into force. Unconfirmed.
    Constant(
        "PMC_CONTRACT_MAX_TERM_MONTHS", "24", "2009-01-01", "2023 amendments (PM-PMC-006)", false, rule = "PM-PMC-006",
        todoLegal = "Confirm the cap on a professional manager's contract term, the provision that sets it, the day it came " +
            "into force, and whether a longer term is void, shortened to the cap, or only discouraged.",
    ),
    // PM-PMC-006 — from 29.09.2023 the contract is at most 2 years, a longer term counts as 2, and automatic renewal is
    // void (чл. 19 ал. 8 ЗУЕС; recommended answer 2026-12-24, §13 and 13.1: every professional manager's contract).
    // TODO(legal): PM-PMC-006 — the 24 months of чл. 19 ал. 8, not confirmed by counsel.
    Constant(
        "PMC_CONTRACT_MAX_TERM_MONTHS", "24", "2023-09-29", "чл. 19 ал. 8 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false,
        rule = "PM-PMC-006",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: confirm the 2-year cap of чл. 19 ал. 8, that a longer term counts as 2 years, and that it binds every professional manager's contract.",
    ),
    // PM-PMC-006 — a new manager is elected "within up to three months before" the contract expires (чл. 19 ал. 9 ЗУЕС,
    // from 31.12.2023). Read two ways (at the latest 3 months before, or during the last 3 months): a reminder from this
    // many months before the end, nothing refused (recommended answer 2026-12-24, §13).
    // TODO(legal): PM-PMC-006 — the 3 months of чл. 19 ал. 9 and which reading of them holds.
    Constant(
        PMC_SUCCESSOR_ELECTION_MONTHS, "3", "2023-12-31", "чл. 19 ал. 9 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false,
        rule = "PM-PMC-006",
        todoLegal = "Recommended answer of 2026-12-24, not confirmed by counsel: confirm the 3 months of чл. 19 ал. 9, and whether the new manager is elected at the latest 3 months before the end or during the last 3 months.",
    ),
    // PM-GA-003 — the share of ideal parts whose owners may demand an assembly, in percent. Unconfirmed.
    Constant(
        "GA_PETITION_MIN_PCT", "20", "2009-01-01", "чл. 12 ЗУЕС", false, rule = "PM-GA-003",
        todoLegal = "Confirm the share, and whose ideal parts count for a unit with both an owner and a holder of a right of use.",
    ),
    // PM-GA-003 — the board (manager) convenes within 10 days of receiving the demand; once that term has run unmet, the
    // petitioners convene themselves. The recommended answer of 2026-12-24 (counsel letter §13, "Term to convene"), not
    // confirmed by counsel. Dated from the act's own start, 1.05.2009: the file names no later amendment of чл. 12 ал. 3–4.
    Constant(
        "GA_PETITION_CONVENE_DAYS", "10", "2009-05-01", "чл. 12 ал. 3 и 4 ЗУЕС; recommended answer 2026-12-24, §13", false, rule = "PM-GA-003",
        todoLegal = "Recommended answer, not confirmed by counsel: confirm the 10 days the board has to convene on a demand, " +
            "counted from the day the demand is received, after which the petitioners convene themselves.",
    ),
    // PM-GA-012 — the assembly is held if owners of at least this share of all the ideal parts (not of those represented)
    // are present, in person or by proxy: 67% until ДВ 82/2023, 51% from 29.09.2023. The recommended answer of 2026-12-24
    // ("Read first" 3, "Dates in force"), not confirmed by counsel. Corrected in place (CNS-02): the one row dated 2009-01-01
    // said 51% for every day, so a past assembly was weighed under today's law; the first row now starts with the act, 1.05.2009.
    Constant(
        "GA_QUORUM_PCT", "67", "2009-05-01", "чл. 15 ал. 1 ЗУЕС, before ДВ 82/2023; recommended answer 2026-12-24", false, rule = "PM-GA-012",
        todoLegal = "Recommended answer, not confirmed by counsel: confirm the 67% quorum before ДВ 82/2023 (read in ДВ 82/2023 and on mrrb.bg, not in the consolidated text).",
    ),
    Constant(
        "GA_QUORUM_PCT", "51", "2023-09-29", "чл. 15 ал. 1 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false, rule = "PM-GA-012",
        todoLegal = "Recommended answer, not confirmed by counsel: confirm that the 51% quorum is in force from 29.09.2023.",
    ),
    // PM-GA-013 — without that quorum the assembly is postponed by one hour and is then held with at least 26%.
    Constant("GA_POSTPONE_MINUTES", "60", "2009-01-01", "чл. 15 ал. 2 ЗУЕС", true, rule = "PM-GA-013"),
    // 33% until ДВ 82/2023's three months ran, 26% from 31.12.2023 (the same answer; corrected in place as GA_QUORUM_PCT is).
    // TODO(legal): PM-GA-013 — an assembly held in the last days of December 2023 needs a person to look at it (§ 32 of the 2023 act).
    Constant(
        "GA_REDUCED_QUORUM_PCT", "33", "2009-05-01", "чл. 15 ал. 2 ЗУЕС, before ДВ 82/2023; recommended answer 2026-12-24", false, rule = "PM-GA-013",
        todoLegal = "Recommended answer, not confirmed by counsel: confirm the 33% postponed quorum before ДВ 82/2023 (read in ДВ 82/2023 and on mrrb.bg).",
    ),
    Constant(
        "GA_REDUCED_QUORUM_PCT", "26", "2023-12-31", "чл. 15 ал. 2 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false, rule = "PM-GA-013",
        todoLegal = "Recommended answer, not confirmed by counsel: confirm that the 26% postponed quorum is in force from 31.12.2023, " +
            "the day the consolidated text gives for § 32's \"three months after publication\".",
    ),
    // PM-GA-014 — without that either, it is held the following day, whatever the share represented: the last sitting.
    Constant("GA_LAST_SITTING_AFTER_DAYS", "1", "2009-01-01", "чл. 15 ал. 3 ЗУЕС", true, rule = "PM-GA-014"),
    Constant("GA_LAST_SITTING_QUORUM_PCT", "0", "2009-01-01", "чл. 15 ал. 3 ЗУЕС", true, rule = "PM-GA-014"),
    // How many sittings one assembly may have — the first, the postponed one, the following day's (#189: no longer in the schema).
    Constant("GA_SITTINGS", "3", "2009-01-01", "чл. 15 ал. 1–3 ЗУЕС", true, rule = "PM-GA-014"),
    // PM-GA-015 — where one person owns more than 51% of the ideal parts, the quorum is at least 75%; the concentration
    // is the one at the date of the notice. In force from 31.12.2023 only: before it no such rule applies, so no row is.
    // The recommended answer of 2026-12-24 ("Read first" 3), not confirmed by counsel; re-dated in place from 2009-01-01.
    Constant(
        "GA_CONCENTRATION_PCT", "51", "2023-12-31", "чл. 15 ал. 4 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false, rule = "PM-GA-015",
        todoLegal = "Recommended answer, not confirmed by counsel: confirm that чл. 15 ал. 4 is in force from 31.12.2023 and had no earlier counterpart.",
    ),
    Constant(
        "GA_CONCENTRATED_QUORUM_PCT", "75", "2023-12-31", "чл. 15 ал. 4 ЗУЕС, ДВ 82/2023; recommended answer 2026-12-24", false, rule = "PM-GA-015",
        todoLegal = "Recommended answer, not confirmed by counsel: confirm that чл. 15 ал. 4 is in force from 31.12.2023 and had no earlier counterpart.",
    ),
    // PM-GA-001 — a general assembly at least once in every calendar year.
    Constant("GA_ASSEMBLIES_PER_YEAR", "1", "2009-01-01", "чл. 12 ЗУЕС", true, rule = "PM-GA-001"),
    // PM-GA-017 — an absent owner may vote within 7 days after the meeting; PM-VOTE-013 keeps the result provisional
    // until that window closes.
    Constant("GA_ABSENTEE_DAYS", "7", "2009-01-01", "чл. 17а ЗУЕС", true, rule = "PM-GA-017"),
    // PM-GA-023 — an owner may seek annulment within 30 days of receiving the decision under чл. 16 ал. 7.
    Constant("GA_ANNULMENT_DAYS", "30", "2009-01-01", "чл. 40 ал. 1–2 ЗУЕС", true, rule = "PM-GA-023"),
    // PM-GA-019 — the minutes are drawn up within 7 days of the meeting. The number is confirmed, the day it came into
    // force is not, so it is held from the catalogue's baseline.
    // TODO(legal): PM-GA-019 — the day this period came into force.
    Constant(
        "GA_MINUTES_DAYS", "7", CATALOGUE_BASELINE, "чл. 16 ЗУЕС", true, rule = "PM-GA-019",
        todoLegal = "Confirm the day this period came into force: the catalogue states the number as of its baseline only.",
    ),
    // PM-GA-025 — a decision is executed within the term it states, or within 14 days of its announcement. The number
    // is confirmed, the day it came into force is not, so it is held from the catalogue's baseline.
    // TODO(legal): PM-GA-025 — the day this period came into force.
    Constant(
        "GA_EXECUTION_DAYS", "14", CATALOGUE_BASELINE, "чл. 38 ал. 1 ЗУЕС", true, rule = "PM-GA-025",
        todoLegal = "Confirm the day this period came into force: the catalogue states the number as of its baseline only.",
    ),
    // PM-GOV-011 — an owners' association is founded by owners holding at least 67% of the ideal parts (all of them,
    // not those represented). The number is confirmed, the day it came into force is not, so it is held from the
    // catalogue's baseline.
    // TODO(legal): PM-GOV-011 — the day this threshold came into force.
    Constant(
        ASSOCIATION_FOUNDING_PARTS_PCT, "67", CATALOGUE_BASELINE, "чл. 25 ЗУЕС", true, rule = "PM-GOV-011",
        todoLegal = "Confirm the day this threshold came into force: the catalogue states the number as of its baseline only.",
    ),
    // PM-FUND-002 — the fund's monthly contribution is not less than this share of the national minimum wage, in
    // percent. The rule states the share; its base (per unit, per owner or per household) is open with counsel
    // (RULES.md §7 Q3) and is read per unit meanwhile (owner, 2026-12-05). Unconfirmed.
    Constant(
        FUND_FLOOR_SHARE_PCT, "1", "2009-01-01", "чл. 50 ЗУЕС", false, rule = "PM-FUND-002",
        todoLegal = "Confirm the share and its base — per unit, per owner or per household (RULES.md §7 Q3).",
    ),
    // PM-FUND-002 — the national minimum wage for a month, in EUR minor units: EUR 620.20 from 2026-01-01, set by the
    // Council of Ministers' decree ПМС № 243 от 13.11.2025 (named by Eurofound; EUR 620.20 / BGN 1,213 reported by BTA).
    // No figure before 2026 is held, so a day before 2026-01-01 has no floor. Released without legal sign-off on the
    // owner's decision (Stoyan, 2026-12-26 21:35; LAW_ROW_SIGN_OFFS); the ДВ issue, бр. 98 от 18.11.2025, is confirmed
    // from Bloomberg Tax and trudipravo.bg, not from the gazette. Unconfirmed until the gazette is read.
    // TODO(legal): PM-FUND-002 — read the amount and ДВ бр. 98 от 18.11.2025 in the gazette itself; counsel to sign off.
    Constant(
        MINIMUM_WAGE_MINOR, "62020", "2026-01-01",
        "ПМС № 243 от 13.11.2025 за определяне на минимална работна заплата за страната", false, rule = "PM-FUND-002",
        todoLegal = "Released without legal sign-off on the owner's decision of 2026-12-26 21:35. The ДВ issue (бр. 98 от " +
            "18.11.2025) was confirmed from Bloomberg Tax and trudipravo.bg, not from the gazette: read the amount and the " +
            "issue in the gazette itself, and have counsel sign off (ПМС № 243 от 13.11.2025).",
    ),
    // PM-FUND-002 — EUR 660.00 from 2027-01-01, ПМС № 235 от 29.10.2026, ДВ бр. 100/2026. Read in secondary sources
    // (БСК, bia-bg.com/news/view/36791, among others); the gazette text was not opened. Released without legal sign-off
    // on the owner's decision of 2026-12-30 (LAW_ROW_SIGN_OFFS). Unconfirmed.
    // TODO(legal): PM-FUND-002 — read the 2027 amount, decree and start day in ДВ бр. 100/2026 itself; counsel to sign off.
    Constant(
        MINIMUM_WAGE_MINOR, "66000", "2027-01-01",
        "ПМС № 235 от 29.10.2026, ДВ бр. 100/2026", false, rule = "PM-FUND-002",
        todoLegal = "Released without legal sign-off on the owner's decision of 2026-12-30. Read in secondary sources only, not " +
            "from the gazette, which was not opened: read the amount, the decree and the start day in ДВ бр. 100/2026, and have " +
            "counsel sign off.",
    ),
    // PM-REG-001 — the chair of the board or the manager files the condominium's data with the municipal register within
    // a term of the election: one month, as the catalogue's source states; some administrations state 14 days. Unconfirmed.
    // TODO(legal): PM-REG-001 — the filing term after an election, and its unit.
    Constant(
        MUNICIPAL_FILING_TERM_MONTHS, "1", "2009-01-01", "чл. 46б ЗУЕС", false, rule = "PM-REG-001",
        todoLegal = "Confirm the term for filing the condominium's data after an election: one month, or the 14 days some administrations state.",
    ),
    // PM-REG-002 — a change of the filed data is notified within a term: commonly 14 days, as the catalogue's source states.
    // TODO(legal): PM-REG-002 — the term for notifying a change of the filed data.
    Constant(
        MUNICIPAL_CHANGE_TERM_DAYS, "14", "2009-01-01", "чл. 46б ЗУЕС", false, rule = "PM-REG-002",
        todoLegal = "Confirm the term for notifying the municipal register of a change of the filed data: the catalogue says commonly 14 days.",
    ),
    // PM-PMC-002 (acceptance) — how many days before the firm's registration certificate expires each renewal reminder is
    // raised, the earliest first: the catalogue's 180/90/30-day reminders. A product number, not one the statute states;
    // the certificate's own validity is read off its register entry, never recomputed here. Unconfirmed.
    // TODO(legal): PM-PMC-002 — the renewal reminders before the registration expires.
    Constant(
        REGISTRATION_RENEWAL_REMINDER_DAYS, "180,90,30", "2009-01-01", "PM-PMC-002's acceptance — чл. 47а ЗУЕС; a product reminder, not a statutory period", false,
        rule = "PM-PMC-002",
        todoLegal = "Confirm the 5-year validity of the manager's registration (чл. 47а ЗУЕС) and whether any term for applying " +
            "for its renewal before expiry is set; if one is, the earliest reminder must fall before it.",
    ),
    // PM-PMC-003 — the firm's professional liability insurance is concluded within this many days of receiving the
    // registration certificate, and submitted within this many days after it is concluded: the catalogue's 15 and 7
    // (Наредба за ЕИСЕС). Counted through the one deadline utility (PM-SYS-005). Unconfirmed.
    // TODO(legal): PM-PMC-003 — the two insurance terms, their provision, and whether they are calendar days.
    Constant(
        PMC_INSURANCE_CONCLUDE_DAYS, "15", "2009-01-01", "Наредба за ЕИСЕС (PM-PMC-003)", false, rule = "PM-PMC-003",
        todoLegal = "Confirm the term for concluding the professional manager's liability insurance after the registration certificate is received, and its provision.",
    ),
    Constant(
        PMC_INSURANCE_SUBMIT_DAYS, "7", "2009-01-01", "Наредба за ЕИСЕС (PM-PMC-003)", false, rule = "PM-PMC-003",
        todoLegal = "Confirm the term for submitting the concluded insurance policy, to whom, and its provision.",
    ),
    // PM-SEC-007 — a data subject's request is answered within this many calendar days of its receipt: the catalogue's
    // 30-day clock, from the day the GDPR applies. Art. 12(3) itself says "one month"; the catalogue's figure is kept.
    Constant(SUBJECT_REQUEST_ANSWER_DAYS, "30", "2018-05-25", "GDPR art. 12(3)", true, rule = "PM-SEC-007"),
    // PM-SEC-008 — a personal-data breach is reportable within this many hours of its detection: elapsed hours, not days.
    Constant(BREACH_REPORT_HOURS, "72", "2018-05-25", "GDPR art. 33(1)", true, rule = "PM-SEC-008"),
    // PM-MNT-007 — a lift's first periodic technical-supervision inspection 24 months after it enters service, then every
    // 12 months; its function checks at the maker's interval, else at least every 30 days. The recommended answer of
    // 2026-12-24 (11.1), not confirmed by counsel. Dated 2019-02-28: the last day of the month the official copy read was
    // uploaded (damtn.government.bg, 2019/02) — the ordinance's own day in force, and any later amendment, are not checked.
    Constant(
        LIFT_FIRST_INSPECTION_MONTHS, "24", "2019-02-28", "чл. 24 ал. 1 т. 2 Наредба за безопасната експлоатация и техническия надзор на асансьори; recommended answer 2026-12-24, 11.1", false,
        rule = "PM-MNT-007", todoLegal = "Recommended answer, not confirmed by counsel: confirm the 24 months to a lift's first periodic inspection, and the ordinance's day in force.",
    ),
    Constant(
        LIFT_INSPECTION_INTERVAL_MONTHS, "12", "2019-02-28", "чл. 24 ал. 1 т. 2, чл. 27 Наредба за безопасната експлоатация и техническия надзор на асансьори; recommended answer 2026-12-24, 11.1", false,
        rule = "PM-MNT-007", todoLegal = "Recommended answer, not confirmed by counsel: confirm the 12 months between a lift's periodic inspections, and the ordinance's day in force.",
    ),
    Constant(
        LIFT_FUNCTION_CHECK_DEFAULT_DAYS, "30", "2019-02-28", "чл. 9 Наредба за безопасната експлоатация и техническия надзор на асансьори; recommended answer 2026-12-24, 11.1", false,
        rule = "PM-MNT-007", todoLegal = "Recommended answer, not confirmed by counsel: confirm the 30 days between a lift's function checks where its maker states no interval.",
    ),
    // PM-MNT-008 — fire extinguishers are checked at most every 30 days; their servicing is the maker's (no statutory
    // interval: FIRE_SAFETY_SERVICE_INTERVAL_MONTHS stays without a value). The recommended answer of 2026-12-24 (11.2),
    // not confirmed by counsel. Dated the day the copy on mrrb.bg was read for it: that copy names no day in force.
    Constant(
        FIRE_EXTINGUISHER_CHECK_MAX_DAYS, "30", "2026-12-24", "чл. 21 ал. 2 и 3 Наредба № 8121з-647/2014; recommended answer 2026-12-24, 11.2", false,
        rule = "PM-MNT-008", todoLegal = "Recommended answer, not confirmed by counsel: confirm the 30 days between extinguisher checks, and the ordinance's day in force.",
    ),
    // PM-MNT-008 — the building classes of functional fire hazard that owe no evacuation plan: residential buildings of
    // class Ф1.3 and Ф1.4 (the catalogue's acceptance). Comma-separated; dated as the extinguisher row, the day the copy
    // was read. Not confirmed by counsel.
    Constant(
        EVACUATION_PLAN_EXEMPT_CLASSES, "Ф1.3,Ф1.4", "2026-12-24", "чл. 9 ал. 4 Наредба № 8121з-647/2014; PM-MNT-008 acceptance", false,
        rule = "PM-MNT-008", todoLegal = "Not confirmed by counsel: confirm that a residential building of class Ф1.3 or Ф1.4 owes no evacuation plan, and the ordinance's day in force.",
    ),
    // PM-MNT-016 — the least warranty, in years from commissioning, by category of works: the recommended answer of
    // 2026-12-24 (11.6), not confirmed by counsel. Dated the ordinance's own date, 31.07.2003, as its official copy is
    // named — its day in force and any later amendment of чл. 20 are not checked. Repairs with no commissioning: OPEN.
    warrantyMinimum(WARRANTY_MIN_YEARS_WATERPROOFING, "5", "waterproofing and insulation"),
    warrantyMinimum(WARRANTY_MIN_YEARS_WATERPROOFING_AGGRESSIVE, "3", "waterproofing and insulation in an aggressive environment"),
    warrantyMinimum(WARRANTY_MIN_YEARS_CONSTRUCTION_FINISHING, "5", "other building and finishing works"),
    warrantyMinimum(WARRANTY_MIN_YEARS_LOAD_BEARING_RESTORED, "8", "load-bearing structures restored after accidents"),
    warrantyMinimum(WARRANTY_MIN_YEARS_LOAD_BEARING_NEW, "10", "new load-bearing structures"),
    // PM-MNT-004 — on a refusal of access to works the assembly approved, the mayor orders access within this many months
    // of the request, and the refusal record is signed by the board and this many owners: the recommended answer of 2026-12-24 (12.4), not confirmed by counsel. Dated the day it was adopted:
    // the day чл. 54а came into force is not checked.
    Constant(
        MAYOR_ACCESS_ORDER_MONTHS, "1", "2026-12-24", "чл. 54а ЗУЕС; recommended answer 2026-12-24, 12.4", false,
        rule = "PM-MNT-004", todoLegal = "Recommended answer, not confirmed by counsel: confirm the one month for the mayor's order on a refused access, and the day чл. 54а came into force.",
    ),
    Constant(
        ACCESS_REFUSAL_SIGNING_OWNERS, "2", "2026-12-24", "чл. 54а ЗУЕС; recommended answer 2026-12-24, 12.4", false,
        rule = "PM-MNT-004", todoLegal = "Recommended answer, not confirmed by counsel: confirm that two owners sign the refusal record with the board, and the day чл. 54а came into force.",
    ),
    // PM-ORG-010 — a repair of parts shared by separate condominiums is decided by their joint meeting: an equal number of
    // representatives from each, at least two thirds of those present (чл. 18, чл. 48 ал. 4 ЗУЕС). The recommended answer of
    // 2026-12-24 (8.2), not confirmed by counsel; ADR-004 §7. Dated the day it was adopted: the day in force is not checked.
    Constant(
        JOINT_MEETING_MAJORITY, "2/3", "2026-12-24", "чл. 18, чл. 48 ал. 4 ЗУЕС; recommended answer 2026-12-24, 8.2", false,
        rule = "PM-ORG-010", todoLegal = "Recommended answer, not confirmed by counsel: confirm two thirds of the representatives present at a joint meeting, whether it binds an entrance whose representatives voted against (8.3, #963), and the day чл. 18 came into force.",
    ),
    // PM-GOV-012 — after the founding meeting the chair files for entry in the municipal register within this many days,
    // and applies for BULSTAT within this many days of receiving the certificate. Unconfirmed (the rule is marked so).
    // TODO(legal): PM-GOV-012 — both terms, and the day чл. 29 came into force.
    Constant(
        FOUNDING_FILING_TERM_DAYS, "14", "2009-05-01", "чл. 29 ЗУЕС", false, rule = "PM-GOV-012",
        todoLegal = "Confirm the term for filing an owners' association in the municipal register after its founding meeting.",
    ),
    Constant(
        FOUNDING_BULSTAT_TERM_DAYS, "7", "2009-05-01", "чл. 29 ЗУЕС", false, rule = "PM-GOV-012",
        todoLegal = "Confirm the term for the BULSTAT application after the registration certificate is received.",
    ),
) + penaltyFines() + defaultInterestRows()

private fun warrantyMinimum(code: String, years: String, works: String) = Constant(
    code, years, "2003-07-31", "чл. 20 ал. 3 и 4 Наредба № 2/31.07.2003; recommended answer 2026-12-24, 11.6", false,
    rule = "PM-MNT-016", todoLegal = "Recommended answer, not confirmed by counsel: confirm the $years years' least warranty for $works, from commissioning, and the ordinance's day in force.",
)

/** The least warranty, in years from commissioning, for waterproofing and insulation works (PM-MNT-016). */
const val WARRANTY_MIN_YEARS_WATERPROOFING: String = "WARRANTY_MIN_YEARS_WATERPROOFING"

/** The least warranty, in years from commissioning, for waterproofing and insulation in an aggressive environment (PM-MNT-016). */
const val WARRANTY_MIN_YEARS_WATERPROOFING_AGGRESSIVE: String = "WARRANTY_MIN_YEARS_WATERPROOFING_AGGRESSIVE"

/** The least warranty, in years from commissioning, for other building and finishing works (PM-MNT-016). */
const val WARRANTY_MIN_YEARS_CONSTRUCTION_FINISHING: String = "WARRANTY_MIN_YEARS_CONSTRUCTION_FINISHING"

/** The least warranty, in years from commissioning, for load-bearing structures restored after accidents (PM-MNT-016). */
const val WARRANTY_MIN_YEARS_LOAD_BEARING_RESTORED: String = "WARRANTY_MIN_YEARS_LOAD_BEARING_RESTORED"

/** The least warranty, in years from commissioning, for new load-bearing structures (PM-MNT-016). */
const val WARRANTY_MIN_YEARS_LOAD_BEARING_NEW: String = "WARRANTY_MIN_YEARS_LOAD_BEARING_NEW"

/** How many owners sign, with the board, the record of an owner's refusal of access to works the assembly approved (PM-MNT-004). */
const val ACCESS_REFUSAL_SIGNING_OWNERS: String = "ACCESS_REFUSAL_SIGNING_OWNERS"

/** The months from a request to the mayor within which the mayor orders access to a unit refused for approved works (PM-MNT-004). */
const val MAYOR_ACCESS_ORDER_MONTHS: String = "MAYOR_ACCESS_ORDER_MONTHS"

/** The months after an election within which the condominium's data is filed with the municipal register (PM-REG-001). */
const val MUNICIPAL_FILING_TERM_MONTHS: String = "MUNICIPAL_FILING_TERM_MONTHS"

/** PM-GOV-007 — the cashbox audits the controller owes in a calendar year. */
const val CASHBOX_AUDITS_PER_YEAR: String = "CASHBOX_AUDITS_PER_YEAR"
const val CONSTATIVE_PROTOCOL_OWNER_SIGNATORIES: String = "CONSTATIVE_PROTOCOL_OWNER_SIGNATORIES"

/** The calendar days after a change within which the municipal register is notified of it (PM-REG-002). */
const val MUNICIPAL_CHANGE_TERM_DAYS: String = "MUNICIPAL_CHANGE_TERM_DAYS"

/** The months before the firm's contract ends from which the election of a new manager is reminded (PM-PMC-006). */
const val PMC_SUCCESSOR_ELECTION_MONTHS: String = "PMC_SUCCESSOR_ELECTION_MONTHS"

/** The months before a firm's registration expires by which its renewal is applied for (PM-PMC-002). */
const val REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS: String = "REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS"

/** The days before a firm's registration expires on which its renewal is reminded, comma-separated, earliest first (PM-PMC-002). */
const val REGISTRATION_RENEWAL_REMINDER_DAYS: String = "REGISTRATION_RENEWAL_REMINDER_DAYS"

/** The days after the registration certificate is received within which the liability insurance is concluded (PM-PMC-003). */
const val PMC_INSURANCE_CONCLUDE_DAYS: String = "PMC_INSURANCE_CONCLUDE_DAYS"

/** The days after the liability insurance is concluded within which the policy is submitted (PM-PMC-003). */
const val PMC_INSURANCE_SUBMIT_DAYS: String = "PMC_INSURANCE_SUBMIT_DAYS"

/** The calendar days after its receipt within which a data subject's request is answered (PM-SEC-007). */
const val SUBJECT_REQUEST_ANSWER_DAYS: String = "SUBJECT_REQUEST_ANSWER_DAYS"

/** The hours after its detection within which a personal-data breach is reportable (PM-SEC-008). */
const val BREACH_REPORT_HOURS: String = "BREACH_REPORT_HOURS"

/**
 * The day of the year, as MM-DD, by which the condominium's statement of the number of users of its properties (ЗМДТ
 * чл. 67 ал. 15) is filed with the municipality for the next year (PM-REG-006). The rule names a municipal deadline and
 * states none — it may be set by each municipality's ordinance. No value is sourced yet.
 */
const val ZMDT_USERS_STATEMENT_DUE: String = "ZMDT_USERS_STATEMENT_DUE_MM_DD"

/** The national minimum wage for a month, in EUR minor units (PM-FUND-002), from 2026-01-01; none is held before. */
const val MINIMUM_WAGE_MINOR: String = "MINIMUM_WAGE_MONTHLY_EUR_MINOR"

/**
 * The statutory default interest rate (законна лихва за просрочие), in percent a year, as an exact decimal (PM-DEBT-006),
 * for a day before the formula of ПМС 426/2014 as amended applies: no value is sourced for such a day. From the day
 * [DEFAULT_INTEREST_MARGIN_PCT] is in force the rate is the formula's ([defaultInterestRateOn]), never this code.
 * tools/law-watch/sources.yml watches it under this code (PM-LAW-003).
 */
const val DEFAULT_INTEREST_RATE_ANNUAL_PCT: String = "DEFAULT_INTEREST_RATE_ANNUAL_PCT"

/** How many days the annual default interest rate is divided by to give one day's interest (PM-DEBT-006). */
const val DEFAULT_INTEREST_DAY_BASIS: String = "DEFAULT_INTEREST_DAY_BASIS"

/**
 * The ECB's main refinancing operations rate on the first day of a half-year — 1 January or 1 July — in percent a year
 * (PM-DEBT-006). One row per half-year, dated that first day; it is that half-year's reference and no other's.
 */
const val ECB_MRO_REFERENCE_RATE_PCT: String = "ECB_MRO_REFERENCE_RATE_PCT"

/** The points added to the half-year's reference rate to give the annual default interest rate (PM-DEBT-006). */
const val DEFAULT_INTEREST_MARGIN_PCT: String = "DEFAULT_INTEREST_MARGIN_PCT"

/** The months from a lift entering service to its first periodic technical-supervision inspection (PM-MNT-007). */
const val LIFT_FIRST_INSPECTION_MONTHS: String = "LIFT_FIRST_INSPECTION_MONTHS"

/** The months between a lift's periodic technical-supervision inspections (PM-MNT-007); the certificate's day prevails. */
const val LIFT_INSPECTION_INTERVAL_MONTHS: String = "LIFT_INSPECTION_INTERVAL_MONTHS"

/** The days between a lift's function checks where its maker states no interval (PM-MNT-007); the maker's prevails. */
const val LIFT_FUNCTION_CHECK_DEFAULT_DAYS: String = "LIFT_FUNCTION_CHECK_DEFAULT_DAYS"

/** The most days between checks of the fire extinguishers (PM-MNT-008): a stated later day is refused. */
const val FIRE_EXTINGUISHER_CHECK_MAX_DAYS: String = "FIRE_EXTINGUISHER_CHECK_MAX_DAYS"

/** The functional fire-hazard classes of a building that owe no evacuation plan (PM-MNT-008), comma-separated. */
const val EVACUATION_PLAN_EXEMPT_CLASSES: String = "EVACUATION_PLAN_EXEMPT_CLASSES"

/**
 * The statutory interval, in months, between fire-safety servicing of the common parts (PM-MNT-008). None is found: the
 * servicing is the maker's (recommended answer 2026-12-24, 11.2), so the next servicing is the day its certificate states.
 */
const val FIRE_SAFETY_SERVICE_INTERVAL_MONTHS: String = "FIRE_SAFETY_SERVICE_INTERVAL_MONTHS"

/**
 * The notice, in calendar days, an owner is given to answer a request for access to their unit for works on the common
 * parts (PM-MNT-004). The rule states none and no value is sourced: until one is, the answer is due the day the manager states.
 */
const val ACCESS_NOTICE_PERIOD_DAYS: String = "ACCESS_NOTICE_PERIOD_DAYS"

/**
 * The most days a video-surveillance system of the common parts may keep its footage (PM-SEC-009). No value is sourced:
 * until one is, no camera is registered — a retention is never defaulted. The platform stores no footage.
 */
const val VIDEO_FOOTAGE_RETENTION_DAYS: String = "VIDEO_FOOTAGE_RETENTION_DAYS"
const val JOINT_MEETING_MAJORITY: String = "JOINT_MEETING_MAJORITY"

/**
 * The kinds of statutory document the evidence module keeps (PM-DOC-002, PM-MNT-014), each with its own retention
 * period, in months from the day it was stored (PM-DOC-005): `DOCUMENT_RETENTION_<kind>_MONTHS`. A kind not named here
 * has no code, and asking for its period is an error — stop and ask (PM-SYS-001).
 */
val DOCUMENT_RETENTION_KINDS: List<String> = listOf("PROTOCOL", "NOTICE", "POSTING_ACT", "CONSTATIVE_PROTOCOL", "FILING", "CERTIFICATE", "DEFECT_PHOTO", "ASSOCIATION_AGREEMENT")

fun documentRetentionCode(kind: String): String {
    require(kind in DOCUMENT_RETENTION_KINDS) { "no retention period is held for a document of kind $kind — stop and ask (PM-SYS-001)" }
    return "DOCUMENT_RETENTION_${kind}_MONTHS"
}

/** The share of the minimum wage below which no fund contribution is set, in percent (PM-FUND-002). */
const val FUND_FLOOR_SHARE_PCT: String = "FUND_FLOOR_SHARE_PCT"

/** The share of all the ideal parts, in percent, that the owners founding an association must hold at least (PM-GOV-011). */
const val ASSOCIATION_FOUNDING_PARTS_PCT: String = "ASSOCIATION_FOUNDING_PARTS_PCT"

/** Who a fine falls on, where the paragraph sets one range for a natural person and another for a legal entity. */
enum class Liable { ANY, PERSON, ENTITY }

/**
 * The penalty paragraphs of чл. 55–56в ЗУЕС, one fine range each (PM-SYS-009): per paragraph, per natural person or legal
 * entity where the paragraph splits it, and чл. 55 ал. 4's repeat breach as its own tier — the only repeat tier the act
 * has. Each end is a dated code in EUR minor units. чл. 57 is not one: it is the procedure and names no fine (RULES §6).
 * The paragraphs are the recommended answer of 2026-12-24 (5.3, "Read first" 5), not confirmed by counsel.
 */
// Rule: PM-SYS-009
enum class PenaltyProvision(val citation: String, val liable: Liable = Liable.ANY, val repeat: Boolean = false) {
    ART_55_1_PERSON("чл. 55 ал. 1 ЗУЕС", Liable.PERSON),
    ART_55_1_ENTITY("чл. 55 ал. 1 ЗУЕС", Liable.ENTITY),
    ART_55_2_PERSON("чл. 55 ал. 2 ЗУЕС", Liable.PERSON),
    ART_55_2_ENTITY("чл. 55 ал. 2 ЗУЕС", Liable.ENTITY),
    ART_55_3_PERSON("чл. 55 ал. 3 ЗУЕС", Liable.PERSON),
    ART_55_3_ENTITY("чл. 55 ал. 3 ЗУЕС", Liable.ENTITY),
    ART_55_4("чл. 55 ал. 4 ЗУЕС"),
    ART_55_4_REPEAT("чл. 55 ал. 4 ЗУЕС", repeat = true),
    ART_56_1("чл. 56 ал. 1 ЗУЕС"),
    ART_56_2("чл. 56 ал. 2 ЗУЕС"),
    ART_56_3("чл. 56 ал. 3 ЗУЕС"),
    ART_56_4("чл. 56 ал. 4 ЗУЕС"),
    ART_56_5("чл. 56 ал. 5 ЗУЕС"),
    ART_56V("чл. 56в ЗУЕС"),
    ;

    val minCode: String get() = "FINE_${name.removePrefix("ART_")}_MIN_EUR_MINOR"
    val maxCode: String get() = "FINE_${name.removePrefix("ART_")}_MAX_EUR_MINOR"

    /** The paragraph as a reader names it: its citation, who it falls on, and whether it is the repeat tier. */
    val label: String get() = citation + when {
        repeat -> " (повторно нарушение)"
        liable == Liable.PERSON -> " (физическо лице)"
        liable == Liable.ENTITY -> " (юридическо лице)"
        else -> ""
    }
}

/** The fine range of one provision in force on a legal date (PM-SYS-009): both ends, each with its source. */
data class FineRange(val provision: PenaltyProvision, val on: LegalDate, val min: Constant, val max: Constant)

/** Rule: PM-SYS-009, PM-SYS-002 — the provision's range in force on [on], or none while either end has no value then. */
// Rule: PM-SYS-009, PM-SYS-002
// TODO(legal): PM-SYS-009 — every range is a recommended answer of 2026-12-24, not confirmed by counsel.
fun fineRangeOn(provision: PenaltyProvision, on: LegalDate, table: List<Constant> = CONSTANTS): FineRange? {
    val min = constantInForce(provision.minCode, on, table) ?: return null
    val max = constantInForce(provision.maxCode, on, table) ?: return null
    return FineRange(provision, on, min, max)
}

/**
 * PM-SYS-009 — the fines of чл. 55–56в ЗУЕС in EUR minor units, the recommended answer of 2026-12-24 (5.3), not confirmed
 * by counsel. The lev amounts were read in the consolidated text [Z]; the euro amounts are them divided by 1.95583, as an
 * unofficial current copy shows. Each paragraph is dated the day its present wording came into force where the answer
 * gives one (чл. 55 ал. 3 29.09.2023; чл. 55 ал. 4, чл. 56 ал. 2, 3, 5 and чл. 56в 31.12.2024); where it gives none, the
 * act's own start, 1.05.2009 — earlier wordings and amounts of those paragraphs are not checked.
 */
private fun penaltyFines(): List<Constant> = listOf(
    fine(PenaltyProvision.ART_55_1_PERSON, "1023", "5113", "2009-05-01", "O2"),
    fine(PenaltyProvision.ART_55_1_ENTITY, "7669", "17895", "2009-05-01", "O2"),
    fine(PenaltyProvision.ART_55_2_PERSON, "2556", "7669", "2009-05-01", "O2"),
    fine(PenaltyProvision.ART_55_2_ENTITY, "10226", "25565", "2009-05-01", "O2"),
    fine(PenaltyProvision.ART_55_3_PERSON, "2556", "12782", "2023-09-29", "O1"),
    fine(PenaltyProvision.ART_55_3_ENTITY, "5113", "25565", "2023-09-29", "O1"),
    fine(PenaltyProvision.ART_55_4, "25565", "51129", "2024-12-31", "O1"),
    fine(PenaltyProvision.ART_55_4_REPEAT, "76694", "102258", "2024-12-31", "O1"),
    fine(PenaltyProvision.ART_56_1, "15339", "51129", "2009-05-01", "O2"),
    fine(PenaltyProvision.ART_56_2, "5113", "25565", "2024-12-31", "O2"),
    fine(PenaltyProvision.ART_56_3, "2556", "20452", "2024-12-31", "O2"),
    fine(PenaltyProvision.ART_56_4, "25565", "51129", "2009-05-01", "O2"),
    fine(PenaltyProvision.ART_56_5, "51129", "102258", "2024-12-31", "O1"),
    fine(PenaltyProvision.ART_56V, "76694", "102258", "2024-12-31", "O1"),
).flatten()

private fun fine(p: PenaltyProvision, min: String, max: String, from: LegalDate, leva: String): List<Constant> {
    val source = "${p.label}; lev amount first seen in $leva, read in [Z], in EUR at 1.95583; recommended answer 2026-12-24, 5.3"
    val todo = "Recommended answer, not confirmed by counsel: confirm the EUR range of ${p.label} and the day it came into force."
    return listOf(
        Constant(p.minCode, min, from, source, false, rule = "PM-SYS-009", todoLegal = todo),
        Constant(p.maxCode, max, from, source, false, rule = "PM-SYS-009", todoLegal = todo),
    )
}

/**
 * PM-DEBT-006 — the default interest of ПМС 426/2014 as amended, from 2026-01-01 (recommended answer 2026-12-24, 4.6):
 * the ECB main refinancing rate on 1 January or 1 July plus 8 points, for that half-year, 1/360 of it a day. The two
 * reference rates are those of the ECB's key interest rates page: 2.15 on 2026-01-01 (since 11 June 2025), 2.40 on
 * 2026-07-01 (since 17 June 2026) and 2.90 on 2027-01-01 (from 23 December 2026). Days before
 * 2026 keep the awaiting [DEFAULT_INTEREST_RATE_ANNUAL_PCT]; a half-year with no reference row bears no interest.
 */
// TODO(legal): PM-DEBT-006 — confirm the formula, the 8 points and the 1/360 day basis against ПМС 426/2014 as
// amended, and add each later half-year's reference rate from the ECB's own page.
private fun defaultInterestRows(): List<Constant> {
    val source = "ПМС 426/2014 as amended; recommended answer 2026-12-24, 4.6"
    val todo = "Recommended answer, not confirmed by counsel: confirm against ПМС 426/2014 as amended."
    val ecb = "ECB key interest rates page"
    val ecbTodo = "Unverified with the formula (a recommended answer): confirm which ECB rate ПМС 426/2014 as amended takes on the half-year's first day."
    return listOf(
        Constant(DEFAULT_INTEREST_MARGIN_PCT, "8", "2026-01-01", source, false, rule = "PM-DEBT-006", todoLegal = todo),
        Constant(DEFAULT_INTEREST_DAY_BASIS, "360", "2026-01-01", source, false, rule = "PM-DEBT-006", todoLegal = todo),
        Constant(ECB_MRO_REFERENCE_RATE_PCT, "2.15", "2026-01-01", ecb, false, rule = "PM-DEBT-006", todoLegal = ecbTodo),
        Constant(ECB_MRO_REFERENCE_RATE_PCT, "2.40", "2026-07-01", ecb, false, rule = "PM-DEBT-006", todoLegal = ecbTodo),
        // TODO(legal): PM-DEBT-006 — 2027-H1, unverified as the other rows of the formula.
        Constant(ECB_MRO_REFERENCE_RATE_PCT, "2.90", "2027-01-01", ecb, false, rule = "PM-DEBT-006", todoLegal = ecbTodo),
    )
}

/** The annual default interest rate on one day, in percent, and the rows it was read from (PM-DEBT-006). */
data class DefaultInterestRate(val on: LegalDate, val annualPct: BigDecimal, val rows: List<Constant>)

/**
 * Rule: PM-DEBT-006, PM-SYS-002 — the annual default interest rate in force on [on], or none. While a margin row is in
 * force the rate is the formula's: the reference row dated the first day of [on]'s half-year (1 January or 1 July) plus
 * the margin — a half-year whose reference is not held has none, never the previous half-year's. Before any margin row,
 * the [DEFAULT_INTEREST_RATE_ANNUAL_PCT] row in force. [table] is the law's own; a test passes another.
 */
// Rule: PM-DEBT-006, PM-SYS-002
// TODO(legal): PM-DEBT-006 — every figure the formula reads is unverified (recommended answer 2026-12-24, 4.6).
fun defaultInterestRateOn(on: LegalDate, table: List<Constant> = CONSTANTS): DefaultInterestRate? {
    val margin = table.filter { it.code == DEFAULT_INTEREST_MARGIN_PCT && it.inForceFrom <= on }.maxByOrNull { it.inForceFrom }
    if (margin == null) {
        val rate = constantInForce(DEFAULT_INTEREST_RATE_ANNUAL_PCT, on, table) ?: return null
        return DefaultInterestRate(on, BigDecimal(rate.value), listOf(rate))
    }
    val halfYear = on.substring(0, 4) + if (on.substring(5, 7).toInt() <= 6) "-01-01" else "-07-01"
    val reference = table.singleOrNull { it.code == ECB_MRO_REFERENCE_RATE_PCT && it.inForceFrom == halfYear } ?: return null
    return DefaultInterestRate(on, BigDecimal(reference.value) + BigDecimal(margin.value), listOf(reference, margin))
}

/**
 * Codes the law names whose value nobody has sourced yet: no dated row, so nothing is in force on any day and the
 * lookup answers none — never a plausible number standing in for it.
 */
// TODO(legal): PM-DEBT-006 — the statutory default interest rate for days before 2026-01-01, by the day each figure came
// into force, with its source (ЗЗД / ПМС — the Council of Ministers' decree), and the day basis then: neither is held here.
// TODO(legal): PM-REG-006 — the municipal deadline for the ЗМДТ чл. 67 ал. 15 statement of users: whether one national
// day or each municipality's own (its ordinance), and its source; none is held here, so the annual task has no due day.
// TODO(legal): PM-MNT-008 — the fire-safety servicing interval of the common parts (Наредба № 8121з-647/2014): none was
// found — the servicing is the maker's, and no annual interval is supported (recommended answer 2026-12-24, 11.2).
// TODO(legal): PM-MNT-004 — the notice period for a request for access to a unit (чл. 6 ал. 1 т. 12 ЗУЕС states none):
// whether one exists — in the internal rules, another act, or none — with its source; none is held here.
// TODO(legal): PM-SEC-009 — the retention of video-surveillance footage of the common parts (GDPR; the general assembly's
// decision): whether a statutory maximum exists, or the decision sets it, with its source; none is held here.
private val AWAITING_VALUE: Set<String> = setOf(
    ZMDT_USERS_STATEMENT_DUE, DEFAULT_INTEREST_RATE_ANNUAL_PCT,
    FIRE_SAFETY_SERVICE_INTERVAL_MONTHS, ACCESS_NOTICE_PERIOD_DAYS, VIDEO_FOOTAGE_RETENTION_DAYS,
) + DOCUMENT_RETENTION_KINDS.map(::documentRetentionCode)

/**
 * The retention period in force on [on] for a document of [kind], in months from the day it was stored, or none while
 * no period is sourced for it: a document of a kind with none is never deleted (PM-DOC-005, the strictest reading —
 * a deletion cannot be undone). [table] is the law's own; a test passes another.
 */
// Rule: PM-DOC-005, PM-SYS-002
// TODO(legal): PM-DOC-005 — no statutory or contractual retention period is sourced for any document kind (protocols,
// notices, posting acts, constative protocols, filings, certificates, defect photographs): counsel names each, with its
// source, as a dated row; until then nothing is deleted.
fun documentRetentionOn(kind: String, on: LegalDate, table: List<Constant> = CONSTANTS): Constant? =
    constantInForce(documentRetentionCode(kind), on, table)

/**
 * A figure whose value and source are known but whose first day in force is not: it waits for that day, so no lookup
 * resolves it on any day ([constantInForce] never reads it) and the row in force meanwhile stays in force. Named in a
 * task's basis so the change is seen coming; a reminder may fall before it, a due day never moves for it.
 */
data class AwaitingStart(
    val code: String, val value: String, val startsWhen: String, val source: String, val rule: String, val todoLegal: String,
)

// Rule: PM-REG-001, PM-REG-002, PM-PMC-002
// TODO(legal): PM-REG-001 — the day ЕИСЕС starts operating, from which Наредба РД-02-20-1 (ДВ 20/2026) replaces the 2012
// ordinance (its § 3 and § 4); one unofficial site says 20.02.2026, unconfirmed, so no day is held.
// TODO(legal): PM-REG-002 — the same start day for the 14-day term of чл. 21 ал. 2 и 3.
// TODO(legal): PM-PMC-002 — the same start day for the term of чл. 15 ал. 6 to apply for the registration's renewal.
private const val EISES_START = "the day ЕИСЕС starts operating (Наредба РД-02-20-1, § 4) — the day is open"

internal val AWAITING_START: List<AwaitingStart> = listOf(
    AwaitingStart(
        MUNICIPAL_FILING_TERM_MONTHS, "1", EISES_START, "Наредба РД-02-20-1/2026 чл. 21 ал. 1; recommended answer 2026-12-24", "PM-REG-001",
        "Recommended answer of 2026-12-24, not confirmed by counsel: the one month of чл. 21 ал. 1 after an election, and the day ЕИСЕС starts operating.",
    ),
    AwaitingStart(
        MUNICIPAL_CHANGE_TERM_DAYS, "14", EISES_START, "Наредба РД-02-20-1/2026 чл. 21 ал. 2 и 3; recommended answer 2026-12-24", "PM-REG-002",
        "Recommended answer of 2026-12-24, not confirmed by counsel: the 14 days of чл. 21 ал. 2 и 3 after a change, and the day ЕИСЕС starts operating.",
    ),
    AwaitingStart(
        REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS, "1", EISES_START, "Наредба РД-02-20-1/2026 чл. 15 ал. 6; recommended answer 2026-12-24", "PM-PMC-002",
        "Recommended answer of 2026-12-24, not confirmed by counsel: renewal applied for up to one month before expiry (чл. 15 ал. 6), and the day ЕИСЕС starts operating.",
    ),
)

/** The figure of [code] still waiting for its first day in force, or none. Rule: PM-SYS-002 */
fun awaitingStart(code: String): AwaitingStart? = AWAITING_START.singleOrNull { it.code == code }

/**
 * The value in force on the legal date, or none: the code is the law's, but nothing is held for a day so early, or no
 * value is sourced for it yet. A code the law does not have is an error, never a none. Rule: PM-SYS-002
 */
fun constantInForce(code: String, on: LegalDate, table: List<Constant> = CONSTANTS): Constant? {
    val dated = table.filter { it.code == code }
    if (dated.isEmpty() && code !in AWAITING_VALUE && awaitingStart(code) == null) throw NoSuchElementException("no constant $code — stop and ask (PM-SYS-001)")
    return dated.filter { it.inForceFrom <= on }.maxByOrNull { it.inForceFrom }
}

/**
 * The lowest monthly fund contribution in force on [on]: [share] percent of [minimumWage], in EUR minor units, rounded
 * up to the cent, so a contribution at [floorMinor] is never below the exact share (owner, 2026-12-05).
 */
data class FundFloor(val on: LegalDate, val minimumWage: Constant, val share: Constant, val floorMinor: Long)

/**
 * Rule: PM-FUND-002, PM-SYS-002 — the fund's floor on the legal date, or none while no minimum wage is in force then.
 * [table] is the law's own; a test passes another.
 */
// Rule: PM-FUND-002, PM-SYS-002
// TODO(legal): PM-FUND-002 — the minimum wage row is unverified, and none is held before 2026-01-01 (a pre-2026 BGN
// figure keeps its original amount, ADR-006): until one is, no floor is in force before that day.
fun fundFloorOn(on: LegalDate, table: List<Constant> = CONSTANTS): FundFloor? {
    val wage = constantInForce(MINIMUM_WAGE_MINOR, on, table) ?: return null
    val share = constantInForce(FUND_FLOOR_SHARE_PCT, on, table) ?: return null
    val floor = BigDecimal(wage.value).multiply(BigDecimal(share.value)).movePointLeft(2).setScale(0, RoundingMode.CEILING)   // percent → share; up to the cent
    return FundFloor(on, wage, share, floor.longValueExact())
}

/** The value in force on the legal date — never today's value. Rule: PM-SYS-002 */
fun constantOn(code: String, on: LegalDate): Constant =
    constantInForce(code, on)
        ?: throw NoSuchElementException("no constant $code in force on $on — stop and ask (PM-SYS-001)")

fun numberOn(code: String, on: LegalDate): Double = constantOn(code, on).value.toDouble()

/** What a declared absence does to a unit's per-person share (Rule: PM-FEE-006): the `ABSENCE_REGIME` row in force. */
enum class AbsenceRegime { EXEMPTION, NONE, ONE_PERSON }

// Rule: PM-FEE-006, PM-SYS-002
fun absenceRegimeOn(on: LegalDate, law: LawReads = LawReads.live()): AbsenceRegime = AbsenceRegime.valueOf(law.on("ABSENCE_REGIME", on).value)

/**
 * Whether owners holding [heldPct] percent of all the entrance's ideal parts — an exact decimal, never a float
 * (ADR-006) — reach the founding threshold in force on [on]: at least, so the threshold itself passes.
 */
// Rule: PM-GOV-011, PM-SYS-002
fun associationFoundingReached(heldPct: BigDecimal, on: LegalDate): Boolean =
    heldPct >= BigDecimal(constantOn(ASSOCIATION_FOUNDING_PARTS_PCT, on).value)

/** The joint meeting's majority under чл. 18 ЗУЕС: at least [numerator]/[denominator] of the representatives present (ADR-004 §7). */
data class JointMeetingMajority(val numerator: Long, val denominator: Long, val row: Constant) {
    /** Exact, in integers: [votesFor] of [present] reaches it. None present decides nothing. */
    fun reachedBy(votesFor: Int, present: Int): Boolean = present > 0 && votesFor.toLong() * denominator >= present.toLong() * numerator
}

/**
 * The joint meeting's majority in force on [on] (ADR-004 §7): the `JOINT_MEETING_MAJORITY` row, "n/d" of the representatives
 * present, counted by head — a joint meeting holds no ideal parts. None before the row is in force.
 */
// Rule: PM-ORG-010, PM-SYS-002
fun jointMeetingMajorityOn(on: LegalDate, table: List<Constant> = CONSTANTS): JointMeetingMajority? =
    constantInForce(JOINT_MEETING_MAJORITY, on, table)?.let { c ->
        val (n, d) = c.value.split('/').map { it.trim().toLong() }
        require(n in 1..d) { "${c.code} is a fraction n/d of at most one: ${c.value}" }
        JointMeetingMajority(n, d, c)
    }

/** Every constant whose number is not yet confirmed against the consolidated statute. */
fun unverified(): List<Constant> = CONSTANTS.filter { !it.verified }

/** Against which ideal parts a majority is counted — never implied. Rule: PM-VOTE-012 (ADR-008) */
enum class Denominator { TOTAL, REPRESENTED }

/** "More than 50%" and "at least 75%" are different tests of the same number. */
enum class Comparison { MORE_THAN, AT_LEAST }

/**
 * A majority is a typed, dated value — never a bare percentage (ADR-008). [itemType] is the kind of
 * agenda item it decides; [thresholdPct] is an exact decimal percent of the [denominator].
 */
data class MajorityRule(
    val itemType: String,
    val thresholdPct: String,
    val comparison: Comparison,
    val denominator: Denominator,
    val inForceFrom: LegalDate,
    val source: String,
    val verified: Boolean,
    val rule: String,
    val todoLegal: String? = null,
    /** The person the item concerns has their ideal parts taken out of both sides of the count (ADR-008's exclusions). Rule: PM-VOTE-006 */
    val excludesRespondent: Boolean = false,
) {
    /** What an agenda item stores: the type and the date its majority came into force. */
    val id: String get() = "$itemType@$inForceFrom"
}

/** An item type the catalogue names but gives no number for: nothing is in force until counsel answers. */
data class PendingMajority(val itemType: String, val source: String, val rule: String, val todoLegal: String)

/**
 * No majority is in force for the item type on the date. [known] says the law names the type: either its number
 * waits on counsel ([pending]), or it has one that is not yet in force on that date.
 */
class MajorityNotInForce(val itemType: String, val on: LegalDate, val known: Boolean, val pending: PendingMajority?) : RuntimeException(
    when {
        pending != null -> "no majority is confirmed for $itemType (${pending.rule}, ${pending.source}) — TODO(legal): ${pending.rule}"
        known -> "the majority for $itemType is not yet in force on $on"
        else -> "no majority for item type $itemType — stop and ask (PM-SYS-001)"
    },
)

/** The legal baseline of the catalogue: the day its numbers are stated as of, where it gives no day they came into force. */
private const val CATALOGUE_BASELINE: LegalDate = "2026-09-03"

/**
 * A majority of at least (or, with [comparison], more than) [thresholdPct] of all the ideal parts, held from the catalogue's baseline: the number is
 * confirmed, the day it came into force is not, so an earlier legal date is refused.
 */
// TODO(legal): PM-VOTE-003 — the day this majority came into force.
// TODO(legal): PM-VOTE-005 — the day this majority came into force.
// TODO(legal): PM-VOTE-007 — the day this majority came into force.
// TODO(legal): PM-VOTE-006 — the day this majority came into force.
// TODO(legal): PM-GOV-010 — the day this majority came into force.
private fun sinceBaseline(
    itemType: String, thresholdPct: String, rule: String, source: String = "чл. 17 ЗУЕС",
    excludesRespondent: Boolean = false, comparison: Comparison = Comparison.AT_LEAST, alsoAsk: String = "",
) = MajorityRule(
    itemType, thresholdPct, comparison, Denominator.TOTAL, CATALOGUE_BASELINE, source, true, rule,
    todoLegal = "Confirm the day this majority came into force: the catalogue states the number as of its baseline only.$alsoAsk",
    excludesRespondent = excludesRespondent,
)

/**
 * A majority of чл. 17 ЗУЕС ([point] of ал. 2, or ал. 3) as the counsel letter's recommended answers of 2026-12-24 (revision 2,
 * [answer]) read it, in force from [from]: the file's day, or the catalogue's baseline where the text prints none. Not
 * confirmed by counsel, so unverified.
 */
// TODO(legal): PM-VOTE-004 — recommended answer, not confirmed by counsel.
// TODO(legal): PM-VOTE-010 — recommended answer, not confirmed by counsel.
private fun recommended(
    itemType: String, thresholdPct: String, comparison: Comparison, denominator: Denominator, from: LegalDate, point: String, rule: String, answer: String,
) = MajorityRule(
    itemType, thresholdPct, comparison, denominator, from, "чл. 17 ${if (point.startsWith("т.")) "ал. 2 " else ""}$point ЗУЕС; recommended answer 2026-12-24, $answer",
    false, rule,
    todoLegal = "Recommended answer, not confirmed by counsel: confirm the majority and base of $itemType under чл. 17 " +
        "${if (point.startsWith("т.")) "ал. 2 " else ""}$point and the day it is in force from, $from" +
        (if (from == CATALOGUE_BASELINE) " (the catalogue's baseline: the text prints no start day)." else "."),
)

internal val MAJORITY_RULES: List<MajorityRule> = listOf(   // Rule: PM-LAW-007 — append-only: a new majority is a new dated row, never an edit
    // PM-VOTE-002 — the default: more than 50% of the ideal parts represented at the meeting.
    MajorityRule("GENERAL", "50", Comparison.MORE_THAN, Denominator.REPRESENTED, "2009-01-01", "чл. 17 ЗУЕС", true, "PM-VOTE-002"),
    // PM-VOTE-003 — superstructure and extension of the building (надстрояване и пристрояване): 100% of the ideal parts.
    sinceBaseline("EXTENSION", "100", "PM-VOTE-003"),
    // PM-VOTE-005 — useful expenses and taking credit: at least 75% of all the ideal parts.
    sinceBaseline("USEFUL_EXPENSE", "75", "PM-VOTE-005"),
    sinceBaseline("CREDIT", "75", "PM-VOTE-005"),
    // PM-VOTE-007 — major repair, major renewal and energy-efficiency works: at least 51% of all the ideal parts.
    sinceBaseline("MAJOR_REPAIR", "51", "PM-VOTE-007"),
    sinceBaseline("MAJOR_RENEWAL", "51", "PM-VOTE-007"),
    sinceBaseline("ENERGY_EFFICIENCY", "51", "PM-VOTE-007"),
    // PM-VOTE-006 — expulsion of an owner, user or occupant: at least 75% of the ideal parts, the respondent's excluded.
    sinceBaseline("EXPULSION", "75", "PM-VOTE-006", "чл. 17 ЗУЕС, ЗС чл. 45", excludesRespondent = true),
    // PM-GOV-010, PM-PMC-004 — delegating the executive powers to a professional manager: more than 50% of the ideal parts.
    // The rules say "of ideal parts", not "represented" as PM-VOTE-002 does, so the strict reading is all of them (TOTAL).
    // TODO(legal): PM-GOV-010 — counsel to confirm the base: all the ideal parts, or those represented (owner-question #765).
    sinceBaseline("PM_DELEGATION", "50", "PM-GOV-010", "чл. 19 ЗУЕС", comparison = Comparison.MORE_THAN,
        alsoAsk = " Confirm the base: all the ideal parts, or those represented at the meeting (owner-question #765)."),
    // PM-VOTE-004 — a right of use over common parts, or a change of their purpose: 100% of all the ideal parts (т. 1). A lease
    // is COMMON_PART_LETTING: the drafter chooses the type. т. 1 prints no start day (ДВ 57/2011), so from the baseline.
    recommended("COMMON_PART_USE_RIGHT", "100", Comparison.AT_LEAST, Denominator.TOTAL, CATALOGUE_BASELINE, "т. 1", "PM-VOTE-004", "2.3, 13"),
    // PM-VOTE-010 — remitting, deferring or rescheduling debts: at least 75% of all the ideal parts (т. 4); no start day printed.
    recommended("DEBT_RELIEF", "75", Comparison.AT_LEAST, Denominator.TOTAL, CATALOGUE_BASELINE, "т. 4", "PM-VOTE-010", "\"What revision 2 changed\" 2"),
    // PM-VOTE-010 — т. 6, from 29.09.2023: advertising or technical installations (letting for advertising too, 2.4); district
    // heating or gas; water or electricity connection and EV charging points. More than 50% of all the ideal parts.
    recommended("ADVERTISING", "50", Comparison.MORE_THAN, Denominator.TOTAL, "2023-09-29", "т. 6", "PM-VOTE-010", "2.1, 2.4, 2.5"),
    recommended("DISTRICT_HEATING_OR_GAS", "50", Comparison.MORE_THAN, Denominator.TOTAL, "2023-09-29", "т. 6", "PM-VOTE-010", "2.1, 2.5"),
    recommended("UTILITY_OR_EV_CHARGING", "50", Comparison.MORE_THAN, Denominator.TOTAL, "2023-09-29", "т. 6", "PM-VOTE-010", "\"What revision 2 changed\" 2"),
    // PM-VOTE-010 — т. 7, from 29.09.2023: electing the management board (manager), and giving the maintenance of the common
    // parts to outsiders. More than 50% of all the ideal parts. ал. 7 (the assembly switching to a count of units) is not built.
    recommended("BOARD_ELECTION", "50", Comparison.MORE_THAN, Denominator.TOTAL, "2023-09-29", "т. 7", "PM-VOTE-010", "\"What revision 2 changed\" 1"),
    recommended("MAINTENANCE_OUTSOURCING", "50", Comparison.MORE_THAN, Denominator.TOTAL, "2023-09-29", "т. 7", "PM-VOTE-010", "\"What revision 2 changed\" 2"),
    // PM-VOTE-010 — т. 8, from 29.09.2023: the split of running costs, at least 51% of all the ideal parts.
    recommended("RUNNING_COST_SPLIT", "51", Comparison.AT_LEAST, Denominator.TOTAL, "2023-09-29", "т. 8", "PM-VOTE-010", "\"What revision 2 changed\" 2"),
    // PM-VOTE-010 — letting common parts: ал. 2 names no majority for it, so the general rule of ал. 3, from 1.05.2009 —
    // more than 50% of the ideal parts represented.
    recommended("COMMON_PART_LETTING", "50", Comparison.MORE_THAN, Denominator.REPRESENTED, "2009-05-01", "ал. 3", "PM-VOTE-010", "2.1–2.2, 2.5"),
)

/**
 * An item type whose decision an owner who cannot attend may vote on in writing within the absentee term (чл. 17а ЗУЕС):
 * only the decisions of чл. 17 ал. 2 т. 3–6, from 31.12.2023. [point] names the point of чл. 17 ал. 2 it falls under.
 */
data class AbsenteeItemType(
    val itemType: String, val point: String, val inForceFrom: LegalDate, val source: String, val verified: Boolean, val rule: String, val todoLegal: String,
)

private fun absenteeFrom2023(itemType: String, point: String) = AbsenteeItemType(
    itemType, point, "2023-12-31", "чл. 17а, чл. 17 ал. 2 $point ЗУЕС; recommended answer 2026-12-24, 9.5", false, "PM-GA-017",
    "Recommended answer, not confirmed by counsel: confirm that $itemType falls under чл. 17 ал. 2 $point and that absentee voting " +
        "on it is open from 31.12.2023 only.",
)

// TODO(legal): PM-GA-017 — the recommended answer of 2026-12-24 (9.5, "Read first" 4), not confirmed by counsel. Only types the
// answer places in т. 3–6 are listed: т. 3 useful costs (§ 10), т. 4 remitting or rescheduling debts, т. 5 the 51% works
// ("Dates in force"), т. 6 the installations and connections (2.1, revision 2's finding 2). CREDIT (PM-VOTE-005) is not placed
// in т. 3 or т. 4 by the answer, so it stays out. Before 31.12.2023, none.
internal val ABSENTEE_ITEM_TYPES: List<AbsenteeItemType> = listOf(   // Rule: PM-LAW-007 — append-only
    absenteeFrom2023("USEFUL_EXPENSE", "т. 3"),
    absenteeFrom2023("MAJOR_REPAIR", "т. 5"),
    absenteeFrom2023("MAJOR_RENEWAL", "т. 5"),
    absenteeFrom2023("ENERGY_EFFICIENCY", "т. 5"),
    absenteeFrom2023("DEBT_RELIEF", "т. 4"),
    absenteeFrom2023("ADVERTISING", "т. 6"),
    absenteeFrom2023("DISTRICT_HEATING_OR_GAS", "т. 6"),
    absenteeFrom2023("UTILITY_OR_EV_CHARGING", "т. 6"),
)

/** Whether absent owners may vote on an item of [itemType] decided on [on] — the row that says so, or none. Rule: PM-GA-017, PM-SYS-002 */
// Rule: PM-GA-017
fun absenteeVotingOn(itemType: String, on: LegalDate, table: List<AbsenteeItemType> = ABSENTEE_ITEM_TYPES): AbsenteeItemType? =
    table.filter { it.itemType == itemType && it.inForceFrom <= on }.maxByOrNull { it.inForceFrom }

private val PENDING_MAJORITIES: List<PendingMajority> = listOf(
    // TODO(legal): PM-MNT-001 — the class decides the majority, but the catalogue states none for luxury works (PM-VOTE-005 covers useful ones only).
    PendingMajority("LUXURY_EXPENSE", "чл. 11, 17, 48–50 ЗУЕС", "PM-MNT-001", "Confirm the majority, and its denominator, for luxury works and expenses on the common parts."),
)

/** The majority in force for an item type on the legal date, from [rules]. Rule: PM-SYS-002, PM-GOV-010, PM-PMC-004, PM-VOTE-003, PM-VOTE-004, PM-VOTE-005, PM-VOTE-006, PM-VOTE-007, PM-VOTE-010 */
fun majorityRuleOn(itemType: String, on: LegalDate, rules: List<MajorityRule> = MAJORITY_RULES): MajorityRule =
    rules.filter { it.itemType == itemType && it.inForceFrom <= on }.maxByOrNull { it.inForceFrom }
        ?: throw rules.any { it.itemType == itemType }.let { dated ->
            // a type with a dated number is no longer waiting on counsel, whatever the pending list still says
            MajorityNotInForce(itemType, on, dated, if (dated) null else PENDING_MAJORITIES.firstOrNull { it.itemType == itemType })
        }

/** The days after the founding meeting within which the association is filed with the municipal register (PM-GOV-012). */
const val FOUNDING_FILING_TERM_DAYS: String = "FOUNDING_FILING_TERM_DAYS"

/** The days after the registration certificate is received within which BULSTAT registration is applied for (PM-GOV-012). */
const val FOUNDING_BULSTAT_TERM_DAYS: String = "FOUNDING_BULSTAT_TERM_DAYS"
