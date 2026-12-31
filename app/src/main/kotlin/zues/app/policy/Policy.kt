package zues.app.policy

import org.springframework.stereotype.Service
import java.time.LocalDate
import java.util.UUID

/** The roles access is granted by (Rule: PM-SEC-001) — these and no others. */
enum class Role { OWN, USR, OCC, BM, MB, CTL, CSH, PMC_STAFF, MUN, SYS_ADMIN }

/** A sign-in: the issuer and the subject of its token (ADR-011). */
data class Login(val issuer: String, val subject: String)

/** Who is asking: the login, and the registered party it is tied to. Either may be missing; with neither, nobody is asking. */
data class Asking(val login: Login?, val party: UUID?)

/** What is asked for, each with the rule that governs it — the rule a refusal cites. */
enum class Action(val governedBy: String) {
    // An action is asked of a kind of resource; [Policy.ADMINISTERED] says which, for the administrator's.
    /** an entrance's compliance calendar: each obligation, its owner, due day and evidence document */
    READ_OBLIGATIONS("PM-MNT-006"),

    /** reassigning a calendar obligation, or naming its evidence document */
    KEEP_OBLIGATIONS("PM-MNT-006"),

    /** the whole Book of the Condominium of an entrance */
    READ_BOOK("PM-BOOK-006"),

    /** the book's entry for one unit — what its owner declared for it: its owners, its household */
    READ_UNIT_BOOK_DATA("PM-BOOK-006"),

    /** disclosing the book's extract to the Ministry of Interior, on a lawful request recorded with it */
    DISCLOSE_BOOK("PM-SEC-003"),

    /** anonymising what the book holds past its retention window — irreversible */
    ANONYMISE_BOOK("PM-BOOK-010"),

    /** tying a login to a party, or untying it: saying who a signed-in person is */
    TIE_LOGIN("PM-SEC-001"),

    /** recording a decision the general assembly took on paper, from its protocol: what lets a firm join with a tariff it already has */
    RECORD_PAPER_DECISION("PM-SEC-001"),

    /** recording a mandate of an entrance, or the day it ended: saying who its manager, board, controller or cashier is */
    RECORD_MANDATE("PM-SEC-001"),

    /** signing the owners' petition to convene an assembly — opening one signs it. A signature is never withdrawn */
    SIGN_PETITION("PM-GA-003"),

    /** convening the owners' assembly on their petition, when the demand was not met */
    CONVENE_ON_PETITION("PM-GA-003"),

    /** convening a general assembly in an office, and what belongs to convening it: its agenda, its date and place, its notice */
    CONVENE_ASSEMBLY("PM-GA-002"),

    /** appointing one's own proxy for an assembly */
    APPOINT_PROXY("PM-GA-009"),

    /** recording, for a principal who does not sign in, the written authorisation they handed over — by whoever runs that assembly */
    RECORD_PROXY("PM-GA-009"),

    /** keeping the register of who is present at an assembly, and that a remote participant was identified — by whoever runs it */
    KEEP_REGISTER("PM-GA-012"),

    /** one unit's charges: its statement, its arrears, how a payment for it was allocated */
    READ_UNIT_CHARGES("PM-SEC-002"),

    /** one unit's debts as they name persons: its arrears split by its current and former owners, its obligation certificates and who issued them — other persons' data, so not an occupant's */
    READ_UNIT_OWNER_DEBTS("PM-SEC-002"),

    /** every unit of an entrance and what each was charged, paid and owes — its arrears, its journal: other persons' debts */
    READ_ENTRANCE_ARREARS("PM-SEC-002"),

    /** filing one's own declaration for the book, for a unit one holds */
    FILE_DECLARATION("PM-BOOK-003"),

    /** recording a declaration a declarant handed in, in their name */
    RECORD_DECLARATION("PM-BOOK-003"),

    /** an entry of the book, from its declarant's declaration: an entrance's units, a unit's owners and users, its household, its animals, its absences, the rights its owner and user agreed, the day one left */
    ENTER_BOOK("PM-BOOK-005"),

    /** an entrance's mandates, and how each stands — in term, an election due, acting past term */
    READ_MANDATES("PM-SEC-001"),

    /** weighing the quorum of a sitting and opening it — by whoever runs the assembly */
    OPEN_SITTING("PM-GA-012"),

    /** an entrance's fund — its balance, its accounts, its handover statements — and its operating account: a condominium-level report */
    READ_FUND("PM-SEC-002"),

    /** who the fund's records name — its account's holder, a disbursement's signatories, a statement's parties: other persons, so not an owner's (#253) */
    READ_FUND_PARTIES("PM-SEC-002"),

    /** the entrance's accounts kept: a charge run issued or previewed, a payment recorded, the fund's account registered, a disbursement signed off, paid or cancelled, a handover statement issued */
    KEEP_ACCOUNTS("PM-SEC-001"),

    /** the чл. 410 ГПК claim: issuing its enforcement packet, and recording that dunning step — a claim against third parties, never a firm's staff's */
    ISSUE_ENFORCEMENT_PACKET("PM-PMC-017"),

    /** issuing and signing a unit's certificate of outstanding obligations — the manager's or the board's own, never a firm's staff's */
    ISSUE_OBLIGATION_CERTIFICATE("PM-DEBT-007"),

    /** an entrance's units: their designations, types, areas and ideal parts */
    READ_UNITS("PM-SEC-001"),

    /** an entrance's assemblies: their list, one with its agenda, its quorum meter, its register, its proxies, whether a year's was held — and the owners' petitions to convene one */
    READ_ASSEMBLY("PM-SEC-001"),

    /** what the law has posted at the entrance for everyone who lives there: each assembly's invitation as posted, and the notice that its protocol was posted with the decisions it announced — no register, proxy, vote, name or ideal part */
    READ_POSTED_NOTICES("PM-SEC-001"),

    /** recording how an owner present at a sitting voted on an item of the agenda, or correcting it — by whoever runs the assembly */
    RECORD_VOTE("PM-SEC-001"),
    /** recording where a sitting protocol\'s paper original is kept */
    RECORD_PROTOCOL_ARCHIVE("PM-GA-022"),

    /** how each owner voted on an item, row by row — another person's vote: the manager, the board and the controller only; everyone else reads the result (the owner's decision of 2026-10-24) */
    READ_VOTES("PM-SEC-002"),

