package zues.app.policy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

/** Who may do what (ADR-002), over roles a test hands in with their dates: the matrix, the default, the date and the unit. */
class PolicyTest {

    private val entrance = UUID.randomUUID()
    private val another = UUID.randomUUID()
    private val flat1 = UUID.randomUUID()
    private val flat2 = UUID.randomUUID()
    private val day = LocalDate.of(2026, 10, 9)

    private fun person() = Asking(Login("https://id.example.test/realms/domuvai", UUID.randomUUID().toString()), UUID.randomUUID())

    /** A holding as a test writes it: this party, this entrance, from a day up to and not including another. */
    private data class Dated(val party: UUID, val entranceId: UUID, val held: Held, val from: LocalDate, val until: LocalDate?)

    private val holdings = mutableListOf<Dated>()
    private val policy = Policy(
        listOf(
            RoleSource { who, entranceId, asAt ->
                holdings.filter { it.party == who.party && it.entranceId == entranceId && !asAt.isBefore(it.from) && (it.until == null || asAt.isBefore(it.until)) }
                    .mapTo(mutableSetOf()) { it.held }
            },
        ),
    )

    private fun holds(who: Asking, role: Role, units: Set<UUID> = emptySet(), from: LocalDate = day.minusYears(1), until: LocalDate? = null, at: UUID = entrance) {
        holdings += Dated(who.party!!, at, Held(role, at, units), from, until)
    }

    private fun holder(role: Role, units: Set<UUID> = emptySet()) = person().also { holds(it, role, units) }

