> **Our assumption, not counsel's answer and not the owner's sign-off.** This copy of `counsel/assumptions-2026-12-30.md` is unchanged below this line.

# Working assumptions for the open legal and owner questions, 2026-12-30

> **Every reading below is OUR ASSUMPTION.** It is not counsel's answer and it is not Stoyan's sign-off on the reading itself.
> It rests on the owner's standing instruction of 2026-12-30: "Take recommended answers. Don't wait legal or my answers."
> No lawyer has seen any of it. Every number it touches goes into `zues.law` as a dated row with `verified: false` and a
> `TODO(legal): PM-XXX-000`, and goes through the PM-LAW-006 gate as **released without legal sign-off**. No number is
> invented here. Where a source was not opened on an official page, the item says so.

Inputs: `audit/2026-12-25/GAPS-2.md` ("NEEDS-LEGAL", 11 items, plus PM-SYS-005), issue #100 points 6 and 7, and
`counsel/recommended-answers.md` (style, earlier answers). Code read at `origin/main` e1f79d5 (2026-12-30).

**Since GAPS-2 was written, four of the 11 have been answered by the owner and built.** See `docs/OWNER-DECISIONS.md`,
rows of 2026-12-26 21:28: PM-GOV-018, PM-SEC-001, PM-SYS-001 and PM-SYS-006. ADR-015 (2026-12-09) also settled the QES
provider part of PM-GA-018. For those items the assumption is **KEEP**: the code already does what we recommend.

How to read each item: **Q** the question · **Reading** what we recommend · **Conservative** the safer or narrower
alternative · **Source** · **Code** module, change, rough lines · **Number** whether a legal figure is involved.
Each item ends with *Assumption, not counsel's answer, not the owner's sign-off.*

Sources used today (2026-12-30):
- **[GOV]** gov.bg, "Bulgarian public holidays" (official, English): https://gov.bg/en/About-Bulgaria/BULGARIAN-PUBLIC-HOLIDAYS
- **[TP]** trudipravo.bg on Labour Code art. 154 (unofficial; the site header showed a "HACKED BY" banner, so check it against an official copy): https://trudipravo.bg/izbrani-statii/izbrani-statii-ot-epi-trud-i-sotsialno-osiguryavane/priliki-i-razliki-mezhdu-praznichni-i-neprisastveni-dni/
- **[W27]** Minimum wage for 2027, secondary sources only: https://arlettipartners.com/bulgaria-increases-minimum-wage-to-660-from-1-january-2027/ (says "Decree No. 235 of 29 October 2026", "State Gazette No. 100 on 3 November 2026"); BTA on the draft: https://www.bta.bg/en/news/bulgaria/1225015-government-proposes-eur-660-minimum-wage-for-2027. **Not opened on dv.parliament.bg.**
- **[MF]** Ministry of Finance draft ordinance on the waste-fee cost plan (ЗМДТ): https://minfin.bg/upload/57287/2.+PPMS+i+Naredba+po+ch.+66+al.+3+t.+1+ot+ZMDT.pdf. It is a draft. It leaves the number-of-users declaration to each municipality's ordinance under ЗМДТ чл. 9.
- **[Z]**, **[O3]** as in `recommended-answers.md`.

---

## A. Items from GAPS-2 "NEEDS-LEGAL"

