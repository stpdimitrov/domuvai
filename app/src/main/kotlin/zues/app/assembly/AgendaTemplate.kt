package zues.app.assembly

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import zues.app.identity_org.MandateStanding
import zues.app.policy.Role
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The cashbox audit reports the agenda cites (Rule: PM-GOV-007). `compliance` keeps them and implements this: the
 * assembly asks, and never reads another module's tables (ADR-003).
 */
fun interface CashboxReportSource {
    /** The entrance's latest report by audit day, or none where none is filed. */
    fun latest(entranceId: UUID): CitedCashboxReport?
}

data class CitedCashboxReport(val id: UUID, val auditedOn: LocalDate, val periodFrom: LocalDate, val periodTo: LocalDate)

/** What the agenda template puts on an agenda by itself; such an item leaves it only with a reason. */
internal const val CONTROLLER_REPORT = "CONTROLLER_REPORT"

/** The report is heard under the default majority, as the law holds it (PM-VOTE-002) — no rule sets another. */
private const val REPORT_ITEM_TYPE = "GENERAL"

/** A template item taken off an agenda: what it was, why, and who took it off. Added to, never changed. */
data class RemovedAgendaItem(
    val agendaItemId: UUID, val assemblyId: UUID, val ordinal: Int, val text: String, val templateRef: String,
    val reason: String, val removedBy: UUID, val removedAt: Instant,
)

@Repository
class AgendaRemovalStore(private val jdbc: JdbcClient) {

    fun add(entranceId: UUID, removed: RemovedAgendaItem, by: Actor) {
        jdbc.sql(
            """INSERT INTO assembly.agenda_removal
               (agenda_item_id, entrance_id, assembly_id, ordinal, text, template_ref, reason, removed_by, login_issuer, login_subject, removed_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        ).params(
            removed.agendaItemId, entranceId, removed.assemblyId, removed.ordinal, removed.text, removed.templateRef, removed.reason,
            removed.removedBy, by.loginIssuer, by.loginSubject, Timestamp.from(removed.removedAt),
        ).update()
    }

    fun of(assemblyId: UUID): List<RemovedAgendaItem> =
        jdbc.sql("SELECT * FROM assembly.agenda_removal WHERE assembly_id = ? ORDER BY removed_at, agenda_item_id").param(assemblyId)
            .query { rs, _ ->
                RemovedAgendaItem(
                    rs.getObject("agenda_item_id", UUID::class.java), rs.getObject("assembly_id", UUID::class.java), rs.getInt("ordinal"),
                    rs.getString("text"), rs.getString("template_ref"), rs.getString("reason"), rs.getObject("removed_by", UUID::class.java),
                    rs.getTimestamp("removed_at").toInstant(),
                )
            }.list()
}

/**
 * The agenda template: an ordinary general assembly of an entrance with a control board or controller in office the day
 * it is convened gets the item of their report (PM-GOV-007, чл. 24), citing the latest cashbox audit report filed by
 * then. An urgent assembly and the association's get none. The item is taken off only with a reason, which is kept.
 */
@Component
class AgendaTemplate(
    private val standing: MandateStanding,
    private val reports: CashboxReportSource,
    private val convening: AssemblyService,
    private val removals: AgendaRemovalStore,
    private val clock: Clock,
) {

    /** Puts the template's items on a newly convened [assembly]; true where any was put. */
    // Rule: PM-GOV-007
    @Transactional
    fun apply(assembly: Assembly): Boolean {
        if (assembly.urgent || assembly.decidingBody != DecidingBody.GENERAL_ASSEMBLY.name) return false
        val today = LocalDate.parse(toSofiaDate(clock.instant()))   // PM-SYS-004
        if (standing.of(assembly.entranceId, today).none { it.role == Role.CTL }) return false
        val report = reports.latest(assembly.entranceId)
        val cited = report?.let { " — ревизия на касата от ${it.auditedOn} за периода ${it.periodFrom} – ${it.periodTo}" }.orEmpty()
        convening.addAgendaItem(
            assembly.entranceId, assembly.id, "Доклад на контролния съвет (контрольора)$cited", REPORT_ITEM_TYPE,
            templateRef = CONTROLLER_REPORT, citedReportId = report?.id,
        )
        return true
    }

    /** Takes a template item off the agenda, keeping what it was and why. Any other item is not removed at all. */
    // Rule: PM-GOV-007
    @Transactional
    fun remove(entranceId: UUID, assemblyId: UUID, itemId: UUID, reason: String, by: Actor): RemovedAgendaItem {
        require(reason.isNotBlank()) { "the controller's report item is removed only with a reason (PM-GOV-007)" }
        val item = convening.takeOff(entranceId, assemblyId, itemId)
        val removed = RemovedAgendaItem(
            item.id, assemblyId, item.ordinal, item.text, checkNotNull(item.templateRef), reason.trim(), by.party,
            clock.instant().truncatedTo(ChronoUnit.MICROS),
        )
        removals.add(entranceId, removed, by)
        return removed
    }

    @Transactional(readOnly = true)
    fun removedFrom(assemblyId: UUID): List<RemovedAgendaItem> = removals.of(assemblyId)
}