    @Test
    fun `PM-SEC-001 the matrix is exactly these lines at this version — a change to it is a change to the number`() {
        val lines = Policy.MATRIX.map { "${it.action} ${it.role} ${it.ruleId}${if (it.ownUnitOnly) " own unit" else ""}${if (it.delegatedOnly) " delegated" else ""}" }
        assertThat(Policy.MATRIX_VERSION to lines).isEqualTo(
            58 to listOf(
                "READ_BOOK BM PM-BOOK-006",
                "READ_BOOK MB PM-BOOK-006",
                "READ_BOOK CTL PM-BOOK-006",
                "READ_UNIT_BOOK_DATA BM PM-BOOK-006",
                "READ_UNIT_BOOK_DATA MB PM-BOOK-006",
                "READ_UNIT_BOOK_DATA CTL PM-BOOK-006",
                "READ_UNIT_BOOK_DATA OWN PM-BOOK-006 own unit",
                "DISCLOSE_BOOK BM PM-SEC-003",
                "DISCLOSE_BOOK MB PM-SEC-003",
                "ANONYMISE_BOOK BM PM-BOOK-010",
                "ANONYMISE_BOOK MB PM-BOOK-010",
                "TIE_LOGIN SYS_ADMIN PM-SEC-001",
                "RECORD_MANDATE SYS_ADMIN PM-SEC-001",
                "RECORD_PAPER_DECISION SYS_ADMIN PM-SEC-001",
                "SIGN_PETITION OWN PM-GA-003",
                "CONVENE_ON_PETITION OWN PM-GA-003",
                "CONVENE_ASSEMBLY BM PM-GA-002",
                "CONVENE_ASSEMBLY MB PM-GA-002",
                "CONVENE_ASSEMBLY CTL PM-GA-002",
                "APPOINT_PROXY OWN PM-GA-009",
                "APPOINT_PROXY USR PM-GA-009",
                "RECORD_PROXY BM PM-GA-009",
                "RECORD_PROXY MB PM-GA-009",
                "RECORD_PROXY CTL PM-GA-009",
                "RECORD_PROXY OWN PM-GA-009",
                "KEEP_REGISTER BM PM-GA-012",
                "KEEP_REGISTER MB PM-GA-012",
                "KEEP_REGISTER CTL PM-GA-012",
                "KEEP_REGISTER OWN PM-GA-012",
                "READ_UNIT_CHARGES OWN PM-SEC-002 own unit",
                "READ_UNIT_CHARGES OCC PM-SEC-002 own unit",
                "READ_UNIT_CHARGES BM PM-DEBT-007",
                "READ_UNIT_CHARGES MB PM-DEBT-007",
                "READ_UNIT_CHARGES CTL PM-GOV-008",
                "READ_UNIT_OWNER_DEBTS OWN PM-SEC-002 own unit",
                "READ_UNIT_OWNER_DEBTS BM PM-DEBT-007",
                "READ_UNIT_OWNER_DEBTS MB PM-DEBT-007",
                "READ_UNIT_OWNER_DEBTS CTL PM-GOV-008",
                "READ_ENTRANCE_ARREARS BM PM-DEBT-003",
                "READ_ENTRANCE_ARREARS MB PM-DEBT-003",
                "READ_ENTRANCE_ARREARS CTL PM-GOV-008",
                "FILE_DECLARATION OWN PM-BOOK-003 own unit",
                "FILE_DECLARATION USR PM-BOOK-003 own unit",
                "RECORD_DECLARATION BM PM-BOOK-005",
                "RECORD_DECLARATION MB PM-BOOK-005",
                "ENTER_BOOK BM PM-BOOK-005",
                "ENTER_BOOK MB PM-BOOK-005",
                "READ_MANDATES BM PM-GOV-005",
                "READ_MANDATES MB PM-GOV-005",
                "READ_MANDATES CTL PM-GOV-008",
                "READ_MANDATES SYS_ADMIN PM-SEC-001",
                "OPEN_SITTING BM PM-GA-012",
                "OPEN_SITTING MB PM-GA-012",
                "OPEN_SITTING CTL PM-GA-012",
                "OPEN_SITTING OWN PM-GA-012",
                "READ_FUND BM PM-SEC-001",
                "READ_FUND MB PM-SEC-001",
                "READ_FUND CTL PM-GOV-008",
                "READ_FUND OWN PM-SEC-002",
                "READ_FUND_PARTIES BM PM-SEC-001",
                "READ_FUND_PARTIES MB PM-SEC-001",
                "READ_FUND_PARTIES CTL PM-GOV-008",
                "KEEP_ACCOUNTS BM PM-SEC-001",
                "KEEP_ACCOUNTS MB PM-SEC-001",
                "ISSUE_ENFORCEMENT_PACKET BM PM-SEC-001",
                "ISSUE_ENFORCEMENT_PACKET MB PM-SEC-001",
                "ISSUE_OBLIGATION_CERTIFICATE BM PM-SEC-001",
                "ISSUE_OBLIGATION_CERTIFICATE MB PM-SEC-001",
                "READ_UNITS OWN PM-SEC-001",
                "READ_UNITS USR PM-SEC-001",
                "READ_UNITS BM PM-SEC-001",
                "READ_UNITS MB PM-SEC-001",
                "READ_UNITS CTL PM-SEC-001",
                "READ_UNITS CSH PM-SEC-001",
                "READ_ASSEMBLY OWN PM-SEC-002",
                "READ_ASSEMBLY USR PM-SEC-001",
                "READ_ASSEMBLY BM PM-SEC-001",
                "READ_ASSEMBLY MB PM-SEC-001",
                "READ_ASSEMBLY CTL PM-GOV-008",
                "READ_ASSEMBLY CSH PM-SEC-001",
                "READ_POSTED_NOTICES OWN PM-SEC-002",
                "READ_POSTED_NOTICES USR PM-SEC-001",
                "READ_POSTED_NOTICES OCC PM-SEC-002",
                "READ_POSTED_NOTICES BM PM-SEC-001",
                "READ_POSTED_NOTICES MB PM-SEC-001",
                "READ_POSTED_NOTICES CTL PM-GOV-008",
                "READ_POSTED_NOTICES CSH PM-SEC-001",
                "READ_CONCENTRATION BM PM-SEC-001",
                "READ_CONCENTRATION MB PM-SEC-001",
                "READ_CONCENTRATION CTL PM-GOV-008",
                "RECORD_VOTE BM PM-SEC-001",
                "RECORD_VOTE MB PM-SEC-001",
                "RECORD_VOTE CTL PM-SEC-001",
                "RECORD_VOTE OWN PM-SEC-001",
                "READ_VOTES BM PM-SEC-001",
                "READ_VOTES MB PM-SEC-001",
                "READ_VOTES CTL PM-GOV-008",
                "LIST_ENTRANCE OWN PM-SEC-001",
                "LIST_ENTRANCE USR PM-SEC-001",
                "LIST_ENTRANCE BM PM-SEC-001",
                "LIST_ENTRANCE MB PM-SEC-001",
                "LIST_ENTRANCE CTL PM-SEC-001",
                "LIST_ENTRANCE CSH PM-SEC-001",
                "LIST_ENTRANCE SYS_ADMIN PM-SEC-001",
                "REGISTER_PARTY BM PM-BOOK-005",
                "REGISTER_PARTY MB PM-BOOK-005",
                "REGISTER_PARTY SYS_ADMIN PM-SEC-001",
                "LIST_UNATTACHED_PARTIES SYS_ADMIN PM-SEC-001",
                "REGISTER_ENTRANCE SYS_ADMIN PM-SEC-001",
                "READ_PAPER_DECISION_READS BM PM-SEC-001",
                "READ_PAPER_DECISION_READS MB PM-SEC-001",
                "READ_PAPER_DECISION_READS CTL PM-GOV-008",
                "RECORD_HOUSE_RULES SYS_ADMIN PM-SEC-001",
                "READ_HOUSE_RULES OWN PM-SEC-001",
                "READ_HOUSE_RULES USR PM-SEC-001",
                "READ_HOUSE_RULES BM PM-SEC-001",
                "READ_HOUSE_RULES MB PM-SEC-001",
                "READ_HOUSE_RULES CTL PM-SEC-001",
                "READ_HOUSE_RULES SYS_ADMIN PM-SEC-001",
                "READ_DEVIATIONS BM PM-SYS-006",
                "READ_DEVIATIONS MB PM-SYS-006",
                "READ_DEVIATIONS CTL PM-GOV-008",
                "READ_BINDING_DECISIONS OWN PM-ORG-012",
                "READ_BINDING_DECISIONS USR PM-ORG-012",
                "READ_BINDING_DECISIONS BM PM-SEC-001",
                "READ_BINDING_DECISIONS MB PM-SEC-001",
                "READ_BINDING_DECISIONS CTL PM-GOV-008",
                "READ_BINDING_DECISIONS CSH PM-SEC-001",
                "RECORD_SUBJECT_REQUEST BM PM-SEC-007",
                "RECORD_SUBJECT_REQUEST MB PM-SEC-007",
                "READ_SUBJECT_REQUESTS BM PM-SEC-007",
                "READ_SUBJECT_REQUESTS MB PM-SEC-007",
                "READ_SUBJECT_REQUESTS CTL PM-GOV-008",
                "RECORD_BREACH BM PM-SEC-008",
                "RECORD_BREACH MB PM-SEC-008",
                "READ_BREACHES BM PM-SEC-008",
                "READ_BREACHES MB PM-SEC-008",
                "READ_BREACHES CTL PM-GOV-008",
                "RECORD_STAFF_ASSIGNMENT SYS_ADMIN PM-PMC-007",
                "KEEP_FIRM_LEDGER SYS_ADMIN PM-PMC-009",
                "READ_STAFF_ASSIGNMENTS BM PM-PMC-007",
                "READ_STAFF_ASSIGNMENTS MB PM-PMC-007",
                "READ_STAFF_ASSIGNMENTS CTL PM-GOV-008",
                "RECORD_WORK_ORDER BM PM-MNT-001",
                "RECORD_WORK_ORDER MB PM-MNT-001",
                "READ_WORK_ORDERS BM PM-MNT-001",
                "READ_WORK_ORDERS MB PM-MNT-001",
                "READ_WORK_ORDERS CTL PM-GOV-008",
                "REPORT_DEFECT OWN PM-MNT-014",
                "REPORT_DEFECT USR PM-MNT-014",
                "READ_OWN_DEFECTS OWN PM-MNT-014",
                "READ_OWN_DEFECTS USR PM-MNT-014",
                "READ_PLAN_SUMMARY OWN PM-ORG-012",
                "READ_PLAN_SUMMARY USR PM-ORG-012",
                "FILE_CASHBOX_REPORT CTL PM-GOV-007",
                "DECLARE_ASSOCIATION_ACTIVITY BM PM-REG-012",
                "DECLARE_ASSOCIATION_ACTIVITY MB PM-REG-012",
                "RECORD_PROTOCOL_ARCHIVE MB PM-GA-022",
                "RECORD_PROTOCOL_ARCHIVE BM PM-GA-022",
                "FILE_FOUNDING_EVIDENCE BM PM-GOV-012",
                "FILE_FOUNDING_EVIDENCE MB PM-GOV-012",
                "READ_OBLIGATIONS BM PM-MNT-006",
                "READ_OBLIGATIONS MB PM-MNT-006",
                "READ_OBLIGATIONS CTL PM-GOV-008",
                "KEEP_OBLIGATIONS BM PM-MNT-006",
                "KEEP_OBLIGATIONS MB PM-MNT-006",
                "SIGN_CONSTATIVE_PROTOCOL MB PM-DOC-003",
                "SIGN_CONSTATIVE_PROTOCOL BM PM-DOC-003",
                "SIGN_CONSTATIVE_PROTOCOL OWN PM-DOC-003",
                "SIGN_CONSTATIVE_PROTOCOL USR PM-DOC-003",
                "RECORD_PAPER_HANDOVER BM PM-GOV-018",
                "RECORD_PAPER_HANDOVER MB PM-GOV-018",
                "RECORD_PAPER_HANDOVER SYS_ADMIN PM-GOV-018",
                "RECORD_MUNICIPAL_ACCESS BM PM-SEC-001",
                "RECORD_MUNICIPAL_ACCESS MB PM-SEC-001",
                "EXPORT_ZMDT_STATEMENT MUN PM-REG-006",
                "ASK_AGENT OWN PM-AI-006",
                "ASK_AGENT USR PM-AI-006",
                "ASK_AGENT BM PM-AI-006",
                "ASK_AGENT MB PM-AI-006",
                "ASK_AGENT CTL PM-AI-006",
                "ASK_AGENT CSH PM-AI-006",
                "ESCALATE_TO_MANAGER OWN PM-AI-011",
                "ESCALATE_TO_MANAGER USR PM-AI-011",
                "ESCALATE_TO_MANAGER BM PM-AI-011",
                "ESCALATE_TO_MANAGER MB PM-AI-011",
                "ESCALATE_TO_MANAGER CTL PM-AI-011",
                "ESCALATE_TO_MANAGER CSH PM-AI-011",
                "READ_ESCALATIONS BM PM-AI-011",
                "READ_ESCALATIONS MB PM-AI-011",
                "MARK_ESCALATION_READ BM PM-AI-011",
                "MARK_ESCALATION_READ MB PM-AI-011",
                "CLOSE_ESCALATION BM PM-AI-011",
                "CLOSE_ESCALATION MB PM-AI-011",
                "READ_INTERACTION_EVIDENCE BM PM-AI-007",
                "READ_INTERACTION_EVIDENCE MB PM-AI-007",
                "SET_PROCESSING_MODE BM PM-AI-013",
                "SET_PROCESSING_MODE MB PM-AI-013",
                "READ_PROCESSING_MODE BM PM-AI-013",
                "READ_PROCESSING_MODE MB PM-AI-013",
                "READ_PROCESSING_MODE CTL PM-AI-013",
                "RECORD_PROVIDER_AGREEMENT SYS_ADMIN PM-AI-013",
                "READ_PROVIDER_AGREEMENTS SYS_ADMIN PM-AI-013",
                "INITIATE_PAYMENT OWN PM-SEC-001 own unit",
                "INITIATE_PAYMENT USR PM-SEC-001 own unit",
                "INITIATE_PAYMENT OCC PM-SEC-001 own unit",
                "READ_RISK_BOARD PMC_STAFF PM-PMC-011 delegated",
            ) + listOf(
                "READ_BOOK", "READ_UNIT_BOOK_DATA", "DISCLOSE_BOOK", "ANONYMISE_BOOK", "CONVENE_ASSEMBLY", "RECORD_PROXY", "KEEP_REGISTER",
                "READ_UNIT_CHARGES", "READ_UNIT_OWNER_DEBTS", "READ_ENTRANCE_ARREARS", "RECORD_DECLARATION", "ENTER_BOOK", "READ_MANDATES", "OPEN_SITTING", "READ_FUND",
                "READ_FUND_PARTIES", "KEEP_ACCOUNTS", "ISSUE_ENFORCEMENT_PACKET", "ISSUE_OBLIGATION_CERTIFICATE", "READ_UNITS", "READ_ASSEMBLY", "READ_POSTED_NOTICES", "READ_CONCENTRATION", "RECORD_VOTE", "READ_VOTES",
                "LIST_ENTRANCE", "REGISTER_PARTY", "READ_PAPER_DECISION_READS", "READ_HOUSE_RULES", "READ_DEVIATIONS", "READ_BINDING_DECISIONS",
                "RECORD_SUBJECT_REQUEST", "READ_SUBJECT_REQUESTS", "RECORD_BREACH", "READ_BREACHES", "READ_STAFF_ASSIGNMENTS",
                "RECORD_WORK_ORDER", "READ_WORK_ORDERS", "DECLARE_ASSOCIATION_ACTIVITY", "RECORD_PROTOCOL_ARCHIVE", "FILE_FOUNDING_EVIDENCE",
                "READ_OBLIGATIONS", "KEEP_OBLIGATIONS", "SIGN_CONSTATIVE_PROTOCOL", "RECORD_PAPER_HANDOVER",
                "RECORD_MUNICIPAL_ACCESS", "ASK_AGENT", "ESCALATE_TO_MANAGER", "READ_ESCALATIONS", "SET_PROCESSING_MODE", "READ_PROCESSING_MODE",
            ).map { "$it PMC_STAFF PM-PMC-005 delegated" },
        )
        assertThat(Policy.ADMINISTERED.mapValues { it.value.simpleName }).isEqualTo(mapOf(
                Action.TIE_LOGIN to "Deployment", Action.RECORD_MANDATE to "OfEntrance", Action.RECORD_PAPER_DECISION to "OfEntrance", Action.READ_MANDATES to "OfEntrance",
                Action.LIST_ENTRANCE to "OfEntrance", Action.REGISTER_PARTY to "Deployment", Action.LIST_UNATTACHED_PARTIES to "Deployment", Action.REGISTER_ENTRANCE to "Deployment",
                Action.RECORD_HOUSE_RULES to "OfEntrance", Action.READ_HOUSE_RULES to "OfEntrance", Action.RECORD_STAFF_ASSIGNMENT to "OfEntrance",
                Action.KEEP_FIRM_LEDGER to "Deployment", Action.RECORD_PAPER_HANDOVER to "OfEntrance",
                Action.RECORD_PROVIDER_AGREEMENT to "Deployment", Action.READ_PROVIDER_AGREEMENTS to "Deployment",
            ),
        )
        assertThat(Policy.MATRIX.filter { it.role == Role.SYS_ADMIN }.map { it.action }).containsExactlyInAnyOrderElementsOf(Policy.ADMINISTERED.keys)
        assertThat(Role.entries.map { it.name }).containsExactly("OWN", "USR", "OCC", "BM", "MB", "CTL", "CSH", "PMC_STAFF", "MUN", "SYS_ADMIN")
    }