    /** who holds more than the law's share of an entrance's ideal parts, behind a higher quorum — another person's holding */
    READ_CONCENTRATION("PM-SEC-002"),

    /** an entrance in the list of entrances: its id, its building, its label, its management form */
    LIST_ENTRANCE("PM-SEC-001"),

    /** registering a party — the person a title, a mandate or a login will name */
    REGISTER_PARTY("PM-SEC-001"),

    /** the parties registered in no entrance, by id, with the entrances their mandates show — the deployment's to resolve (#451) */
    LIST_UNATTACHED_PARTIES("PM-SEC-001"),

    /** registering an entrance — a new building's, or another of a building already registered (PM-ORG-001) */
    REGISTER_ENTRANCE("PM-SEC-001"),

    /** who read a paper decision's custodian, and when — the log of those reads, which names persons: other persons' data */
    READ_PAPER_DECISION_READS("PM-SEC-002"),

    /** recording a version of an entrance's internal rules, from the protocol that adopted it */
    RECORD_HOUSE_RULES("PM-SEC-001"),

    /** an entrance's internal rules: their versions, and the one in force on a day */
    READ_HOUSE_RULES("PM-SEC-001"),

    /** an entrance's documented deviations from a statutory precondition, each with the act it let through — compliance reporting */
    READ_DEVIATIONS("PM-SYS-006"),

    /** an entrance's GA decisions, every one with whether it is in force — what binds a new owner, user and occupant; read by those who read its assemblies (#247) */
    READ_BINDING_DECISIONS("PM-ORG-012"),

    /** recording a data subject's request — access, rectification, erasure, objection — as received, and the day it was answered */
    RECORD_SUBJECT_REQUEST("PM-SEC-007"),

    /** an entrance's data subjects' requests, each with the day it is due and whether it was answered in time */
    READ_SUBJECT_REQUESTS("PM-SEC-007"),

    /** recording a personal-data breach as detected, and the moment it was reported */
    RECORD_BREACH("PM-SEC-008"),

    /** an entrance's personal-data breaches, each with the moment it is reportable by and whether it was reported in time */
    READ_BREACHES("PM-SEC-008"),

    /** recording that a firm put one of its people on an entrance under its mandate there, or the day that ended — from the firm's written assignment */
    RECORD_STAFF_ASSIGNMENT("PM-PMC-007"),

    /** an entrance's staff assignments: which firm put which person on it, under which mandate, from when to when */
    READ_STAFF_ASSIGNMENTS("PM-PMC-007"),

    /** raising a work order of an entrance, in its class, and recording the general assembly's decision on it */
    RECORD_WORK_ORDER("PM-MNT-001"),

    /** an entrance's work orders: each with its class, the route the class decides and its history */
    READ_WORK_ORDERS("PM-MNT-001"),

    /** an owner or user reporting a defect of the entrance, with its photos and its location */
    REPORT_DEFECT("PM-MNT-014"),

    /** the defects one has reported oneself, each with its status — another's reports are not among them */
    READ_OWN_DEFECTS("PM-MNT-014"),

    /** an entrance's repair plan in force and its open works — each work's description, class, state and day; no actor, contractor, price history or document */
    READ_PLAN_SUMMARY("PM-ORG-012"),

    /** signing, as oneself, the constative protocol of a breach — as a member of the board, the manager, or an owner or user */
    SIGN_CONSTATIVE_PROTOCOL("PM-DOC-003"),

    /** filing the report of a cashbox audit to the general assembly — the control board's or the controller's own report */
    FILE_CASHBOX_REPORT("PM-GOV-007"),
    /** the board's (or sole manager's) yearly answer whether an association did more than чл. 25 ал. 1 */
    DECLARE_ASSOCIATION_ACTIVITY("PM-REG-012"),

    /** recording, with its evidence, a step of an association's filing after its founding meeting */
    FILE_FOUNDING_EVIDENCE("PM-GOV-012"),

    /** the firm's own revenue ledger: issuing a management-fee invoice in the firm's own series, and reading the series */
    KEEP_FIRM_LEDGER("PM-PMC-009"),

    /** recording that the outgoing side signed a fund handover act on paper, with its evidence and the hash it covers — by the incoming keeper or the administrator */
    RECORD_PAPER_HANDOVER("PM-GOV-018"),

    /** recording that a party — the municipality — may read an entrance's export, from a day through an optional last day, or the last day it ends with — and listing those records */
    RECORD_MUNICIPAL_ACCESS("PM-SEC-001"),

    /** the ЗМДТ statements of users the general assembly adopted for a year, read back as stored — no draft, no book: the municipality's export */
    EXPORT_ZMDT_STATEMENT("PM-REG-006"),

    /** asking the entrance's assistant about its own records — answered only from what the asker may read there, as them */
    ASK_AGENT("PM-AI-006"),

    /** handing one of one's own interactions with the assistant to the entrance's human manager */
    ESCALATE_TO_MANAGER("PM-AI-011"),

    /** the manager's list of the entrance's escalations from the assistant, every read logged */
    READ_ESCALATIONS("PM-AI-011"),

    /** marking one of the entrance's escalations read */
    MARK_ESCALATION_READ("PM-AI-011"),

    /** closing one of the entrance's escalations with a reason */
    CLOSE_ESCALATION("PM-AI-011"),

    /** one interaction's evidence as the log keeps it — what was asked, sent, replied, output and released — opened, every read logged */
    READ_INTERACTION_EVIDENCE("PM-AI-007"),

    /** a firm person's portfolio risk board: one row per entrance they serve, ranked, never a figure merged across entrances (PM-PMC-007/008) */
    READ_RISK_BOARD("PM-PMC-011"),

    /** recording where the entrance's personal data may meet a model: an external EU provider, a local model only, or none */
    SET_PROCESSING_MODE("PM-AI-013"),

    /** reading the entrance's processing mode in force and its dated history */
    READ_PROCESSING_MODE("PM-AI-013"),

    /** recording a model provider's processing agreement (GDPR art. 28): the deployment's, never an entrance's */
    RECORD_PROVIDER_AGREEMENT("PM-AI-013"),

    /** reading the deployment's record of its model providers' processing agreements */
    READ_PROVIDER_AGREEMENTS("PM-AI-013"),

    /** initiating a payment from one's own unit into the entrance's fund account, through the sandbox rail (ADR-007) */
    INITIATE_PAYMENT("PM-SEC-001"),
}

