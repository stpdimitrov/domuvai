package zues.app.identity_org

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The firm's role in the owners' personal data (Rule: PM-SEC-006): a processor (GDPR art. 28) or a controller (art. 26). */
enum class DataRole { PROCESSOR, CONTROLLER }

/** What a firm's onboarding item still lacks. */
enum class OnboardingGap { DATA_ROLE, AGREEMENT }

/** The data agreement as recorded (Rule: PM-SEC-006); either part may be missing while it is being put together, never both. */
data class RecordDataAgreement(val role: DataRole? = null, val agreementDocumentId: UUID? = null)

/**
 * The firm's data role and the evidence document of the agreement that goes with it, on the firm's own mandate. Added,
 * never changed: the latest record is how it stands, the earlier ones its history. No text of the agreement is made here.
 */
data class DataAgreement(val id: UUID, val mandateId: UUID, val role: DataRole?, val agreementDocumentId: UUID?, val recordedAt: Instant)

/** One item of the firm's onboarding checklist: [open] while anything in [missing] is; [rule] is what asks for it. */
data class OnboardingItem(val item: String, val rule: String, val open: Boolean, val missing: List<OnboardingGap>, val dataAgreement: DataAgreement? = null)

/** The onboarding checklist of the firm managing the entrance on [on]; no firm's mandate in force, and no items at all. */
data class FirmOnboarding(val on: LocalDate, val mandateId: UUID? = null, val items: List<OnboardingItem> = emptyList())

/** The data-agreement item from the latest record (Rule: PM-SEC-006) — pure. Open until both the role and the agreement are present. */
// Rule: PM-SEC-006
fun dataAgreementItem(latest: DataAgreement?): OnboardingItem {
    val missing = buildList {
        if (latest?.role == null) add(OnboardingGap.DATA_ROLE)
        if (latest?.agreementDocumentId == null) add(OnboardingGap.AGREEMENT)
    }
    return OnboardingItem(DATA_AGREEMENT_ITEM, "PM-SEC-006", missing.isNotEmpty(), missing, latest)
}

const val DATA_AGREEMENT_ITEM = "DATA_AGREEMENT"

/**
 * Whether the entrance's processing agreement is on file on a day (PM-SEC-006): the firm's mandate in force then, with
 * its data role and agreement both recorded by that day. Read by the agent before personal data may leave for an
 * external model (PM-AI-013). No firm's mandate — a self-managed deployment included — and none is on file.
 */
fun interface ProcessingAgreements {
    fun onFile(entranceId: UUID, on: LocalDate): Boolean
}

/** This module's own table of data agreements, added to and read. [DataAgreements] is its only writer. */
@Repository
class DataAgreementStore(private val jdbc: JdbcClient) {