    @Test
    fun `PM-SEC-001 MUN exports the adopted ZMDT statement of its entrance and does nothing else`() {
        val municipality = holder(Role.MUN)
        val here = Resource.OfEntrance(entrance)
        assertThat(policy.decide(municipality, Action.EXPORT_ZMDT_STATEMENT, here, day)).isEqualTo(Decision(true, "PM-REG-006", Role.MUN, Policy.MATRIX_VERSION))
        assertThat(Action.entries.filter { policy.decide(municipality, it, here, day).allowed }).containsExactly(Action.EXPORT_ZMDT_STATEMENT)
        assertThat(policy.decide(municipality, Action.EXPORT_ZMDT_STATEMENT, Resource.OfEntrance(another), day).allowed).isFalse()
        assertThat(Policy.MATRIX.filter { it.role == Role.MUN }.map { it.action }).containsExactly(Action.EXPORT_ZMDT_STATEMENT)
        for (role in listOf(Role.OWN, Role.USR, Role.CTL, Role.CSH)) assertThat(policy.decide(holder(role), Action.RECORD_MUNICIPAL_ACCESS, here, day).allowed).describedAs("$role").isFalse()
        for (role in listOf(Role.BM, Role.MB)) assertThat(policy.decide(holder(role), Action.RECORD_MUNICIPAL_ACCESS, here, day).allowed).describedAs("$role").isTrue()
    }

    @Test
    fun `PM-AI-007 an interaction's evidence is read by the manager or the board alone - no other role, no firm's staff, no other entrance`() {
        val here = Resource.OfEntrance(entrance)
        for (role in listOf(Role.BM, Role.MB))
            assertThat(policy.decide(holder(role), Action.READ_INTERACTION_EVIDENCE, here, day)).isEqualTo(Decision(true, "PM-AI-007", role, Policy.MATRIX_VERSION))
        // the asker as such, the controller, the cashier, an occupant, the municipality and a firm's staff are refused, naming the rule
        for (role in Role.entries - Role.BM - Role.MB)
            assertThat(policy.decide(holder(role), Action.READ_INTERACTION_EVIDENCE, here, day)).describedAs("$role")
                .isEqualTo(Decision(false, "PM-AI-007", null, Policy.MATRIX_VERSION))
        assertThat(policy.decide(holder(Role.BM), Action.READ_INTERACTION_EVIDENCE, Resource.OfEntrance(another), day).allowed).describedAs("another entrance").isFalse()
        assertThat(Policy.MATRIX.filter { it.action == Action.READ_INTERACTION_EVIDENCE }.map { it.role }).containsExactly(Role.BM, Role.MB)
    }

    @Test
    fun `PM-AI-011 an escalation is marked read and closed by the manager or the board, never a firm's staff`() {
        for (action in listOf(Action.MARK_ESCALATION_READ, Action.CLOSE_ESCALATION))
            assertThat(Policy.MATRIX.filter { it.action == action }.map { it.role }).containsExactly(Role.BM, Role.MB)
    }

    @Test
    fun `PM-SEC-001 every role and action the matrix does not name is refused, each decision naming a rule and the version`() {
        for (role in Role.entries) for (action in Action.entries) {
            val decision = policy.decide(holder(role), action, Resource.OfEntrance(entrance), day)
            // the administrator's lines are the deployment's: holding SYS_ADMIN "in an entrance" carries none of them
            val named = Policy.MATRIX.any { it.role == role && it.action == action && !it.ownUnitOnly && !it.delegatedOnly && role != Role.SYS_ADMIN }
            assertThat(decision.allowed).describedAs("$role $action").isEqualTo(named)
            assertThat(decision.ruleId).describedAs("$role $action").matches("PM-[A-Z]+-\\d{3}")
            assertThat(decision.role).isEqualTo(if (named) role else null)
            assertThat(decision.matrixVersion).isEqualTo(Policy.MATRIX_VERSION)
        }
    }