/**
 * What it is asked of. An entrance is the isolation unit (ADR-005); a unit lies in one. The policy reads no table, so
 * it cannot tell whether [OfUnit.unitId] lies in [OfUnit.entranceId]: whoever builds an [OfUnit] takes the entrance
 * from the registry's own record of that unit, never from the caller.
 */
sealed interface Resource {
    /** The entrance it lies in — none for what belongs to the deployment as a whole. */
    val entranceId: UUID?

    /** The deployment itself: its logins. No entrance's role reaches it. */
    data object Deployment : Resource {
        override val entranceId: UUID? = null
    }

    data class OfEntrance(override val entranceId: UUID) : Resource
    data class OfUnit(override val entranceId: UUID, val unitId: UUID) : Resource
}

/**
 * A role a person holds in an entrance on a date — for an owner, with the units of that entrance they hold; for a
 * firm's staff, with the powers delegated to the firm in that entrance that day and delegable then: the names of the
 * [Action]s on the contract's checklist in force (Rule: PM-PMC-005, PM-PMC-017).
 */
data class Held(val role: Role, val entranceId: UUID, val units: Set<UUID> = emptySet(), val powers: Set<String> = emptySet())

/**
 * Where roles come from. They are derived, not copied: the module that owns the fact — a title, a mandate — answers
 * what this person holds in this entrance on this date. The date is the caller's; a source never reads a clock.
 * Each answer names its entrance: one for another entrance than the one asked about is dropped, not trusted.
 */