    // Rule: PM-SEC-006
    fun add(entranceId: UUID, a: DataAgreement, by: Login?) {
        jdbc.sql(
            "INSERT INTO identity_org.pm_data_agreement (id, entrance_id, mandate_id, data_role, agreement_document_id, by_issuer, by_subject, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(a.id, entranceId, a.mandateId, a.role?.name, a.agreementDocumentId, by?.issuer, by?.subject, Timestamp.from(a.recordedAt)).update()
    }

    /** Every record of the mandate, in the order recorded. */
    // Rule: PM-SEC-006
    fun ofMandate(entranceId: UUID, mandateId: UUID): List<DataAgreement> =
        jdbc.sql(
            "SELECT id, mandate_id, data_role, agreement_document_id, at FROM identity_org.pm_data_agreement WHERE entrance_id = ? AND mandate_id = ? ORDER BY seq",
        ).params(entranceId, mandateId).query { rs, _ ->
            DataAgreement(
                rs.getObject("id", UUID::class.java), rs.getObject("mandate_id", UUID::class.java), rs.getString("data_role")?.let(DataRole::valueOf),
                rs.getObject("agreement_document_id", UUID::class.java), rs.getTimestamp("at").toInstant(),
            )
        }.list()
}

/**
 * The firm's data role and agreement (Rule: PM-SEC-006), recorded on the firm's own mandate by the same policy line as
 * its register entry (RECORD_MANDATE), refusals on the record (PM-SEC-004), and read as an item of the firm's
 * onboarding checklist by whoever reads the mandates. Only in a professional deployment (PM-PMC-014).
 */
@Service
class DataAgreements(
    private val agreements: DataAgreementStore,
    private val mandates: MandateStore,
    private val policy: Policy,
    private val acts: MandateActLog,
    private val clock: Clock,
    private val deployment: Deployment = Deployment.SELF_MANAGED,
) : ProcessingAgreements {

    // Rule: PM-SEC-006
    // Rule: PM-PMC-014
    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    @Transactional
    fun record(by: Asking, entranceId: UUID, mandateId: UUID, request: RecordDataAgreement): MandateAnswer<DataAgreement> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = policy.decide(by, Action.RECORD_MANDATE, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed || by.login == null) {
            by.login?.let { acts.record(MandateAct("RECORD_REFUSED", entranceId, it, GOVERNED_BY, mandateId, body = FIRM)) }
            return MandateAnswer.Refused(GOVERNED_BY)
        }
        deployment.require(DeploymentFeature.PROFESSIONAL_MANAGER, "a professional manager's data agreement")
        val mandate = mandates.ofEntrance(entranceId).firstOrNull { it.id == mandateId } ?: throw NoSuchElementException("the entrance has no mandate $mandateId")
        if (mandate.body != FIRM) throw NotTheFirmsMandate("only the firm's own mandate ($FIRM) carries its data agreement (PM-SEC-006)")
        require(request.role != null || request.agreementDocumentId != null) { "the data role or the agreement's document is required" }
        val a = DataAgreement(UUID.randomUUID(), mandateId, request.role, request.agreementDocumentId, clock.instant().truncatedTo(ChronoUnit.MICROS))
        agreements.add(entranceId, a, by.login)
        return MandateAnswer.Done(a)
    }

    /**
     * The onboarding checklist of the firm managing the entrance on [on] — today in Sofia if none is given (PM-SYS-004):
     * its data agreement as the last record made by that day stands. No firm's mandate in force that day, or a
     * self-managed deployment, and there are no items.
     */
    // Rule: PM-SEC-006
    // Rule: PM-PMC-014
    // Rule: PM-SEC-001
    fun onboarding(by: Asking, entranceId: UUID, on: LocalDate?): MandateAnswer<FirmOnboarding> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = policy.decide(by, Action.READ_MANDATES, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) return MandateAnswer.Refused(decision.ruleId)
        val day = on ?: today
        val (firm, latest) = firmsAgreement(entranceId, day) ?: return MandateAnswer.Done(FirmOnboarding(day))
        return MandateAnswer.Done(FirmOnboarding(day, firm, listOf(dataAgreementItem(latest))))
    }

    // Rule: PM-SEC-006, PM-AI-013
    override fun onFile(entranceId: UUID, on: LocalDate): Boolean =
        firmsAgreement(entranceId, on)?.let { (_, latest) -> !dataAgreementItem(latest).open } ?: false

    /** The firm's mandate in force on [day] and its data agreement as the last record made by then stands; no firm, null. */
    private fun firmsAgreement(entranceId: UUID, day: LocalDate): Pair<UUID, DataAgreement?>? {
        if (!deployment.has(DeploymentFeature.PROFESSIONAL_MANAGER)) return null
        val all = mandates.ofEntrance(entranceId)
        val firm = all.filter { it.body == FIRM && it.inForceOn(day, all) }.maxByOrNull { it.validFrom } ?: return null
        return firm.id to agreements.ofMandate(entranceId, firm.id).lastOrNull { !LocalDate.parse(toSofiaDate(it.recordedAt)).isAfter(day) }
    }

    private companion object {
        val GOVERNED_BY = Action.RECORD_MANDATE.governedBy
        const val FIRM = "PMC"
    }
}