    @Test
    fun `PM-SEC-002 an occupant reads their own unit's charges and the posted notices, pays their own unit's, and nothing else — no other unit's, no book, fund, assembly or vote`() {
        val occupant = holder(Role.OCC, setOf(flat1))
        assertThat(policy.decide(occupant, Action.READ_UNIT_CHARGES, Resource.OfUnit(entrance, flat1), day)).isEqualTo(Decision(true, "PM-SEC-002", Role.OCC, Policy.MATRIX_VERSION))
        assertThat(policy.decide(occupant, Action.READ_UNIT_CHARGES, Resource.OfUnit(entrance, flat2), day).allowed).describedAs("another unit").isFalse()
        assertThat(policy.decide(occupant, Action.READ_UNIT_OWNER_DEBTS, Resource.OfUnit(entrance, flat1), day).allowed).describedAs("its debts by owner name persons").isFalse()
        assertThat(policy.decide(occupant, Action.READ_UNIT_CHARGES, Resource.OfUnit(another, flat1), day).allowed).describedAs("another entrance").isFalse()
        assertThat(policy.decide(occupant, Action.READ_POSTED_NOTICES, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(true, "PM-SEC-002", Role.OCC, Policy.MATRIX_VERSION))
        assertThat(policy.decide(occupant, Action.READ_POSTED_NOTICES, Resource.OfEntrance(another), day).allowed).describedAs("another entrance's notices").isFalse()
        assertThat(policy.decide(occupant, Action.READ_ASSEMBLY, Resource.OfEntrance(entrance), day).allowed).describedAs("the full assembly read").isFalse()
        // and pays into the fund for their own unit alone (RAIL-1b; PM-DEBT-003, PM-FEE-006 name occupants among those who carry the charges)
        assertThat(policy.decide(occupant, Action.INITIATE_PAYMENT, Resource.OfUnit(entrance, flat1), day)).isEqualTo(Decision(true, "PM-SEC-001", Role.OCC, Policy.MATRIX_VERSION))
        assertThat(policy.decide(occupant, Action.INITIATE_PAYMENT, Resource.OfUnit(entrance, flat2), day).allowed).describedAs("another unit's payment").isFalse()
        for (action in Action.entries - Action.READ_UNIT_CHARGES - Action.READ_POSTED_NOTICES - Action.INITIATE_PAYMENT)
            for (resource in listOf(Resource.OfEntrance(entrance), Resource.OfUnit(entrance, flat1)))
                assertThat(policy.decide(occupant, action, resource, day).allowed).describedAs("$action $resource").isFalse()
        assertThat(policy.decide(occupant, Action.INITIATE_PAYMENT, Resource.OfEntrance(entrance), day).allowed).describedAs("the entrance as such").isFalse()
        // the stay over, the role is over
        val leftYesterday = person().also { holds(it, Role.OCC, setOf(flat1), until = day) }
        assertThat(policy.decide(leftYesterday, Action.READ_UNIT_CHARGES, Resource.OfUnit(entrance, flat1), day).allowed).isFalse()
        assertThat(policy.decide(leftYesterday, Action.READ_UNIT_CHARGES, Resource.OfUnit(entrance, flat1), day.minusDays(1)).allowed).isTrue()
    }

    @Test
    fun `PM-GA-009 a proxy is appointed by an owner or a holder of use of the entrance on the day — and by no office, occupant or administrator`() {
        val assembly = Resource.OfEntrance(entrance)
        for (principal in listOf(Role.OWN, Role.USR)) {
            assertThat(policy.decide(holder(principal, setOf(UUID.randomUUID())), Action.APPOINT_PROXY, assembly, day)).isEqualTo(Decision(true, "PM-GA-009", principal, Policy.MATRIX_VERSION))
        }
        for (other in Role.entries - setOf(Role.OWN, Role.USR)) assertThat(policy.decide(holder(other), Action.APPOINT_PROXY, assembly, day).allowed).describedAs("$other").isFalse()
        val sold = person().also { holds(it, Role.OWN, from = day.minusYears(1), until = day) }
        assertThat(policy.decide(sold, Action.APPOINT_PROXY, assembly, day)).isEqualTo(Decision(false, "PM-GA-009", null, Policy.MATRIX_VERSION))
        val nextDoor = person().also { holds(it, Role.OWN, at = UUID.randomUUID()) }
        assertThat(policy.decide(nextDoor, Action.APPOINT_PROXY, assembly, day).allowed).isFalse()
        assertThat(policy.decide(Asking(null, null), Action.APPOINT_PROXY, assembly, day).allowed).isFalse()
    }

    @Test
    fun `PM-GA-009 a written proxy is recorded by an office or an owner of the entrance on the day — never by a holder of use, an occupant, a cashier or the administrator`() {
        val assembly = Resource.OfEntrance(entrance)
        for (recorder in listOf(Role.BM, Role.MB, Role.CTL, Role.OWN)) {
            assertThat(policy.decide(holder(recorder), Action.RECORD_PROXY, assembly, day)).isEqualTo(Decision(true, "PM-GA-009", recorder, Policy.MATRIX_VERSION))
        }
        for (other in Role.entries - setOf(Role.BM, Role.MB, Role.CTL, Role.OWN)) {
            assertThat(policy.decide(holder(other), Action.RECORD_PROXY, assembly, day).allowed).describedAs("$other").isFalse()
        }
        assertThat(policy.decide(person().also { holds(it, Role.BM, at = UUID.randomUUID()) }, Action.RECORD_PROXY, assembly, day).allowed).isFalse()
        assertThat(policy.decide(Asking(null, null), Action.RECORD_PROXY, assembly, day).allowed).isFalse()
    }

    @Test
    fun `PM-GA-012 the register is kept and a sitting opened by an office or an owner of the entrance on the day — and by nobody else`() {
        val assembly = Resource.OfEntrance(entrance)
        for (keeper in listOf(Role.BM, Role.MB, Role.CTL, Role.OWN)) {
            assertThat(policy.decide(holder(keeper), Action.OPEN_SITTING, assembly, day)).isEqualTo(Decision(true, "PM-GA-012", keeper, Policy.MATRIX_VERSION))
            assertThat(policy.decide(holder(keeper), Action.KEEP_REGISTER, assembly, day)).isEqualTo(Decision(true, "PM-GA-012", keeper, Policy.MATRIX_VERSION))
        }
        for (other in Role.entries - setOf(Role.BM, Role.MB, Role.CTL, Role.OWN)) {
            assertThat(policy.decide(holder(other), Action.KEEP_REGISTER, assembly, day).allowed).describedAs("$other").isFalse()
            assertThat(policy.decide(holder(other), Action.OPEN_SITTING, assembly, day).allowed).describedAs("$other opens").isFalse()
        }
        assertThat(policy.decide(person().also { holds(it, Role.BM, at = UUID.randomUUID()) }, Action.KEEP_REGISTER, assembly, day).allowed).isFalse()
        assertThat(policy.decide(Asking(null, null), Action.KEEP_REGISTER, assembly, day).allowed).isFalse()
    }

    @Test
    fun `PM-GA-002 an assembly is convened by the board, the manager and the controller while the mandate is in force — and by no cashier, firm, owner or administrator`() {
        val convening = Resource.OfEntrance(entrance)
        for (office in listOf(Role.BM, Role.MB, Role.CTL)) {
            assertThat(policy.decide(holder(office), Action.CONVENE_ASSEMBLY, convening, day)).isEqualTo(Decision(true, "PM-GA-002", office, Policy.MATRIX_VERSION))
        }
        for (other in Role.entries - setOf(Role.BM, Role.MB, Role.CTL)) {
            assertThat(policy.decide(holder(other), Action.CONVENE_ASSEMBLY, convening, day).allowed).describedAs("$other").isFalse()
        }
        val former = person().also { holds(it, Role.BM, from = day.minusYears(2), until = day) }                // the mandate ended today
        assertThat(policy.decide(former, Action.CONVENE_ASSEMBLY, convening, day.minusDays(1)).allowed).isTrue()
        assertThat(policy.decide(former, Action.CONVENE_ASSEMBLY, convening, day)).isEqualTo(Decision(false, "PM-GA-002", null, Policy.MATRIX_VERSION))
        val nextDoor = person().also { holds(it, Role.BM, at = UUID.randomUUID()) }                             // the manager of another entrance
        assertThat(policy.decide(nextDoor, Action.CONVENE_ASSEMBLY, convening, day).allowed).isFalse()
        assertThat(policy.decide(Asking(null, null), Action.CONVENE_ASSEMBLY, convening, day).allowed).isFalse()
    }

    @Test
    fun `PM-GA-003 the owners' petition is signed and convened on by an owner of the entrance on the day — no office, no holder of use, no former owner`() {
        for (action in listOf(Action.SIGN_PETITION, Action.CONVENE_ON_PETITION)) {
            val petition = Resource.OfEntrance(entrance)
            assertThat(policy.decide(holder(Role.OWN, setOf(UUID.randomUUID())), action, petition, day))
                .isEqualTo(Decision(true, "PM-GA-003", Role.OWN, Policy.MATRIX_VERSION))
            for (other in Role.entries - Role.OWN) assertThat(policy.decide(holder(other), action, petition, day).allowed).describedAs("$other $action").isFalse()
            val sold = person().also { holds(it, Role.OWN, from = day.minusYears(1), until = day) }             // sold today: an owner yesterday
            assertThat(policy.decide(sold, action, petition, day.minusDays(1)).allowed).isTrue()
            assertThat(policy.decide(sold, action, petition, day)).isEqualTo(Decision(false, "PM-GA-003", null, Policy.MATRIX_VERSION))
            val nextDoor = person().also { holds(it, Role.OWN, at = UUID.randomUUID()) }                        // an owner of another entrance
            assertThat(policy.decide(nextDoor, action, petition, day).allowed).isFalse()
            assertThat(policy.decide(Asking(Login("https://id.example.test/realms/domuvai", "nobody-yet"), null), action, petition, day).allowed).isFalse()
            assertThat(policy.decide(Asking(null, null), action, petition, day).allowed).isFalse()               // sign-in switched off
        }
    }

    @Test
    fun `PM-BOOK-006 one unit's data is read by the manager, the board, the controller and its owner — no other role, though it holds that unit`() {
        val expected = mapOf(
            Role.OWN to true, Role.USR to false, Role.OCC to false, Role.BM to true, Role.MB to true, Role.CTL to true,
            Role.CSH to false, Role.PMC_STAFF to false, Role.MUN to false, Role.SYS_ADMIN to false,
        )
        for (role in Role.entries) {
            val decision = policy.decide(holder(role, setOf(flat1)), Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(entrance, flat1), day)
            assertThat(decision).describedAs("$role").isEqualTo(Decision(expected.getValue(role), "PM-BOOK-006", role.takeIf { expected.getValue(it) }, Policy.MATRIX_VERSION))
        }
    }

    @Test
    fun `PM-BOOK-006 the manager, the board and the controller read the book — and nobody else does, the administrator included`() {
        for (role in listOf(Role.BM, Role.MB, Role.CTL))
            assertThat(policy.decide(holder(role), Action.READ_BOOK, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(true, "PM-BOOK-006", role, Policy.MATRIX_VERSION))
        for (role in listOf(Role.OWN, Role.USR, Role.OCC, Role.CSH, Role.PMC_STAFF, Role.MUN, Role.SYS_ADMIN))
            assertThat(policy.decide(holder(role, setOf(flat1)), Action.READ_BOOK, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(false, "PM-BOOK-006", null, Policy.MATRIX_VERSION))
    }

    @Test
    fun `PM-BOOK-006 a person who holds nothing, a login tied to no party and nobody at all are refused`() {
        holds(Asking(null, UUID.randomUUID()), Role.BM)                                 // somebody else is the manager
        val nobody = listOf(person(), Asking(Login("https://id.example.test/realms/domuvai", "untied"), null), Asking(null, null))
        for (who in nobody) for (action in Action.entries)
            assertThat(policy.decide(who, action, Resource.OfUnit(entrance, flat1), day)).isEqualTo(Decision(false, action.governedBy, null, Policy.MATRIX_VERSION))
        assertThat(Policy(emptyList()).decide(holder(Role.BM), Action.READ_BOOK, Resource.OfEntrance(entrance), day).allowed).isFalse()
    }

    @Test
    fun `nobody is asked about nobody — a source is not consulted when neither a login nor a party is asking`() {
        val anyone = Policy(listOf(RoleSource { _, at, _ -> setOf(Held(Role.BM, at)) }))
        assertThat(anyone.decide(Asking(null, null), Action.READ_BOOK, Resource.OfEntrance(entrance), day).allowed).isFalse()
        assertThat(anyone.rolesOf(Asking(null, null), entrance, day)).isEmpty()
    }

    @Test
    fun `PM-BOOK-006 a manager of one entrance reads nothing of another — even from a source that answers for the wrong entrance`() {
        val careless = Policy(listOf(RoleSource { _, _, _ -> setOf(Held(Role.BM, entrance), Held(Role.OWN, entrance, setOf(flat1))) }))
        assertThat(careless.decide(person(), Action.READ_BOOK, Resource.OfEntrance(entrance), day).allowed).isTrue()
        assertThat(careless.decide(person(), Action.READ_BOOK, Resource.OfEntrance(another), day)).isEqualTo(Decision(false, "PM-BOOK-006", null, Policy.MATRIX_VERSION))
        assertThat(careless.decide(person(), Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(another, flat1), day).allowed).isFalse()
        assertThat(careless.rolesOf(person(), another, day)).isEmpty()
        val manager = holder(Role.BM)
        assertThat(policy.decide(manager, Action.READ_BOOK, Resource.OfEntrance(entrance), day).allowed).isTrue()
        assertThat(policy.decide(manager, Action.READ_BOOK, Resource.OfEntrance(another), day)).isEqualTo(Decision(false, "PM-BOOK-006", null, Policy.MATRIX_VERSION))
        assertThat(policy.decide(manager, Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(another, flat1), day).allowed).isFalse()
    }

    @Test
    fun `PM-BOOK-006 an owner reads the data of a unit they hold — and not another owner's unit, nor the whole book`() {
        val ownerA = holder(Role.OWN, setOf(flat1))
        val ownerB = holder(Role.OWN, setOf(flat2))
        assertThat(policy.decide(ownerA, Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(entrance, flat1), day)).isEqualTo(Decision(true, "PM-BOOK-006", Role.OWN, Policy.MATRIX_VERSION))
        assertThat(policy.decide(ownerA, Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(entrance, flat2), day)).isEqualTo(Decision(false, "PM-BOOK-006", null, Policy.MATRIX_VERSION))
        assertThat(policy.decide(ownerB, Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(entrance, flat2), day).allowed).isTrue()
        assertThat(policy.decide(ownerA, Action.READ_UNIT_BOOK_DATA, Resource.OfEntrance(entrance), day).allowed).isFalse()
        assertThat(policy.decide(ownerA, Action.READ_BOOK, Resource.OfEntrance(entrance), day).allowed).isFalse()
        // a user of a unit is not its owner: the rule names the owner
        assertThat(policy.decide(holder(Role.USR, setOf(flat1)), Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(entrance, flat1), day).allowed).isFalse()
    }

    @Test
    fun `PM-BOOK-006 an owner who is also the manager reads every unit, their own as the manager`() {
        val both = holder(Role.OWN, setOf(flat1)).also { holds(it, Role.BM) }
        assertThat(policy.decide(both, Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(entrance, flat2), day)).isEqualTo(Decision(true, "PM-BOOK-006", Role.BM, Policy.MATRIX_VERSION))
        assertThat(policy.decide(both, Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(entrance, flat1), day)).isEqualTo(Decision(true, "PM-BOOK-006", Role.BM, Policy.MATRIX_VERSION))
        assertThat(policy.decide(both, Action.READ_BOOK, Resource.OfEntrance(entrance), day).allowed).isTrue()
    }

    @Test
    fun `the date asked about reaches the sources as given — a role a source dates is decided on that date, whatever today is`() {
        val manager = person().also { holds(it, Role.BM, from = LocalDate.of(2024, 3, 1), until = LocalDate.of(2025, 3, 1)) }
        fun on(date: LocalDate) = policy.decide(manager, Action.READ_BOOK, Resource.OfEntrance(entrance), date).allowed
        assertThat(on(LocalDate.of(2024, 2, 29))).isFalse()
        assertThat(on(LocalDate.of(2024, 3, 1))).isTrue()
        assertThat(on(LocalDate.of(2025, 2, 28))).isTrue()
        assertThat(on(LocalDate.of(2025, 3, 1))).isFalse()
        assertThat(on(day)).isFalse()
        assertThat(policy.rolesOf(manager, entrance, LocalDate.of(2024, 6, 1))).containsExactly(Held(Role.BM, entrance))
        assertThat(policy.rolesOf(manager, entrance, day)).isEmpty()
    }

    @Test
    fun `the roles of every source count — a role one source knows is not lost because another knows none`() {
        val who = person()
        val two = Policy(listOf(RoleSource { _, _, _ -> emptySet() }, RoleSource { asked, at, _ -> if (asked == who) setOf(Held(Role.CTL, at)) else emptySet() }))
        assertThat(two.decide(who, Action.READ_BOOK, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(true, "PM-BOOK-006", Role.CTL, Policy.MATRIX_VERSION))
        assertThat(two.decide(person(), Action.READ_BOOK, Resource.OfEntrance(entrance), day).allowed).isFalse()
    }

    /** A deployment whose administrators are these logins, from a day on — beside the test's entrance holdings. */
    private fun withAdministrators(vararg admins: Asking, from: LocalDate = day.minusYears(1)): Policy = Policy(
        listOf(
            RoleSource { who, entranceId, asAt -> policy.rolesOf(who, entranceId, asAt) },
            object : RoleSource {
                override fun held(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held> = emptySet()
                override fun administers(who: Asking, asAt: LocalDate) = who in admins && !asAt.isBefore(from)
            },
        ),
    )

    @Test
    fun `PM-SEC-001 a login is tied by the deployment's administrator and by nobody else — whatever they hold in an entrance`() {
        val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), null)      // a login; in nobody's book
        val deployment = withAdministrators(admin)
        assertThat(deployment.decide(admin, Action.TIE_LOGIN, Resource.Deployment, day)).isEqualTo(Decision(true, "PM-SEC-001", Role.SYS_ADMIN, Policy.MATRIX_VERSION))
        // the administrator's line is the deployment's: asked of an entrance or a unit, it carries nothing
        for (resource in listOf(Resource.OfEntrance(entrance), Resource.OfUnit(entrance, flat1)))
            assertThat(deployment.decide(admin, Action.TIE_LOGIN, resource, day)).isEqualTo(Decision(false, "PM-SEC-001", null, Policy.MATRIX_VERSION))
        for (role in Role.entries) {
            val holder = holder(role, setOf(flat1))
            for (resource in listOf(Resource.Deployment, Resource.OfEntrance(entrance), Resource.OfUnit(entrance, flat1)))
                assertThat(deployment.decide(holder, Action.TIE_LOGIN, resource, day)).describedAs("$role $resource").isEqualTo(Decision(false, "PM-SEC-001", null, Policy.MATRIX_VERSION))
        }
        for (nobody in listOf(person(), Asking(Login("https://id.example.test/realms/domuvai", "untied"), null), Asking(null, null)))
            assertThat(deployment.decide(nobody, Action.TIE_LOGIN, Resource.Deployment, day).allowed).isFalse()
        assertThat(deployment.decide(admin, Action.TIE_LOGIN, Resource.Deployment, day.minusYears(2)).allowed).isFalse()   // the date reaches this answer too
    }

    @Test
    fun `PM-SEC-001 an entrance's holding never makes an administrator — a source that answers SYS_ADMIN for an entrance is not believed`() {
        val careless = Policy(listOf(RoleSource { _, at, _ -> setOf(Held(Role.SYS_ADMIN, at), Held(Role.CSH, at)) }))
        val who = person()
        assertThat(careless.rolesOf(who, entrance, day)).containsExactly(Held(Role.CSH, entrance))
        assertThat(careless.administers(who, day)).isFalse()
        for (resource in listOf(Resource.Deployment, Resource.OfEntrance(entrance)))
            assertThat(careless.decide(who, Action.TIE_LOGIN, resource, day)).isEqualTo(Decision(false, "PM-SEC-001", null, Policy.MATRIX_VERSION))
    }

    @Test
    fun `PM-BOOK-006 the administrator reads nothing of the book, and nobody at all administers nothing`() {
        val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), UUID.randomUUID())
        val deployment = withAdministrators(admin, Asking(null, null))
        assertThat(deployment.decide(admin, Action.READ_BOOK, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(false, "PM-BOOK-006", null, Policy.MATRIX_VERSION))
        assertThat(deployment.decide(admin, Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(entrance, flat1), day).allowed).isFalse()
        assertThat(deployment.decide(admin, Action.READ_BOOK, Resource.Deployment, day).allowed).isFalse()
        assertThat(deployment.decide(Asking(null, null), Action.TIE_LOGIN, Resource.Deployment, day).allowed).isFalse()
    }

    @Test
    fun `PM-SEC-001 a mandate of an entrance is recorded by the deployment's administrator and by nobody else — whatever they hold in it`() {
        val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), null)
        val deployment = withAdministrators(admin)
        assertThat(deployment.decide(admin, Action.RECORD_MANDATE, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(true, "PM-SEC-001", Role.SYS_ADMIN, Policy.MATRIX_VERSION))
        assertThat(deployment.decide(admin, Action.RECORD_MANDATE, Resource.OfEntrance(another), day).allowed).isTrue()   // the deployment's: any entrance
        // asked of anything but an entrance it carries nothing — and the login's line stays the deployment's
        for (resource in listOf(Resource.Deployment, Resource.OfUnit(entrance, flat1)))
            assertThat(deployment.decide(admin, Action.RECORD_MANDATE, resource, day)).isEqualTo(Decision(false, "PM-SEC-001", null, Policy.MATRIX_VERSION))
        assertThat(deployment.decide(admin, Action.TIE_LOGIN, Resource.OfEntrance(entrance), day).allowed).isFalse()
        for (role in Role.entries) {
            val holder = holder(role, setOf(flat1))
            for (resource in listOf(Resource.OfEntrance(entrance), Resource.Deployment, Resource.OfUnit(entrance, flat1)))
                assertThat(deployment.decide(holder, Action.RECORD_MANDATE, resource, day)).describedAs("$role $resource").isEqualTo(Decision(false, "PM-SEC-001", null, Policy.MATRIX_VERSION))
        }
        assertThat(deployment.decide(Asking(null, null), Action.RECORD_MANDATE, Resource.OfEntrance(entrance), day).allowed).isFalse()
        assertThat(deployment.decide(admin, Action.RECORD_MANDATE, Resource.OfEntrance(entrance), day.minusYears(2)).allowed).isFalse()
        val careless = Policy(listOf(RoleSource { _, at, _ -> setOf(Held(Role.SYS_ADMIN, at), Held(Role.BM, at)) }))
        assertThat(careless.decide(person(), Action.RECORD_MANDATE, Resource.OfEntrance(entrance), day).allowed).isFalse()
    }

    @Test
    fun `PM-GOV-008 the controller reads the book and what is drawn from it, and writes nothing of it`() {
        val controller = holder(Role.CTL)
        assertThat(policy.decide(controller, Action.READ_BOOK, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(true, "PM-BOOK-006", Role.CTL, Policy.MATRIX_VERSION))
        assertThat(policy.decide(controller, Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(entrance, flat1), day).allowed).isTrue()
        for (write in listOf(Action.ANONYMISE_BOOK, Action.RECORD_MANDATE, Action.TIE_LOGIN))
            for (resource in listOf(Resource.OfEntrance(entrance), Resource.Deployment))
                assertThat(policy.decide(controller, write, resource, day).allowed).describedAs("$write $resource").isFalse()
    }

    @Test
    fun `PM-BOOK-010 the book is anonymised by the manager and the board — the controller reads and does not write, and nobody else does either`() {
        val expected = mapOf(
            Role.OWN to false, Role.USR to false, Role.OCC to false, Role.BM to true, Role.MB to true, Role.CTL to false,
            Role.CSH to false, Role.PMC_STAFF to false, Role.MUN to false, Role.SYS_ADMIN to false,
        )
        for (role in Role.entries) {
            val decision = policy.decide(holder(role, setOf(flat1)), Action.ANONYMISE_BOOK, Resource.OfEntrance(entrance), day)
            assertThat(decision).describedAs("$role").isEqualTo(Decision(expected.getValue(role), "PM-BOOK-010", role.takeIf { expected.getValue(it) }, Policy.MATRIX_VERSION))
        }
        val manager = holder(Role.BM)
        assertThat(policy.decide(manager, Action.ANONYMISE_BOOK, Resource.OfEntrance(another), day).allowed).isFalse()
        val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), null)
        assertThat(withAdministrators(admin).decide(admin, Action.ANONYMISE_BOOK, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(false, "PM-BOOK-010", null, Policy.MATRIX_VERSION))
        assertThat(policy.decide(Asking(null, null), Action.ANONYMISE_BOOK, Resource.OfEntrance(entrance), day).allowed).isFalse()
    }

    @Test
    fun `PM-BOOK-005 who lives in a unit is entered in the book by the manager and the board — not by the controller, nor by the owner or user of that unit`() {
        val expected = mapOf(
            Role.OWN to false, Role.USR to false, Role.OCC to false, Role.BM to true, Role.MB to true, Role.CTL to false,
            Role.CSH to false, Role.PMC_STAFF to false, Role.MUN to false, Role.SYS_ADMIN to false,
        )
        for (role in Role.entries) for (resource in listOf(Resource.OfEntrance(entrance), Resource.OfUnit(entrance, flat1))) {
            val decision = policy.decide(holder(role, setOf(flat1)), Action.ENTER_BOOK, resource, day)
            assertThat(decision).describedAs("$role $resource").isEqualTo(Decision(expected.getValue(role), "PM-BOOK-005", role.takeIf { expected.getValue(it) }, Policy.MATRIX_VERSION))
        }
        assertThat(policy.decide(holder(Role.BM), Action.ENTER_BOOK, Resource.OfEntrance(another), day).allowed).isFalse()
        val former = person().also { holds(it, Role.MB, until = day) }
        assertThat(policy.decide(former, Action.ENTER_BOOK, Resource.OfEntrance(entrance), day).allowed).isFalse()
        val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), null)
        assertThat(withAdministrators(admin).decide(admin, Action.ENTER_BOOK, Resource.OfEntrance(entrance), day).allowed).isFalse()
        assertThat(policy.decide(Asking(null, null), Action.ENTER_BOOK, Resource.OfEntrance(entrance), day).allowed).isFalse()
    }

    @Test
    fun `PM-SEC-001 an entrance's mandates are read by its manager, board and controller, and by the administrator — nobody else`() {
        val expected = mapOf(
            Role.OWN to false, Role.USR to false, Role.OCC to false, Role.BM to true, Role.MB to true, Role.CTL to true,
            Role.CSH to false, Role.PMC_STAFF to false, Role.MUN to false, Role.SYS_ADMIN to false,
        )
        for (role in Role.entries)
            assertThat(policy.decide(holder(role, setOf(flat1)), Action.READ_MANDATES, Resource.OfEntrance(entrance), day).allowed).describedAs("$role").isEqualTo(expected.getValue(role))
        assertThat(policy.decide(holder(Role.BM), Action.READ_MANDATES, Resource.OfEntrance(another), day).allowed).isFalse()
        val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), null)
        val deployment = withAdministrators(admin)
        assertThat(deployment.decide(admin, Action.READ_MANDATES, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(true, "PM-SEC-001", Role.SYS_ADMIN, Policy.MATRIX_VERSION))
        assertThat(deployment.decide(admin, Action.READ_MANDATES, Resource.Deployment, day).allowed).isFalse()      // an entrance's, and only asked of one
        assertThat(deployment.decide(admin, Action.READ_BOOK, Resource.OfEntrance(entrance), day).allowed).isFalse()  // and still no book
        assertThat(policy.decide(Asking(null, null), Action.READ_MANDATES, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(false, "PM-SEC-001", null, Policy.MATRIX_VERSION))
    }

    private val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), null)

    @Test
    fun `PM-SEC-001 an entrance is listed to anyone holding a role in it today and to the administrator — to nobody else`() {
        val listed = setOf(Role.OWN, Role.USR, Role.BM, Role.MB, Role.CTL, Role.CSH)
        for (role in Role.entries) {
            val holder = holder(role, setOf(flat1))
            assertThat(policy.decide(holder, Action.LIST_ENTRANCE, Resource.OfEntrance(entrance), day))
                .describedAs("$role").isEqualTo(Decision(role in listed, "PM-SEC-001", role.takeIf { it in listed }, Policy.MATRIX_VERSION))
            assertThat(policy.decide(holder, Action.LIST_ENTRANCE, Resource.OfEntrance(another), day).allowed).describedAs("$role elsewhere").isFalse()
        }
        val former = person().also { holds(it, Role.BM, until = day) }
        val future = person().also { holds(it, Role.OWN, setOf(flat1), from = day.plusDays(1)) }
        for (who in listOf(former, future, person(), Asking(null, null)))
            assertThat(policy.decide(who, Action.LIST_ENTRANCE, Resource.OfEntrance(entrance), day).allowed).isFalse()
        val deployment = withAdministrators(admin)
        for (any in listOf(entrance, another))
            assertThat(deployment.decide(admin, Action.LIST_ENTRANCE, Resource.OfEntrance(any), day)).isEqualTo(Decision(true, "PM-SEC-001", Role.SYS_ADMIN, Policy.MATRIX_VERSION))
        assertThat(deployment.decide(admin, Action.LIST_ENTRANCE, Resource.Deployment, day).allowed).isFalse()
    }

    @Test
    fun `PM-SEC-001 a party is registered by the administrator and by the manager or the board of any entrance — not by an owner, a holder of use, the controller or the cashier`() {
        val deployment = withAdministrators(admin)
        val entrances = listOf(another, entrance)            // the office is in the second: any of them, not the first only
        for (role in Role.entries) {
            val decision = deployment.decideInAny(holder(role, setOf(flat1)), Action.REGISTER_PARTY, entrances, day)
            val expected = role == Role.BM || role == Role.MB
            assertThat(decision).describedAs("$role").isEqualTo(Decision(expected, if (expected) "PM-BOOK-005" else "PM-SEC-001", role.takeIf { expected }, Policy.MATRIX_VERSION))
        }
        assertThat(deployment.decideInAny(holder(Role.BM), Action.REGISTER_PARTY, listOf(another), day).allowed).isFalse()   // an office of an entrance not named
        assertThat(deployment.decideInAny(admin, Action.REGISTER_PARTY, emptyList(), day)).isEqualTo(Decision(true, "PM-SEC-001", Role.SYS_ADMIN, Policy.MATRIX_VERSION))
        val former = person().also { holds(it, Role.MB, until = day) }
        for (who in listOf(former, person(), Asking(null, null)))
            assertThat(deployment.decideInAny(who, Action.REGISTER_PARTY, entrances, day)).isEqualTo(Decision(false, "PM-SEC-001", null, Policy.MATRIX_VERSION))
        // the manager's line is an entrance's: asked of the deployment it carries nothing
        assertThat(deployment.decide(holder(Role.BM), Action.REGISTER_PARTY, Resource.Deployment, day).allowed).isFalse()
    }

    @Test
    fun `PM-SEC-001 an entrance is registered by the administrator only — no entrance's office carries it`() {
        val deployment = withAdministrators(admin)
        assertThat(deployment.decide(admin, Action.REGISTER_ENTRANCE, Resource.Deployment, day)).isEqualTo(Decision(true, "PM-SEC-001", Role.SYS_ADMIN, Policy.MATRIX_VERSION))
        assertThat(deployment.decide(admin, Action.REGISTER_ENTRANCE, Resource.OfEntrance(entrance), day).allowed).isFalse()
        for (role in Role.entries) {
            val holder = holder(role, setOf(flat1))
            assertThat(deployment.decideInAny(holder, Action.REGISTER_ENTRANCE, listOf(entrance), day)).describedAs("$role").isEqualTo(Decision(false, "PM-SEC-001", null, Policy.MATRIX_VERSION))
        }
        assertThat(deployment.decide(admin, Action.REGISTER_ENTRANCE, Resource.Deployment, day.minusYears(2)).allowed).isFalse()
    }

    @Test
    fun `PM-SEC-001 a firm's staff member with no power delegated is refused every action and every kind of resource`() {
        val staff = holder(Role.PMC_STAFF, setOf(flat1))
        for (action in Action.entries) for (resource in listOf(Resource.Deployment, Resource.OfEntrance(entrance), Resource.OfUnit(entrance, flat1)))
            assertThat(policy.decide(staff, action, resource, day)).describedAs("$action $resource").isEqualTo(Decision(false, action.governedBy, null, Policy.MATRIX_VERSION))
        assertThat(Policy.MATRIX.filter { it.role == Role.PMC_STAFF }).allMatch { it.delegatedOnly }
    }

    @Test
    fun `PM-PMC-007 the risk board is read per entrance by a firm's staff member it is delegated to there - by no office and in no other entrance`() {
        val staff = person().also { holdings += Dated(it.party!!, entrance, Held(Role.PMC_STAFF, entrance, powers = setOf(Action.READ_RISK_BOARD.name)), day.minusYears(1), null) }
        assertThat(policy.decide(holder(Role.PMC_STAFF), Action.READ_RISK_BOARD, Resource.OfEntrance(entrance), day).allowed).describedAs("not delegated").isFalse()
        assertThat(policy.decide(staff, Action.READ_RISK_BOARD, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(true, "PM-PMC-011", Role.PMC_STAFF, Policy.MATRIX_VERSION))
        assertThat(policy.decide(staff, Action.READ_RISK_BOARD, Resource.OfEntrance(UUID.randomUUID()), day).allowed).describedAs("another entrance").isFalse()
        assertThat(policy.decide(staff, Action.READ_RISK_BOARD, Resource.Deployment, day).allowed).describedAs("never the deployment's").isFalse()
        for (role in Role.entries - Role.PMC_STAFF)
            assertThat(policy.decide(holder(role, setOf(flat1)), Action.READ_RISK_BOARD, Resource.OfEntrance(entrance), day).allowed).describedAs("$role").isFalse()
    }

    @Test
    fun `PM-PMC-009 the firm's own ledger is kept by the administrator on the deployment - by no office of an entrance, a firm's staff included`() {
        val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), null)
        val deployment = withAdministrators(admin)
        assertThat(deployment.decide(admin, Action.KEEP_FIRM_LEDGER, Resource.Deployment, day)).isEqualTo(Decision(true, "PM-PMC-009", Role.SYS_ADMIN, Policy.MATRIX_VERSION))
        assertThat(deployment.decide(admin, Action.KEEP_FIRM_LEDGER, Resource.OfEntrance(entrance), day).allowed).describedAs("never an entrance's").isFalse()
        for (role in Role.entries) {
            val holder = holder(role, setOf(flat1))
            for (resource in listOf(Resource.Deployment, Resource.OfEntrance(entrance), Resource.OfUnit(entrance, flat1)))
                assertThat(deployment.decide(holder, Action.KEEP_FIRM_LEDGER, resource, day)).describedAs("$role $resource").isEqualTo(Decision(false, "PM-PMC-009", null, Policy.MATRIX_VERSION))
        }
    }

    @Test
    fun `PM-PMC-007 a staff assignment is recorded by the administrator and read by the manager, the board and the controller — nobody else, a firm's staff included`() {
        val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), null)
        val deployment = withAdministrators(admin)
        assertThat(deployment.decide(admin, Action.RECORD_STAFF_ASSIGNMENT, Resource.OfEntrance(entrance), day)).isEqualTo(Decision(true, "PM-PMC-007", Role.SYS_ADMIN, Policy.MATRIX_VERSION))
        assertThat(deployment.decide(admin, Action.RECORD_STAFF_ASSIGNMENT, Resource.Deployment, day).allowed).isFalse()
        assertThat(deployment.decide(admin, Action.READ_STAFF_ASSIGNMENTS, Resource.OfEntrance(entrance), day).allowed).isFalse()
        val readers = mapOf(Role.BM to "PM-PMC-007", Role.MB to "PM-PMC-007", Role.CTL to "PM-GOV-008")
        for (role in Role.entries) {
            val holder = holder(role)
            assertThat(deployment.decide(holder, Action.RECORD_STAFF_ASSIGNMENT, Resource.OfEntrance(entrance), day).allowed).describedAs("$role records").isFalse()
            val read = deployment.decide(holder, Action.READ_STAFF_ASSIGNMENTS, Resource.OfEntrance(entrance), day)
            assertThat(read).describedAs("$role reads").isEqualTo(readers[role]?.let { Decision(true, it, role, Policy.MATRIX_VERSION) } ?: Decision(false, "PM-PMC-007", null, Policy.MATRIX_VERSION))
            assertThat(deployment.decide(holder, Action.READ_STAFF_ASSIGNMENTS, Resource.OfEntrance(another), day).allowed).describedAs("$role in another entrance").isFalse()
        }
    }

    @Test
    fun `PM-PMC-005 a firm's staff member may do an action only while its power is delegated that day in that entrance — and never more than the manager may`() {
        val staff = person().also { holdings += Dated(it.party!!, entrance, Held(Role.PMC_STAFF, entrance, powers = setOf("READ_FUND", "TIE_LOGIN")), day.minusYears(1), day) }
        assertThat(policy.decide(staff, Action.READ_FUND, Resource.OfEntrance(entrance), day.minusDays(1))).isEqualTo(Decision(true, "PM-PMC-005", Role.PMC_STAFF, Policy.MATRIX_VERSION))
        assertThat(policy.decide(staff, Action.READ_BOOK, Resource.OfEntrance(entrance), day.minusDays(1)).allowed).describedAs("not delegated").isFalse()
        assertThat(policy.decide(staff, Action.TIE_LOGIN, Resource.Deployment, day.minusDays(1)).allowed).describedAs("no manager's power").isFalse()
        assertThat(policy.decide(staff, Action.READ_FUND, Resource.OfEntrance(another), day.minusDays(1)).allowed).describedAs("another entrance").isFalse()
        assertThat(policy.decide(staff, Action.READ_FUND, Resource.OfEntrance(entrance), day).allowed).describedAs("the role over").isFalse()
        val owner = person().also { holdings += Dated(it.party!!, entrance, Held(Role.OWN, entrance, powers = setOf("READ_BOOK")), day.minusYears(1), null) }
        assertThat(policy.decide(owner, Action.READ_BOOK, Resource.OfEntrance(entrance), day).allowed).describedAs("powers carry only a staff line").isFalse()
    }

    // Rule: PM-PMC-016
    @Test
    fun `PM-PMC-016 the controller reads the cashbox and accounts records a firm keeps for the entrance, and audits them — whatever the firm is delegated`() {
        val records = mapOf(
            Action.READ_FUND to "PM-GOV-008",               // the fund, its accounts, the income and expense book
            Action.READ_FUND_PARTIES to "PM-GOV-008",       // who those records name
            Action.READ_UNIT_CHARGES to "PM-GOV-008",
            Action.READ_UNIT_OWNER_DEBTS to "PM-GOV-008",
            Action.READ_ENTRANCE_ARREARS to "PM-GOV-008",
            Action.READ_DEVIATIONS to "PM-GOV-008",         // the gate the cashbox reports are read by
            Action.FILE_CASHBOX_REPORT to "PM-GOV-007",     // the audit's report
        )
        // the firm keeps the accounts: its staff hold the most a checklist can give them
        val everyPower = Action.entries.mapTo(mutableSetOf()) { it.name }
        val firm = person().also { holdings += Dated(it.party!!, entrance, Held(Role.PMC_STAFF, entrance, powers = everyPower), day.minusYears(1), null) }
        assertThat(policy.decide(firm, Action.KEEP_ACCOUNTS, Resource.OfEntrance(entrance), day).allowed).isTrue()
        assertThat(policy.decide(firm, Action.FILE_CASHBOX_REPORT, Resource.OfEntrance(entrance), day).allowed).describedAs("the keeper does not audit itself").isFalse()

        val controller = holder(Role.CTL)
        val assignedByTheFirm = holder(Role.CTL).also { holds(it, Role.PMC_STAFF) }
        for (who in listOf(controller, assignedByTheFirm)) for ((action, rule) in records) {
            val resource = if (action == Action.READ_UNIT_CHARGES || action == Action.READ_UNIT_OWNER_DEBTS) Resource.OfUnit(entrance, flat1) else Resource.OfEntrance(entrance)
            assertThat(policy.decide(who, action, resource, day)).describedAs("$action").isEqualTo(Decision(true, rule, Role.CTL, Policy.MATRIX_VERSION))
            assertThat(policy.decide(who, action, Resource.OfEntrance(another), day).allowed).describedAs("$action in another entrance").isFalse()
        }
    }
}