fun interface RoleSource {
    fun held(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held>

    /**
     * Whether this person administers the deployment on that date (Rule: PM-SEC-001 — SYS_ADMIN). It is a role of no
     * entrance, so it has an answer of its own: nothing [held] says can make an administrator.
     */
    fun administers(who: Asking, asAt: LocalDate): Boolean = false
}

/** The answer, with the rule that produced it (ADR-002) — and, when allowed, the role that carried it. */
data class Decision(val allowed: Boolean, val ruleId: String, val role: Role?, val matrixVersion: Int)

/**
 * One line of the matrix: this role may do this, by this rule — for an owner, only in a unit they hold; for a firm's
 * staff, only where this action is among the powers delegated that day ([Held.powers]). SYS_ADMIN's lines are the deployment's.
 */
data class Permit(val action: Action, val role: Role, val ruleId: String, val ownUnitOnly: Boolean = false, val delegatedOnly: Boolean = false)

/**
 * Who may do what (ADR-002): the чл. 7 ал. 4 matrix, once, evaluated over the roles held on a date. Nothing is allowed
 * that the matrix does not name. The date is a required argument: a past question is an ordinary call.
 */
@Service
class Policy(private val sources: List<RoleSource>) {

    /** The roles held in an entrance. SYS_ADMIN is never among them: a source answering it for an entrance is not believed. */
    // Rule: PM-SEC-001
    fun rolesOf(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held> =
        if (nobody(who)) emptySet()
        else sources.flatMapTo(mutableSetOf()) { source -> source.held(who, entranceId, asAt).filter { it.entranceId == entranceId && it.role != Role.SYS_ADMIN } }

    // Rule: PM-SEC-001
    fun administers(who: Asking, asAt: LocalDate): Boolean = !nobody(who) && sources.any { it.administers(who, asAt) }

    // Rule: PM-BOOK-006
    // Rule: PM-SEC-001
    fun decide(who: Asking, action: Action, resource: Resource, asAt: LocalDate): Decision {
        val held = resource.entranceId?.let { rolesOf(who, it, asAt) }.orEmpty()
        val permit = MATRIX.firstOrNull { line ->
            line.action == action &&
                (if (line.role == Role.SYS_ADMIN) ADMINISTERED[action]?.isInstance(resource) == true && administers(who, asAt) else held.any { carries(it, line, resource) })
        } ?: return Decision(false, action.governedBy, null, MATRIX_VERSION)
        return Decision(true, permit.ruleId, permit.role, MATRIX_VERSION)
    }

    /**
     * What is asked of no one entrance, allowed when the person may do it in any of these (the owner's decision R2a on
     * #322): the administrator's line on the deployment, otherwise the first of [entranceIds] whose roles carry it. The
     * caller names the entrances — the policy reads no table.
     */
    // Rule: PM-SEC-001
    fun decideInAny(who: Asking, action: Action, entranceIds: Collection<UUID>, asAt: LocalDate): Decision =
        decide(who, action, Resource.Deployment, asAt).takeIf { it.allowed }
            ?: entranceIds.asSequence().map { decide(who, action, Resource.OfEntrance(it), asAt) }.firstOrNull { it.allowed }
            ?: Decision(false, action.governedBy, null, MATRIX_VERSION)

    private fun nobody(who: Asking) = who.login == null && who.party == null

    // Rule: PM-PMC-005
    private fun carries(held: Held, line: Permit, resource: Resource): Boolean =
        held.role == line.role && (!line.ownUnitOnly || (resource is Resource.OfUnit && resource.unitId in held.units)) &&
            (!line.delegatedOnly || line.action.name in held.powers)

    companion object {
        /** Raised with every change to [MATRIX]; a test pins the content to the number (PM-SEC-001: testable and versioned). */
        const val MATRIX_VERSION = 58

        /**
         * The book: the management board or the manager, the control board or the controller, and the owner for their
         * own data — nobody else. Anonymising it: the manager and the board, who keep it — the controller reads and
         * does not write (PM-GOV-008). Disclosing its extract to the Ministry of Interior on a lawful request: the manager
         * and the board, who keep it and record the request — not the controller, who writes nothing (PM-SEC-003). Who a login is, who holds an entrance's offices, and what the general assembly decided
         * on paper before the entrance came here: the deployment's administrator — and nobody else (the last the owner's
         * decision on #396, 2026-10-31). The owners' petition: an owner of the entrance on the day, signing for themselves, and no
         * office as such (PM-GA-003). A holder of a right of use is not among them pending counsel: whether they may
         * demand an assembly is the same open question as whose ideal parts count. Convening in an office: the board,
         * the manager, the control board or controller — and no cashier, firm or owner as such (PM-GA-002). A proxy:
         * an owner or a holder of use appoints their own; a written authorisation handed over is recorded by whoever
         * runs the assembly it is for — an office, or the owner who convened on a petition — which of them it is being the
         * assembly's to say (PM-GA-009). The register of who is present is kept the same way, by whoever runs the
         * assembly, and by them its quorum is weighed and a sitting opened (PM-GA-012). A unit's charges: its owner, for their own unit (PM-SEC-002), the manager and the board, who
         * certify a unit's obligations (PM-DEBT-007), and the controller, who reads everything (PM-GOV-008). An entrance's
         * arrears — other persons' debts: the manager and the board, who pursue them (PM-DEBT-003), and the controller —
         * no owner as such. A member of a unit's household tied to a party — an occupant — reads that unit's charges and no
         * other's, and of them only those dated from the first day of their stay, with no total (money's window, from the
         * book's household entry: SEC-OCC2, PM-SEC-002) — not the unit's debts by owner nor its certificates, which name persons (READ_UNIT_OWNER_DEBTS, read
         * as the charges are by everyone else) — and the notices posted at the entrance, each assembly's invitation and the notice that its
         * protocol was posted (READ_POSTED_NOTICES, SEC-OCC4) — and nothing else in the matrix: no book, fund, assembly or vote (the owner's decision of 2026-12-26 21:28,
         * PM-SEC-002). The cashier, a holder of use and a firm's staff are given neither: no rule says so,
         * pending counsel. A declaration for the book: an owner or a user files their own, for a unit they hold
         * (PM-BOOK-003); one handed in on paper is recorded in its declarant's name by the manager or the board, who enter
         * the book from the owner's declaration (PM-BOOK-005) — not the controller, who writes nothing (PM-GOV-008). The
         * book's entries — an entrance's units, a unit's owners and users, its household, its animals, its absences, the rights its owner and user agreed — are
         * entered the same way, by the manager or the board (PM-BOOK-005, PM-BOOK-002): an owner or a user changes them by
         * declaring (PM-BOOK-003), never by writing the book, nor recording their own title, themselves. An entrance's
         * mandates and how each stands: the manager and the board, whose election comes due (PM-GOV-005), the controller,
         * who reads everything (PM-GOV-008), and the administrator, who records them — no owner as such. An entrance's
         * assemblies and the owners' petitions to convene one: anyone holding a role in it — an owner, for whom they are
         * condominium-level matters (PM-SEC-002), a holder of use, the offices and the cashier; who owns more than the
         * law's share behind a higher quorum is another person's holding, for the manager, the board and the controller
         * only (the owner's decisions R1 on #247, 2026-10-22, and P1, 2026-10-23). A vote at a sitting is recorded by
         * whoever runs the assembly, as its register is kept — an office, or the owner who convened on a petition (the
         * owner's decision of 2026-10-24). The list of entrances shows each person the entrances where they hold a role
         * on the day — whichever role, as an entrance's units are read — and the administrator every one; a party is
         * registered by the administrator and by the manager or the board of any entrance, who enter the titles that name
         * it (PM-BOOK-005); an entrance by the administrator only, no entrance's office (the owner's decisions R1a, R2a,
         * R3a on #322, 2026-10-29). Who read a paper decision's custodian — a log that names persons: the manager, the
         * board and the controller, who reads everything (PM-GOV-008) — not the administrator, who records the decisions,
         * nor an owner as such (the owner's decision Q1a on #497, 2026-11-22). An entrance's internal rules: a version is
         * recorded by the administrator, and read by the owners, the holders of use, the manager, the board, the
         * controller and the administrator — no cashier (the owner's decision of 2026-11-29). An entrance's documented
         * deviations from a statutory precondition — compliance reporting: the manager and the board, who answer for them
         * (PM-SYS-006), and the controller, who reads everything (PM-GOV-008) — no owner as such, nor the administrator,
         * pending the owner's answer. A data subject's request and a personal-data breach: recorded, answered and
         * reported by the manager and the board, who keep the book and answer for the data in it (PM-BOOK-006), and read by
         * them and the controller, who reads everything and writes nothing (PM-GOV-008) — no owner as such, nor the
         * administrator, who reads no book (PM-SEC-007, PM-SEC-008). A firm's staff assignment (ADR-002 amendment
         * 2026-12-22): recorded by the administrator, who records the firm's mandate it serves under, and read by the
         * manager, the board and the controller beside the mandates they read — both defaults pending the owner (PM-PMC-007).
         * PMC_STAFF is derived from an assignment in force under a firm's mandate in force. A firm's staff may do what
         * the sole manager may — the executive powers the assembly delegates to a firm (PM-PMC-004) — and of that only
         * what the contract's checklist in force that day delegates, of the acts the law module marks delegable
         * (PM-PMC-005, PM-PMC-017): one line per manager's line, each carried only by a delegated power. The law's list
         * is the recommended answer to #957, released without legal sign-off; keeping the accounts is on it, while the чл. 410
         * claim and the certificate of obligations are acts of their own that are not (#1263). An entrance's work orders: raised,
         * and the assembly's decision on each recorded, by the manager and the board, who carry out the works (PM-MNT-001);
         * read by them and the controller, who reads everything (PM-GOV-008) — no owner as such: no rule gives one (MNT-01).
         * The report of a cashbox audit: filed by the control board or the controller alone — the one write PM-GOV-008
         * leaves it, its own reports (PM-GOV-007); no firm's staff line, since it is no manager's power (CMP-23). The
         * evidence of an association's filing after its founding meeting: recorded by the manager and the board — the rule
         * names the chair, and the policy holds no chair apart from the board (PM-GOV-012). An entrance's compliance
         * calendar: the manager and the board, who keep it — reassigning an obligation and naming its evidence — and the
         * controller, who reads everything (PM-GOV-008); a firm's staff only as delegated (PM-PMC-005) (PM-MNT-006). The
         * constative protocol of a breach: signed, each for themselves, by the board's members, the manager, an owner or a
         * user — the signatories the law names (PM-DOC-003); which of them a given protocol needs is evidence's to say from
         * the governance in office, not the matrix's. The firm's own revenue ledger and its invoice series — the firm's
         * books, not any entrance's: kept by the deployment's administrator, on the deployment, and by no office of an
         * entrance nor a firm's staff, pending the owner (PM-PMC-009). The parties registered in no
         * entrance — ids, and the entrances their mandates show: the deployment's administrator, who registers parties
         * and records mandates, and nobody else; no name is in it, so it reads no book (the owner's decision on #451, 2026-12-26). The municipality
         * (MUN, a read-only export): recorded by the entrance's manager or board, and given one line — the adopted ЗМДТ
         * statement of users (PM-REG-006); no draft, no book, no charges (the owner's decision of 2026-12-26 21:28).
         */
        /**
         * What each of the administrator's actions is asked of. A line of theirs is carried on that kind of resource
         * and on no other: a login is the deployment's, a mandate an entrance's.
         */
        val ADMINISTERED: Map<Action, Class<out Resource>> = mapOf(
            Action.TIE_LOGIN to Resource.Deployment::class.java,
            Action.RECORD_MANDATE to Resource.OfEntrance::class.java,
            Action.RECORD_PAPER_DECISION to Resource.OfEntrance::class.java,
            Action.READ_MANDATES to Resource.OfEntrance::class.java,
            Action.LIST_ENTRANCE to Resource.OfEntrance::class.java,
            Action.REGISTER_PARTY to Resource.Deployment::class.java,
            Action.LIST_UNATTACHED_PARTIES to Resource.Deployment::class.java,
            Action.REGISTER_ENTRANCE to Resource.Deployment::class.java,
            Action.RECORD_HOUSE_RULES to Resource.OfEntrance::class.java,
            Action.READ_HOUSE_RULES to Resource.OfEntrance::class.java,
            Action.RECORD_STAFF_ASSIGNMENT to Resource.OfEntrance::class.java,
            Action.KEEP_FIRM_LEDGER to Resource.Deployment::class.java,
            Action.RECORD_PAPER_HANDOVER to Resource.OfEntrance::class.java,
            Action.RECORD_PROVIDER_AGREEMENT to Resource.Deployment::class.java,
            Action.READ_PROVIDER_AGREEMENTS to Resource.Deployment::class.java,
        )

        /**
         * The manager's acts no firm's staff line mirrors: not on the law's list of delegable acts, nor held back there
         * with a ground — a row of that list is released only by the owner (PM-LAW-006), so until one is, the act stays
         * with the manager and the board (PM-PMC-017: an act not delegated stays with the chair).
         */
        // Rule: PM-PMC-005, PM-PMC-017
        private val HELD_FROM_STAFF: Set<Action> = setOf(Action.READ_INTERACTION_EVIDENCE, Action.MARK_ESCALATION_READ, Action.CLOSE_ESCALATION)

        // Rule: PM-PMC-005
        // Rule: PM-PMC-017
        val MATRIX: List<Permit> = listOf(
            Permit(Action.READ_BOOK, Role.BM, "PM-BOOK-006"),
            Permit(Action.READ_BOOK, Role.MB, "PM-BOOK-006"),
            Permit(Action.READ_BOOK, Role.CTL, "PM-BOOK-006"),
            Permit(Action.READ_UNIT_BOOK_DATA, Role.BM, "PM-BOOK-006"),
            Permit(Action.READ_UNIT_BOOK_DATA, Role.MB, "PM-BOOK-006"),
            Permit(Action.READ_UNIT_BOOK_DATA, Role.CTL, "PM-BOOK-006"),
            Permit(Action.READ_UNIT_BOOK_DATA, Role.OWN, "PM-BOOK-006", ownUnitOnly = true),
            Permit(Action.DISCLOSE_BOOK, Role.BM, "PM-SEC-003"),
            Permit(Action.DISCLOSE_BOOK, Role.MB, "PM-SEC-003"),
            Permit(Action.ANONYMISE_BOOK, Role.BM, "PM-BOOK-010"),
            Permit(Action.ANONYMISE_BOOK, Role.MB, "PM-BOOK-010"),
            Permit(Action.TIE_LOGIN, Role.SYS_ADMIN, "PM-SEC-001"),
            Permit(Action.RECORD_MANDATE, Role.SYS_ADMIN, "PM-SEC-001"),
            Permit(Action.RECORD_PAPER_DECISION, Role.SYS_ADMIN, "PM-SEC-001"),
            // TODO(legal): PM-GA-003 — whether a holder of a right of use may demand an assembly (the two lines below)
            Permit(Action.SIGN_PETITION, Role.OWN, "PM-GA-003"),
            Permit(Action.CONVENE_ON_PETITION, Role.OWN, "PM-GA-003"),
            Permit(Action.CONVENE_ASSEMBLY, Role.BM, "PM-GA-002"),
            Permit(Action.CONVENE_ASSEMBLY, Role.MB, "PM-GA-002"),
            Permit(Action.CONVENE_ASSEMBLY, Role.CTL, "PM-GA-002"),
            Permit(Action.APPOINT_PROXY, Role.OWN, "PM-GA-009"),
            Permit(Action.APPOINT_PROXY, Role.USR, "PM-GA-009"),
            Permit(Action.RECORD_PROXY, Role.BM, "PM-GA-009"),
            Permit(Action.RECORD_PROXY, Role.MB, "PM-GA-009"),
            Permit(Action.RECORD_PROXY, Role.CTL, "PM-GA-009"),
            Permit(Action.RECORD_PROXY, Role.OWN, "PM-GA-009"),
            Permit(Action.KEEP_REGISTER, Role.BM, "PM-GA-012"),
            Permit(Action.KEEP_REGISTER, Role.MB, "PM-GA-012"),
            Permit(Action.KEEP_REGISTER, Role.CTL, "PM-GA-012"),
            Permit(Action.KEEP_REGISTER, Role.OWN, "PM-GA-012"),
            Permit(Action.READ_UNIT_CHARGES, Role.OWN, "PM-SEC-002", ownUnitOnly = true),
            Permit(Action.READ_UNIT_CHARGES, Role.OCC, "PM-SEC-002", ownUnitOnly = true),
            Permit(Action.READ_UNIT_CHARGES, Role.BM, "PM-DEBT-007"),
            Permit(Action.READ_UNIT_CHARGES, Role.MB, "PM-DEBT-007"),
            Permit(Action.READ_UNIT_CHARGES, Role.CTL, "PM-GOV-008"),
            Permit(Action.READ_UNIT_OWNER_DEBTS, Role.OWN, "PM-SEC-002", ownUnitOnly = true),
            Permit(Action.READ_UNIT_OWNER_DEBTS, Role.BM, "PM-DEBT-007"),
            Permit(Action.READ_UNIT_OWNER_DEBTS, Role.MB, "PM-DEBT-007"),
            Permit(Action.READ_UNIT_OWNER_DEBTS, Role.CTL, "PM-GOV-008"),
            Permit(Action.READ_ENTRANCE_ARREARS, Role.BM, "PM-DEBT-003"),
            Permit(Action.READ_ENTRANCE_ARREARS, Role.MB, "PM-DEBT-003"),
            Permit(Action.READ_ENTRANCE_ARREARS, Role.CTL, "PM-GOV-008"),
            Permit(Action.FILE_DECLARATION, Role.OWN, "PM-BOOK-003", ownUnitOnly = true),
            Permit(Action.FILE_DECLARATION, Role.USR, "PM-BOOK-003", ownUnitOnly = true),
            Permit(Action.RECORD_DECLARATION, Role.BM, "PM-BOOK-005"),
            Permit(Action.RECORD_DECLARATION, Role.MB, "PM-BOOK-005"),
            Permit(Action.ENTER_BOOK, Role.BM, "PM-BOOK-005"),
            Permit(Action.ENTER_BOOK, Role.MB, "PM-BOOK-005"),
            Permit(Action.READ_MANDATES, Role.BM, "PM-GOV-005"),
            Permit(Action.READ_MANDATES, Role.MB, "PM-GOV-005"),
            Permit(Action.READ_MANDATES, Role.CTL, "PM-GOV-008"),
            Permit(Action.READ_MANDATES, Role.SYS_ADMIN, "PM-SEC-001"),
            Permit(Action.OPEN_SITTING, Role.BM, "PM-GA-012"),
            Permit(Action.OPEN_SITTING, Role.MB, "PM-GA-012"),
            Permit(Action.OPEN_SITTING, Role.CTL, "PM-GA-012"),
            Permit(Action.OPEN_SITTING, Role.OWN, "PM-GA-012"),
            Permit(Action.READ_FUND, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_FUND, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_FUND, Role.CTL, "PM-GOV-008"),
            Permit(Action.READ_FUND, Role.OWN, "PM-SEC-002"),
            Permit(Action.READ_FUND_PARTIES, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_FUND_PARTIES, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_FUND_PARTIES, Role.CTL, "PM-GOV-008"),
            Permit(Action.KEEP_ACCOUNTS, Role.BM, "PM-SEC-001"),
            Permit(Action.KEEP_ACCOUNTS, Role.MB, "PM-SEC-001"),
            // held apart from keeping the accounts, so that the books can be delegated to a firm and these cannot (PM-PMC-017)
            Permit(Action.ISSUE_ENFORCEMENT_PACKET, Role.BM, "PM-SEC-001"),
            Permit(Action.ISSUE_ENFORCEMENT_PACKET, Role.MB, "PM-SEC-001"),
            Permit(Action.ISSUE_OBLIGATION_CERTIFICATE, Role.BM, "PM-SEC-001"),
            Permit(Action.ISSUE_OBLIGATION_CERTIFICATE, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_UNITS, Role.OWN, "PM-SEC-001"),
            Permit(Action.READ_UNITS, Role.USR, "PM-SEC-001"),
            Permit(Action.READ_UNITS, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_UNITS, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_UNITS, Role.CTL, "PM-SEC-001"),
            Permit(Action.READ_UNITS, Role.CSH, "PM-SEC-001"),
            Permit(Action.READ_ASSEMBLY, Role.OWN, "PM-SEC-002"),
            Permit(Action.READ_ASSEMBLY, Role.USR, "PM-SEC-001"),
            Permit(Action.READ_ASSEMBLY, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_ASSEMBLY, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_ASSEMBLY, Role.CTL, "PM-GOV-008"),
            Permit(Action.READ_ASSEMBLY, Role.CSH, "PM-SEC-001"),
            // the notices posted at the entrance: everyone holding a role in it, an occupant too — they are posted for all who live there (SEC-OCC4)
            Permit(Action.READ_POSTED_NOTICES, Role.OWN, "PM-SEC-002"),
            Permit(Action.READ_POSTED_NOTICES, Role.USR, "PM-SEC-001"),
            Permit(Action.READ_POSTED_NOTICES, Role.OCC, "PM-SEC-002"),
            Permit(Action.READ_POSTED_NOTICES, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_POSTED_NOTICES, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_POSTED_NOTICES, Role.CTL, "PM-GOV-008"),
            Permit(Action.READ_POSTED_NOTICES, Role.CSH, "PM-SEC-001"),
            Permit(Action.READ_CONCENTRATION, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_CONCENTRATION, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_CONCENTRATION, Role.CTL, "PM-GOV-008"),
            Permit(Action.RECORD_VOTE, Role.BM, "PM-SEC-001"),
            Permit(Action.RECORD_VOTE, Role.MB, "PM-SEC-001"),
            Permit(Action.RECORD_VOTE, Role.CTL, "PM-SEC-001"),
            Permit(Action.RECORD_VOTE, Role.OWN, "PM-SEC-001"),
            Permit(Action.READ_VOTES, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_VOTES, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_VOTES, Role.CTL, "PM-GOV-008"),
            Permit(Action.LIST_ENTRANCE, Role.OWN, "PM-SEC-001"),
            Permit(Action.LIST_ENTRANCE, Role.USR, "PM-SEC-001"),
            Permit(Action.LIST_ENTRANCE, Role.BM, "PM-SEC-001"),
            Permit(Action.LIST_ENTRANCE, Role.MB, "PM-SEC-001"),
            Permit(Action.LIST_ENTRANCE, Role.CTL, "PM-SEC-001"),
            Permit(Action.LIST_ENTRANCE, Role.CSH, "PM-SEC-001"),
            Permit(Action.LIST_ENTRANCE, Role.SYS_ADMIN, "PM-SEC-001"),
            Permit(Action.REGISTER_PARTY, Role.BM, "PM-BOOK-005"),
            Permit(Action.REGISTER_PARTY, Role.MB, "PM-BOOK-005"),
            Permit(Action.REGISTER_PARTY, Role.SYS_ADMIN, "PM-SEC-001"),
            Permit(Action.LIST_UNATTACHED_PARTIES, Role.SYS_ADMIN, "PM-SEC-001"),
            Permit(Action.REGISTER_ENTRANCE, Role.SYS_ADMIN, "PM-SEC-001"),
            Permit(Action.READ_PAPER_DECISION_READS, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_PAPER_DECISION_READS, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_PAPER_DECISION_READS, Role.CTL, "PM-GOV-008"),
            Permit(Action.RECORD_HOUSE_RULES, Role.SYS_ADMIN, "PM-SEC-001"),
            Permit(Action.READ_HOUSE_RULES, Role.OWN, "PM-SEC-001"),
            Permit(Action.READ_HOUSE_RULES, Role.USR, "PM-SEC-001"),
            Permit(Action.READ_HOUSE_RULES, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_HOUSE_RULES, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_HOUSE_RULES, Role.CTL, "PM-SEC-001"),
            Permit(Action.READ_HOUSE_RULES, Role.SYS_ADMIN, "PM-SEC-001"),
            Permit(Action.READ_DEVIATIONS, Role.BM, "PM-SYS-006"),
            Permit(Action.READ_DEVIATIONS, Role.MB, "PM-SYS-006"),
            Permit(Action.READ_DEVIATIONS, Role.CTL, "PM-GOV-008"),
            Permit(Action.READ_BINDING_DECISIONS, Role.OWN, "PM-ORG-012"),
            Permit(Action.READ_BINDING_DECISIONS, Role.USR, "PM-ORG-012"),
            Permit(Action.READ_BINDING_DECISIONS, Role.BM, "PM-SEC-001"),
            Permit(Action.READ_BINDING_DECISIONS, Role.MB, "PM-SEC-001"),
            Permit(Action.READ_BINDING_DECISIONS, Role.CTL, "PM-GOV-008"),
            Permit(Action.READ_BINDING_DECISIONS, Role.CSH, "PM-SEC-001"),
            Permit(Action.RECORD_SUBJECT_REQUEST, Role.BM, "PM-SEC-007"),
            Permit(Action.RECORD_SUBJECT_REQUEST, Role.MB, "PM-SEC-007"),
            Permit(Action.READ_SUBJECT_REQUESTS, Role.BM, "PM-SEC-007"),
            Permit(Action.READ_SUBJECT_REQUESTS, Role.MB, "PM-SEC-007"),
            Permit(Action.READ_SUBJECT_REQUESTS, Role.CTL, "PM-GOV-008"),
            Permit(Action.RECORD_BREACH, Role.BM, "PM-SEC-008"),
            Permit(Action.RECORD_BREACH, Role.MB, "PM-SEC-008"),
            Permit(Action.READ_BREACHES, Role.BM, "PM-SEC-008"),
            Permit(Action.READ_BREACHES, Role.MB, "PM-SEC-008"),
            Permit(Action.READ_BREACHES, Role.CTL, "PM-GOV-008"),
            Permit(Action.RECORD_STAFF_ASSIGNMENT, Role.SYS_ADMIN, "PM-PMC-007"),
            // the firm's own ledger is the deployment's, never an entrance's: no office of an entrance keeps it (PM-PMC-009)
            Permit(Action.KEEP_FIRM_LEDGER, Role.SYS_ADMIN, "PM-PMC-009"),
            Permit(Action.READ_STAFF_ASSIGNMENTS, Role.BM, "PM-PMC-007"),
            Permit(Action.READ_STAFF_ASSIGNMENTS, Role.MB, "PM-PMC-007"),
            Permit(Action.READ_STAFF_ASSIGNMENTS, Role.CTL, "PM-GOV-008"),
            Permit(Action.RECORD_WORK_ORDER, Role.BM, "PM-MNT-001"),
            Permit(Action.RECORD_WORK_ORDER, Role.MB, "PM-MNT-001"),
            Permit(Action.READ_WORK_ORDERS, Role.BM, "PM-MNT-001"),
            Permit(Action.READ_WORK_ORDERS, Role.MB, "PM-MNT-001"),
            Permit(Action.READ_WORK_ORDERS, Role.CTL, "PM-GOV-008"),
            Permit(Action.REPORT_DEFECT, Role.OWN, "PM-MNT-014"),
            Permit(Action.REPORT_DEFECT, Role.USR, "PM-MNT-014"),
            Permit(Action.READ_OWN_DEFECTS, Role.OWN, "PM-MNT-014"),
            Permit(Action.READ_OWN_DEFECTS, Role.USR, "PM-MNT-014"),
            // the decisions bind owners and users, so they see the plans outstanding: a narrow read, never the work orders (PM-ORG-012; the owner, #1156)
            Permit(Action.READ_PLAN_SUMMARY, Role.OWN, "PM-ORG-012"),
            Permit(Action.READ_PLAN_SUMMARY, Role.USR, "PM-ORG-012"),
            Permit(Action.FILE_CASHBOX_REPORT, Role.CTL, "PM-GOV-007"),
            Permit(Action.DECLARE_ASSOCIATION_ACTIVITY, Role.BM, "PM-REG-012"),   // the sole manager is the board of one
            Permit(Action.DECLARE_ASSOCIATION_ACTIVITY, Role.MB, "PM-REG-012"),
            // the board preserves the protocols' paper originals (PM-GA-022); the sole manager is the board of one
            Permit(Action.RECORD_PROTOCOL_ARCHIVE, Role.MB, "PM-GA-022"),
            Permit(Action.RECORD_PROTOCOL_ARCHIVE, Role.BM, "PM-GA-022"),
            Permit(Action.FILE_FOUNDING_EVIDENCE, Role.BM, "PM-GOV-012"),
            Permit(Action.FILE_FOUNDING_EVIDENCE, Role.MB, "PM-GOV-012"),
            Permit(Action.READ_OBLIGATIONS, Role.BM, "PM-MNT-006"),
            Permit(Action.READ_OBLIGATIONS, Role.MB, "PM-MNT-006"),
            Permit(Action.READ_OBLIGATIONS, Role.CTL, "PM-GOV-008"),
            Permit(Action.KEEP_OBLIGATIONS, Role.BM, "PM-MNT-006"),
            Permit(Action.KEEP_OBLIGATIONS, Role.MB, "PM-MNT-006"),
            Permit(Action.SIGN_CONSTATIVE_PROTOCOL, Role.MB, "PM-DOC-003"),
            Permit(Action.SIGN_CONSTATIVE_PROTOCOL, Role.BM, "PM-DOC-003"),
            Permit(Action.SIGN_CONSTATIVE_PROTOCOL, Role.OWN, "PM-DOC-003"),
            Permit(Action.SIGN_CONSTATIVE_PROTOCOL, Role.USR, "PM-DOC-003"),
            // the outgoing side's paper signature of the handover act, recorded by the incoming keeper or the administrator (PM-GOV-018)
            Permit(Action.RECORD_PAPER_HANDOVER, Role.BM, "PM-GOV-018"),
            Permit(Action.RECORD_PAPER_HANDOVER, Role.MB, "PM-GOV-018"),
            Permit(Action.RECORD_PAPER_HANDOVER, Role.SYS_ADMIN, "PM-GOV-018"),
            // the municipality's export: granted by the manager or the board, and the one line MUN holds (the owner, 2026-12-26 21:28)
            Permit(Action.RECORD_MUNICIPAL_ACCESS, Role.BM, "PM-SEC-001"),
            Permit(Action.RECORD_MUNICIPAL_ACCESS, Role.MB, "PM-SEC-001"),
            Permit(Action.EXPORT_ZMDT_STATEMENT, Role.MUN, "PM-REG-006"),
            // the assistant: the owners, users and offices of the entrance ask it, answered from their own reads alone (PM-AI-006);
            // not an occupant, whose lines stay their unit's charges and the notices posted at the entrance (SEC-OCC, SEC-OCC4)
            Permit(Action.ASK_AGENT, Role.OWN, "PM-AI-006"),
            Permit(Action.ASK_AGENT, Role.USR, "PM-AI-006"),
            Permit(Action.ASK_AGENT, Role.BM, "PM-AI-006"),
            Permit(Action.ASK_AGENT, Role.MB, "PM-AI-006"),
            Permit(Action.ASK_AGENT, Role.CTL, "PM-AI-006"),
            Permit(Action.ASK_AGENT, Role.CSH, "PM-AI-006"),
            // the route to the human manager (PM-AI-011): whoever may ask may hand their interaction on; the manager or the board reads the list,
            // and a firm's staff where the checklist delegates it (the derived PMC_STAFF line below)
            Permit(Action.ESCALATE_TO_MANAGER, Role.OWN, "PM-AI-011"),
            Permit(Action.ESCALATE_TO_MANAGER, Role.USR, "PM-AI-011"),
            Permit(Action.ESCALATE_TO_MANAGER, Role.BM, "PM-AI-011"),
            Permit(Action.ESCALATE_TO_MANAGER, Role.MB, "PM-AI-011"),
            Permit(Action.ESCALATE_TO_MANAGER, Role.CTL, "PM-AI-011"),
            Permit(Action.ESCALATE_TO_MANAGER, Role.CSH, "PM-AI-011"),
            Permit(Action.READ_ESCALATIONS, Role.BM, "PM-AI-011"),
            Permit(Action.READ_ESCALATIONS, Role.MB, "PM-AI-011"),   // an entrance run by a board has no BM: the board reads them
            // the manager or the board marks one read and closes it with a reason (#1308). Not a firm's staff (HELD_FROM_STAFF): the
            // acts are on no delegable list, and adding them takes a sign-off row of their own (PM-LAW-006) — the strictest reading
            Permit(Action.MARK_ESCALATION_READ, Role.BM, "PM-AI-011"),
            Permit(Action.MARK_ESCALATION_READ, Role.MB, "PM-AI-011"),
            Permit(Action.CLOSE_ESCALATION, Role.BM, "PM-AI-011"),
            Permit(Action.CLOSE_ESCALATION, Role.MB, "PM-AI-011"),
            // an interaction's evidence (PM-AI-007), every attempt kept (PM-SEC-004): no rule names its reader. The manager and the board
            // alone is the recommended reading, taken under the owner's standing release ("take all recommended answers", Stoyan
            // 2026-12-26) — no legal sign-off (#1369). Not the controller, the asker as such, nor a firm's staff (HELD_FROM_STAFF)
            Permit(Action.READ_INTERACTION_EVIDENCE, Role.BM, "PM-AI-007"),
            Permit(Action.READ_INTERACTION_EVIDENCE, Role.MB, "PM-AI-007"),
            // the entrance's processing mode (PM-AI-013): its manager or board, and a firm's staff where the checklist delegates it
            Permit(Action.SET_PROCESSING_MODE, Role.BM, "PM-AI-013"),
            Permit(Action.SET_PROCESSING_MODE, Role.MB, "PM-AI-013"),
            Permit(Action.READ_PROCESSING_MODE, Role.BM, "PM-AI-013"),
            Permit(Action.READ_PROCESSING_MODE, Role.MB, "PM-AI-013"),
            Permit(Action.READ_PROCESSING_MODE, Role.CTL, "PM-AI-013"),   // the controller reads everything and writes nothing (PM-GOV-008)
            // the model provider's processing agreement: a fact of the deployment its administrator records and reads, no entrance's book (ADR-002, 2026-10-10)
            Permit(Action.RECORD_PROVIDER_AGREEMENT, Role.SYS_ADMIN, "PM-AI-013"),
            Permit(Action.READ_PROVIDER_AGREEMENTS, Role.SYS_ADMIN, "PM-AI-013"),
            // a payment into the entrance's fund (RAIL-1b, ADR-007, sandbox only): whoever carries the unit's charges — "owners, users or
            // occupants" (PM-DEBT-003, PM-FEE-006) — for their own unit only (PM-SEC-002). OCC is the recommended reading, recorded as an
            // assumption under the owner's standing release (Stoyan, 2026-12-30: "Take recommended answers"); no legal sign-off. No office
            // initiates another's payment, no firm's staff (no BM line, so none is derived), and no line for the agent (PM-AI-008)
            Permit(Action.INITIATE_PAYMENT, Role.OWN, "PM-SEC-001", ownUnitOnly = true),
            Permit(Action.INITIATE_PAYMENT, Role.USR, "PM-SEC-001", ownUnitOnly = true),
            Permit(Action.INITIATE_PAYMENT, Role.OCC, "PM-SEC-001", ownUnitOnly = true),
            // the firm's risk board, per entrance: a staff member reads only the entrances their assignment there carries PMC_STAFF in (PM-PMC-007),
            // and only where the firm's checklist delegates it, as every staff line (PM-PMC-005) — no office of the entrance holds it (PM-PMC-011)
            Permit(Action.READ_RISK_BOARD, Role.PMC_STAFF, "PM-PMC-011", delegatedOnly = true),
        ).let { offices -> offices + offices.filter { it.role == Role.BM && it.action !in HELD_FROM_STAFF }.map { Permit(it.action, Role.PMC_STAFF, "PM-PMC-005", delegatedOnly = true) } }
    }
}