### A1. PM-FUND-002: minimum wage, and per unit or per owner
- **Q:** What is the dated minimum wage, and does the 1% floor apply per unit or per owner?
- **Reading:** **Per unit.** This keeps answer 4.1 and the code: `FundFloorCheck` refuses a version that leaves *a unit* below the floor. **Add the 2027 row:** EUR 660.00 (`66000` minor) from 2027-01-01, sourced as "ПМС № 235 of 29.10.2026, ДВ 100/2026" **per [W27]**. Before merging, open ДВ 100/2026 on dv.parliament.bg and confirm the decree number, the amount and the start day. If the gazette differs, the gazette wins. If it cannot be opened, the slice waits. Today's 2026 row (EUR 620.20, ПМС 243/2025) stays as it is.
- **Conservative:** Add no 2027 row until the gazette has been read. The cost: from 2027-01-01 the engine keeps reading EUR 620.20, a floor of 6.21 where 6.60 is due. That lets through fund contributions below the legal minimum, which is the less safe side for the condominium. So the reading above is also the safer one, as long as the gazette check is done.
- **Source:** ЗУЕС чл. 50 ал. 2 т. 1 [Z]; the 2027 decree [W27], secondary only.
- **Code:** `law`: one `Constant` row in `Constants.kt`, one `LawRowSignOff` entry (released without sign-off, the owner's 2026-12-30 instruction quoted), and a test "`PM-FUND-002 the floor is 660 cents from 2027-01-01 and 621 on 2026-12-31`". About 30 lines. Pre-2026 BGN rows remain absent, so no floor is checked before 2026. Each year's value would have to be read from that year's decree; none is supplied here.
- **Number:** yes. 66000 minor, `verified: false`, `TODO(legal): PM-FUND-002`.
- *Assumption, not counsel's answer, not the owner's sign-off.*

### A2. PM-ORG-011: a sale in the middle of a month
- **Q:** How is a month's charge split when a unit is sold on, say, the 14th? Is the convention a setting, and what is its default?
- **Reading:** **No split by day.** The month's charge stays whole and posts to the unit, as it does today. It is attributed to **the owner of record on the charge's due day**. This matches answer 4.5 (чл. 30 ал. 1 by analogy: a debt that fell due before the transfer stays with the seller) and the PM-DEBT-012 owner-period view. The convention is an application setting with a closed list and this default: `BY_DUE_DAY` (default), `BY_DAYS` (pro rata by calendar day, integer minor units, rounding remainder to the buyer), `TO_SELLER`. It is product data, not a legal number, because ЗУЕС sets none. A different agreement between the parties is shown as a note and moves no money (PM-DEBT-012: show both, move nothing).
- **Conservative:** Keep today's behaviour: charges post to the unit, nothing is attributed, and both balances are only shown.
- **Source:** ЗУЕС is silent [Z] (answer 4.7). By analogy чл. 30 ал. 1 [Z].
- **Code:** `money`: the setting, attribution in `ArrearsByOwner` by due day instead of the debt's own date, the `BY_DAYS` arithmetic, and a test "`PM-ORG-011 a sale on the 14th splits the month's charge at the configured convention`". About 150–200 lines. The registry already resolves the owner as of a date (`OwnershipService.kt:20`).
- **Number:** no.
- *Assumption, not counsel's answer, not the owner's sign-off.*

### A3. PM-ORG-006: closed complex, which charge rules still bind
- **Q:** In a closed complex, which statutory charge rules still apply? Can a registered contract replace the GA decision that PM-FEE-012 requires?
- **Reading:** **All statutory charge rules keep applying** (keys, children, the absence rule, the business multiple, the fund floor), **except where the registered contract sets its own rule.** The contract's own rule is recorded clause by clause, with the clause reference, on the stored contract. For the amount of a charge in a `CLOSED_COMPLEX` entrance, the tariff version may cite **either** a passed GA decision **or** a clause of the registered contract in force on the version's first day. Any other entrance still needs a GA decision. The platform does not read or interpret the contract: whoever records the clause is responsible for it.
- **Conservative:** Keep requiring a GA decision behind every tariff, closed complex or not (today's code). That is strictly safer, but it may be impossible to comply with where the developer manages under the contract.
- **Source:** ЗУЕС чл. 2 ал. 1 and 2 [Z]: the contract governs management of the common parts. Where there is none, the act applies. The act is silent on which charge rules survive (answer 4.8).
- **Code:** first a **catalogue change plan**, because PM-FEE-012 says "MUST NOT bill an amount without a GA decision" and PM-ORG-006's acceptance says "swaps GA-driven fee rules". Then `money`: `TariffVersion` accepts a contract-clause basis only for `CLOSED_COMPLEX` with a contract in force, read through registry's published `ManagementContracts`. The basis records the clause and the contract hash. About 150 lines.
- **Number:** no.
- *Assumption, not counsel's answer, not the owner's sign-off.*
- **Released in catalogue v1.10** (2026-12-31, CAT-110) as the owner's assumption, **without legal sign-off** (Stoyan, 2026-12-31 11:28, project chat: "Release it without sign-off"). Catalogue text only (PM-FEE-012, PM-ORG-006); counsel has not answered. The money code is MNY-CC.

### A4. PM-GOV-018: what an open handover blocks
- **Q:** What writes does the open handover task block?
- **Reading:** **KEEP.** Payments out of the fund, and closing the fund, are blocked until the outgoing manager signs the handover act. Nothing else is blocked. This is the owner's decision of 2026-12-26 21:28, built by #1192 (`FundHandoverBlockTest`), with a cut-over date in `DOMUVAI_HANDOVER_BLOCK_FROM`. The cut-over date was picked by a coordinating session and still needs the owner's confirmation.
- **Conservative:** Also block charge runs. We do not recommend it, because charges must keep being issued during a handover.
- **Source:** ЗУЕС чл. 23 ал. 7 [Z]: handover within 15 days of the new board's entry.
- **Code:** none.
- **Number:** no (the 15 days is already a row).
- *Assumption, not counsel's answer, not the owner's sign-off.*

### A5. PM-SEC-001: MUN and OCC
- **Q:** Who grants MUN, and what may it export? What may OCC see or do?
- **Reading:** **KEEP**, per the owner's decision of 2026-12-26 21:28 as built. The manager or the board grants MUN (`RECORD_MUNICIPAL_ACCESS`). MUN may do one thing: a read-only export of the adopted ЗМДТ users statement (`EXPORT_ZMDT_STATEMENT`). OCC sees its own unit's charges from the current stay and the notices posted at the entrance, and nothing else.
- **Conservative:** same.
- **Source:** GDPR art. 5(1)(c), art. 32; ЗУЕС чл. 7 ал. 4 [Z].
- **Code:** none. GAPS-2's note "MUN/OCC never derived" is out of date.
- **Number:** no.
- *Assumption, not counsel's answer, not the owner's sign-off.*

### A6. PM-BOOK-001: the ministry-approved book layout — **no recommended reading**
- **Q:** What is the ministry-approved layout of the book and the declaration?
- **Reading:** **No recommended reading.** чл. 7 ал. 7 [Z] has the minister approve the templates. We did not find the current order or its annex. A search on 2026-12-30 found nothing on mrrb.bg or in the ЕИСЕС ordinance [O3], whose annexes cover only manager and association registration. A layout cannot be assumed: an export that claims to be "the ministry layout" and is not would be worse than none.
- **Interim (buildable, does not answer the question):** an archival export of the book with the fields чл. 7 ал. 2 lists, in the order the statute gives them, titled "Книга на етажната собственост — извлечение (не е утвърденият образец)". It cites no layout.
- **Conservative:** no export (today).
- **Source:** ЗУЕС чл. 7 ал. 1, 2, 7 [Z].
- **Code (interim):** `registry`: a PDF or CSV over `BookService`, logged as a book read (PM-SEC-004). About 150 lines.
- **Number:** no.
- *Assumption, not counsel's answer, not the owner's sign-off.*

### A7. PM-REG-006: the ЗМДТ users statement, deadline and template
- **Q:** What is the municipal deadline for the statement, and what is the municipality's template?
- **Reading:** **Both are set by each municipality, not nationally.** The Ministry of Finance draft [MF] collects the number of users "служебно и/или чрез подаване на декларация по ред, определен в наредбата по чл. 9", which is each municipality's local-fees ordinance. So no national deadline exists to put in `law`. Recommended mechanism: `law` holds a dated table keyed by municipality (EKATTE code) of `{due MM-DD, ordinance reference}`. It starts **empty**. A row is added only from a municipality's published ordinance, `verified: false`. With no row, the annual task keeps "no due day" (`MunicipalWaste.kt:253`, unchanged). The output stays the statute's content: unit, number of users from the book. A municipality's template is added only as a separate renderer once one is in hand.
- **Conservative:** Change nothing. The task carries no due day, which is today's behaviour.
- **Source:** ЗУЕС чл. 11 ал. 1 т. 18 [Z]; ЗМДТ чл. 9 and чл. 67 ал. 15 per [MF] (a draft; the ЗМДТ text itself was not opened).
- **Code:** `law`: a table keyed by municipality and its read, about 60 lines. `compliance` and `registry`: the task reads the row for the entrance's municipality, about 60 lines. Two modules, so two slices.
- **Number:** yes, but **none is supplied**. Each municipal day comes from that ordinance, `TODO(legal): PM-REG-006`.
- *Assumption, not counsel's answer, not the owner's sign-off.*

### A8. PM-GA-018: QES on an absentee ballot, what evidence is enough
- **Q:** With the provider settled (ADR-015: Evrotrust, hash-only, provider-neutral port), what validation evidence is enough to accept a QES ballot?
- **Reading:** Accept a QES ballot only when **all** of the following hold, and store each as evidence:
  - (a) the signed hash equals SHA-256 of the exact ballot document the platform generated for that owner and sitting;
  - (b) the provider's validation result shows a **qualified** signature (QES) from a QTSP on the EU trusted list, with the certificate valid at the signing time;
  - (c) the signing time falls within the absentee window (PM-GA-017);
  - (d) the signer's name in the certificate matches the owner of record, and the person entering the ballot confirms it. The match is recorded, and no ЕГН is stored (as in answer 7.1).

  Anything less is refused, just as a plain portal click is refused today.
- **Conservative:** Keep refusing QES (`AbsenteeBallot.kt:85`); handwritten-signed declarations only. This is today's behaviour and the simplest to keep.
- **Source:** ЗУЕС чл. 17а [Z]; ЗЕДЕУУ; Regulation (EU) 910/2014 art. 25(2), 32 (validation of a QES). These articles are cited from knowledge and were not opened today.
- **Code:** `assembly`, through the evidence module's signing port, which `HandoverSignatures` already uses. Lift the `check(signature != "QES")`, add a validation record, and add a test "`PM-GA-018 a QES ballot is accepted only with a qualified, in-window signature over the ballot's own hash`". About 200 lines. **Live use waits** on the Evrotrust contract and sandbox key (ADR-015 §6). Until then it is built against the port's test double.
- **Number:** no.
- *Assumption, not counsel's answer, not the owner's sign-off.*

### A9. PM-SYS-006: what a recorded deviation may excuse
- **Q:** Which statutory preconditions may proceed under a recorded deviation?
- **Reading:** **KEEP.** Paperwork only: `LATE_UPLOAD` and `MISSING_PHOTO_EVIDENCE` (`Deviations.kt:41`). Never notice, quorum or majority. `DeviationTaken` is now published (`DeviationGate`, used by `MunicipalFiling`), so GAPS-2's note is out of date. This is the owner's decision of 2026-12-26 21:28.
- **Conservative:** same.
- **Source:** governance rule; ЗУЕС чл. 13, 15, 17 [Z] for what is never excusable.
- **Code:** none.
- **Number:** no.
- *Assumption, not counsel's answer, not the owner's sign-off.*

### A10. PM-SYS-001: does compiled dated data satisfy "no code deploy"?
- **Q:** Does dated data compiled into the law module satisfy "changing the minimum wage or a majority requires no code deploy"?
- **Reading:** **KEEP: yes**, as long as the row passes the PM-LAW-006 sign-off gate (owner's decision of 2026-12-26 21:28; ADR-001). Recommended follow-up: a catalogue wording change to the acceptance, so the rule says what runs: "a data-only change to `zues.law`, released through the PM-LAW-006 gate, with no engine code change". This belongs with the next catalogue bump.
- **Conservative:** Runtime-loaded rows from the database. We do not recommend it: it bypasses the reviewed release gate and contradicts ADR-001.
- **Source:** ADR-001; `LawRows.kt`.
- **Code:** catalogue text only (`docs/rules.json`, `RULES.md`), about 5 lines.
- **Number:** no.
- *Assumption, not counsel's answer, not the owner's sign-off.*
- **Released in catalogue v1.10** (2026-12-31, CAT-110) as the owner's assumption, **without legal sign-off** (Stoyan, 2026-12-31 11:28, project chat: "Release it without sign-off"). PM-SYS-001's acceptance now reads as above; counsel has not answered.

### A11. PM-REG-012: an association's own reports
- **Q:** Which reports does an association owe, per entity type, and when?
- **Reading:** Keep the one sourced fact: in a year with only чл. 25 ал. 1 activity, or none, the Accountancy Act and the Statistics Act do not apply (чл. 25 ал. 6 [Z], answer 5.6). Build an **annual, per-association declaration** with one question: "did the association carry on any activity beyond чл. 25 ал. 1 in year N?", with its evidence.
  - **No:** the year is recorded as exempt, and no report is owed.
  - **Yes or unanswered:** a task is raised: "reporting under ЗСч / ЗСтат / tax law may be owed; ask the accountant". It has **no due day**, because no date has been read on a source.

  Applies to `ASSOCIATION` and `GA+ASSOCIATION` only.
- **Conservative:** Build nothing, as today.
- **Source:** ЗУЕС чл. 25 ал. 6 [Z]. Other statutes not read.
- **Code:** `compliance`: the declaration, the sweep task and a test "`PM-REG-012 an association that declares only чл. 25 ал. 1 activity owes no report for the year`". About 150 lines.
- **Number:** no. Report due days, if added later, are `TODO(legal): PM-REG-012` rows.
- *Assumption, not counsel's answer, not the owner's sign-off.*

### A12. PM-SYS-005: Orthodox Easter and weekend substitution
- **Q:** Which movable and substituted days are non-working for deadlines?
- **Reading:** The non-working calendar is:
  - weekends;
  - the fixed holidays already held;
  - **Good Friday, Holy Saturday, Easter Sunday and Easter Monday (Orthodox)** [GOV];
  - **substituted days:** when a fixed holiday falls on a Saturday and/or Sunday, the first one or two working days after it are non-working [GOV]. Per [TP], this does not apply to the Easter days, which always fall on Friday to Monday anyway;
  - **one-off rest days** the Council of Ministers declares (КТ чл. 154 ал. 3 per [TP]), as dated rows, none held today.

  **1 November is not** a non-working day for deadlines: it is a day off for educational establishments only [GOV]. Easter is computed by the Orthodox (Julian) computus converted to the Gregorian calendar. This is arithmetic, not a legal number. All of it is dated: the substitution rule from 2017-01-01, per [TP]'s account of the 2016 amendment. Before that day, only the fixed list and Easter apply, with `TODO(legal): PM-SYS-005` for the pre-2017 Council of Ministers reshuffles.

  Why this side is safer: today a deadline can end a day early (OPEN-LEGAL row 13.10). Treating these days as non-working rolls a term to the next working day, as ГПК чл. 60 ал. 6 does. It also stops an ordinary assembly being set on a declared rest day (answer 13: чл. 13 ал. 8). The sweep keeps reminding on the unrolled day, so the condominium's own filings are never left later than they need to be.
- **Conservative:** Add only the four Easter days (they are in the statute's list). Leave substitution for later.
- **Source:** Labour Code (КТ) чл. 154 ал. 1–3: the list per [GOV] (official site, English paraphrase), and the Easter exclusion and ал. 3 per [TP] (unofficial). The Bulgarian official text of чл. 154 was **not opened**. ГПК чл. 60 not opened (answer 13.6).
- **Code:** `law`: `Deadlines.kt` gets `orthodoxEaster(year)`, the substitution walk over the fixed list and the dated rule; `statutoryHolidaysOn` returns them. Tests: "`PM-SYS-005 Orthodox Easter Monday 2027-05-03 is a non-working day`" and "`PM-SYS-005 a holiday on a Saturday makes the next Monday non-working from 2017`". Every caller already goes through the one utility. About 120 lines. Bump `ENGINE_VERSION`.
- **Number:** no legal threshold. The calendar is `verified: false` and keeps `TODO(legal): PM-SYS-005` until the official text is read.
- *Assumption, not counsel's answer, not the owner's sign-off.*

## B. Issue #100, points 6 and 7

### B1. #100.6: who may declare a unit's business use, and on what document
- **Q:** Who may declare that a unit is in business use, and on what document?
- **Reading:** **The general assembly, in its reasoned decision, is the document.** Under чл. 51 ал. 5 the multiple is set by a reasoned decision for units used for business with access through the common parts. That decision names the unit, and its reasons state the use. The owner's or user's own declaration for the book (чл. 7), a trade-register entry or the manager's observation are **evidence attached to that decision**, never a basis on their own. Anyone may propose; only a passed decision applies the multiple. **KEEP the code**: the multiple is set per unit under the tariff version's own passed decision (#1066, #1175).
- **Conservative:** same.
- **Source:** ЗУЕС чл. 51 ал. 5 and 6 [Z]; чл. 7 ал. 2 [Z].
- **Code:** none required. Optional: an evidence-document reference on the per-unit multiple, about 40 lines in `money`.
- **Number:** no (the 3–5 range is already a row, `verified: false`).
- *Assumption, not counsel's answer, not the owner's sign-off.*

### B2. #100.7: a separate-street-entrance column on a fee sheet
- **Q:** Should a fee sheet be able to say that a unit has a separate street entrance?
- **Reading:** **Yes.** Add an intake domain field `SEPARATE_STREET_ENTRANCE` (boolean) that maps onto the registry flag that already exists (`PropertyUnit.kt:29`; the engine already reverts such a unit to the standard rate, `ChargeRunService.kt:110`). Where a sheet has no such column, the flag stays unset and today's behaviour holds. Where the column says yes for a business unit, the import's dry run warns, and the adopted unit pays the standard rate. Charging the multiple to a unit the law returns to the standard rate (чл. 51 ал. 6) is an unlawful charge, so this is the safer side.
- **Conservative:** Import the column as a warning only, and leave the flag to be set by hand on the unit.
- **Source:** ЗУЕС чл. 51 ал. 6 [Z].
- **Code:** `intake`: the field and its mapping, about 60 lines. `registry`: `ImportAdoption.kt:60` sets the flag, about 20 lines. Two modules: intake first, then registry. Test: "`PM-ORG-009 a sheet's separate-entrance column sets the flag and the unit pays the standard rate`".
- **Number:** no.
- *Assumption, not counsel's answer, not the owner's sign-off.*

---

## Count

14 items: **13 with a recommended reading** (5 of them KEEP: GOV-018, SEC-001, SYS-006, SYS-001, #100.6), **1 with no recommended reading** (PM-BOOK-001, the ministry layout). Within PM-REG-006 the deadline and the template themselves have no national value. The reading there is a per-municipality mechanism that starts empty.

## Buildable slices these readings unlock, ranked (risk first)

1. **LAW-EASTER** · `law` · PM-SYS-005, PM-GA-014: Orthodox Easter, weekend substitution and declared rest days in the one deadline utility. Today a deadline can end a day early.
2. **LAW-WAGE27** · `law` · PM-FUND-002: the 2027 minimum wage row (EUR 660.00 from 2027-01-01), **gated on reading ДВ 100/2026**. It is in force in two days.
3. **INT-SEPENT** · `intake`, then `registry` (two slices) · PM-ORG-009, PM-FEE-010: separate-street-entrance column mapped onto the existing flag, so that no multiple is charged unlawfully.
4. **MNY-SALE** · `money` · PM-ORG-011, PM-DEBT-012: a sale convention setting (default: whole period to the owner on the due day) and the owner-period attribution.
5. **ASM-QES** · `assembly` · PM-GA-018, PM-GA-017: QES ballots through the ADR-015 signing port with the four-part evidence. Built on the test double; live use waits on the Evrotrust contract.
6. **CMP-ASSOC** · `compliance` · PM-REG-012: an association's annual exemption declaration under чл. 25 ал. 6, with an undated task otherwise.
7. **LAW-ZMDT** · `law`, then `compliance` (two slices) · PM-REG-006: a per-municipality deadline table, empty until an ordinance is read; the annual task reads it.
8. **CAT-1.10** · catalogue (docs) · PM-ORG-006, PM-FEE-012, PM-SYS-001, PM-ORG-009: the catalogue change plan for the closed-complex basis, the SYS-001 acceptance wording, and PM-ORG-009's PM-FEE-034 → PM-FEE-010 (#100.1).
9. **MNY-CC** · `money` · PM-ORG-006, PM-FEE-012: a closed-complex tariff may cite a registered-contract clause. **After CAT-1.10.**
10. **REG-BOOKX** · `registry` · PM-BOOK-001: an interim book extract in the order of чл. 7 ал. 2, labelled as not the approved template.
