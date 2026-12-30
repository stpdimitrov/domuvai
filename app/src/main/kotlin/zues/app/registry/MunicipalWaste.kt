package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.Constant
import zues.law.ENGINE_VERSION
import zues.law.LegalDate
import zues.law.ZMDT_USERS_STATEMENTS
import zues.law.ZMDT_USERS_STATEMENT_DUE
import zues.law.ZmdtStatementTable
import zues.law.constantInForce
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.temporal.ChronoUnit
import java.util.UUID

/** One line of the ЗМДТ statement: a property and the number of its users the book declares (PM-REG-006). */
data class ZmdtStatementLine(val unitId: UUID, val designation: String, val occupants: Int)

/** The statement as the book gives it on [asOf], before or without adoption. */
data class ZmdtStatementDraft(val asOf: LocalDate, val lines: List<ZmdtStatementLine>, val totalOccupants: Int)

/** A statement as the GA adopted it: read back from its stored basis, never recomputed. */
data class ZmdtStatement(
    val id: UUID,
    val year: Int,
    val asOf: LocalDate,
    val decisionId: UUID,
    val lines: List<ZmdtStatementLine>,
    val totalOccupants: Int,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val recordedAt: Instant,
)

/**
 * The annual task (PM-REG-006): the year, the day it is due as the law holds it — null while no deadline is sourced,
 * with [dueNote] saying so — the source [dueBasis] that day was read from, and the statements adopted for that year,
 * the latest last.
 */
data class ZmdtStatementTask(val year: Int, val dueOn: LocalDate?, val dueNote: String?, val dueBasis: String?, val adopted: List<ZmdtStatement>)

data class AdoptZmdtStatement(val year: Int?, val asOf: LocalDate?, val decisionId: UUID?)

/** The municipality's acknowledgement of a container application: its reference and the day it was given. */
data class ContainerAcknowledgement(val reference: String, val acknowledgedOn: LocalDate)

enum class ContainerApplicationStatus { SUBMITTED, ACKNOWLEDGED }

data class ContainerApplication(
    val id: UUID,
    val decisionId: UUID,
    val containers: Int,
    val submittedOn: LocalDate,
    val status: ContainerApplicationStatus,
    val acknowledgement: ContainerAcknowledgement?,
)

data class FileContainerApplication(val decisionId: UUID?, val containers: Int?, val submittedOn: LocalDate?)
data class AcknowledgeContainerApplication(val reference: String?, val acknowledgedOn: LocalDate?)

/** The acknowledgement slot is filled once: a second one → 409. */
class ContainerAcknowledged(message: String) : RuntimeException(message)

/** The national constant's row for the statement's due day in force on a date, if law holds one. Rule: PM-REG-006 */
fun interface NationalDueDay {
    fun inForce(on: LegalDate): Constant?
}

/**
 * What the GA decides of municipal waste (чл. 11 ал. 1 т. 17–18 ЗУЕС): the ЗМДТ statement of users (Rule: PM-REG-006)
 * and an application for containers (Rule: PM-REG-007). Each is recorded against a GA decision in force of the entrance
 * — none without one — read through [BindingDecisions], the port assembly implements. Recorded by the manager or the
 * board, as the book is (ENTER_BOOK, PM-BOOK-005; no access line of its own), read by those who read the book
 * (READ_BOOK), and the adopted statements also by the municipality (EXPORT_ZMDT_STATEMENT, MUN); the statement's counts are a read of the book, entered in its access log (HEADCOUNT_READ). Everything
 * stored is append-only (PM-SEC-004).
 */
@Service
class MunicipalWaste(
    private val jdbc: JdbcTemplate,
    private val units: Units,
    private val decisions: BindingDecisions,
    private val access: BookAccessService,
    private val policy: Policy,
    private val clock: Clock,
    municipalTable: ObjectProvider<ZmdtStatementTable>,
    nationalDay: ObjectProvider<NationalDueDay>,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) {
    private val open = mode.trim().equals("off", ignoreCase = true)
    // law's own figures, unless a test gives its own: no main-source bean provides either (LawFiguresNotProvidedTest)
    private val municipalDays = municipalTable.getIfAvailable { ZMDT_USERS_STATEMENTS }
    private val national = nationalDay.getIfAvailable { NationalDueDay { constantInForce(ZMDT_USERS_STATEMENT_DUE, it) } }
    private val json = ObjectMapper().findAndRegisterModules().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)

    /** The statement the book gives on [asOf] — what the GA is asked to adopt. */
    // Rule: PM-REG-006
    // Rule: PM-SEC-004
    fun draft(entranceId: UUID, asOf: LocalDate, who: Asking): ZmdtStatementDraft =
        access.standing(entranceId, who, BookAccessKind.HEADCOUNT_READ, Action.READ_BOOK, asOf, DRAFT_PURPOSE) { lines(entranceId, asOf) }
            .orForbidden().let { ZmdtStatementDraft(asOf, it, it.sumOf(ZmdtStatementLine::occupants)) }

    /** The statement generated from the book on [AdoptZmdtStatement.asOf] and stored as the decision named adopted it. */
    // Rule: PM-REG-006
    // Rule: PM-SEC-004
    @Transactional
    fun adopt(entranceId: UUID, command: AdoptZmdtStatement, who: Asking): ZmdtStatement {
        val year = requireNotNull(command.year?.takeIf { it > 0 }) { "PM-REG-006: the statement names the year it is for" }
        val asOf = requireNotNull(command.asOf) { "PM-REG-006: the statement is generated from the book as of a day: name it" }
        val decisionId = requireNotNull(command.decisionId) { "PM-REG-006: the statement is adopted by the GA: name the decision" }
        return access.standing(entranceId, who, BookAccessKind.HEADCOUNT_READ, Action.ENTER_BOOK, asOf, ADOPT_PURPOSE) {
            val decision = inForce(entranceId, decisionId, "PM-REG-006")
            require(asOf <= decision.decidedOn) { "PM-REG-006: the GA adopts the book as it stood by its decision: asOf is on or before ${decision.decidedOn}" }
            val basis = json.writeValueAsString(sortedMapOf("asOf" to asOf.toString(), "year" to year, "lines" to lines(entranceId, asOf)))
            val id = UUID.randomUUID()
            jdbc.update(
                """INSERT INTO registry.zmdt_statement (id, entrance_id, statement_year, as_of, decision_id, basis, basis_hash, law_version,
                     engine_version, recorded_by, recorded_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                id, entranceId, year, asOf, decisionId, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, who.party, now(),
            )
            statements(entranceId, year).single { it.id == id }
        }.orForbidden()
    }

    /**
     * The year's task: due as the law holds it, and what was adopted for it. Those who read the book read it as before;
     * the municipality (MUN) reads it as its export — the per-unit counts are personal data given to an outside party,
     * so its read is entered in the book's access log (HEADCOUNT_READ), in a transaction of the entry's own that commits
     * before the answer leaves, whatever follows. No transaction is held around this: the entry is never read-only's.
     */
    // Rule: PM-REG-006
    // Rule: PM-SYS-002
    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    fun task(entranceId: UUID, year: Int, who: Asking): ZmdtStatementTask {
        val build = {
            require(year > 0) { "PM-REG-006: a statement is for a year" }
            if (!units.entranceExists(entranceId)) throw NoSuchElementException("no entrance $entranceId")
            dueTask(entranceId, year)
        }
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (open && who.login == null && who.party == null) return build()
        val readsBook = policy.decide(who, Action.READ_BOOK, Resource.OfEntrance(entranceId), today)
        if (readsBook.allowed) return build()
        if (!policy.decide(who, Action.EXPORT_ZMDT_STATEMENT, Resource.OfEntrance(entranceId), today).allowed) throw BookReadForbidden(readsBook.ruleId)
        return access.standing(entranceId, who, BookAccessKind.HEADCOUNT_READ, Action.EXPORT_ZMDT_STATEMENT, today, EXPORT_PURPOSE, serve = build).orForbidden()
    }

    /**
     * The year's task, due on the day the entrance's municipality sets; with no row, or no municipality recorded, on the
     * national constant's day; with neither, on none. Our assumption (§A7 does not settle it): the row in force on
     * 1 January of the statement's year applies — a row adopted later in that year applies from the next year.
     */
    // Rule: PM-REG-006
    // Rule: PM-SYS-002
    private fun dueTask(entranceId: UUID, year: Int): ZmdtStatementTask {
        val on = LocalDate.of(year, 1, 1).toString()
        val municipality = jdbc.queryForList("SELECT municipality_code FROM registry.entrance WHERE id = ?", String::class.java, entranceId).singleOrNull()
        val row = municipality?.let { municipalDays.inForce(it, on) }
        val constant = if (row == null) national.inForce(on) else null
        val due = (row?.dueMonthDay ?: constant?.value)?.let { MonthDay.parse("--$it").atYear(year) }
        val basis = when {
            row != null -> "municipality ${row.municipality}: ${row.ordinanceReference}${if (row.verified) "" else " (unverified)"}"
            constant != null -> "national $ZMDT_USERS_STATEMENT_DUE${if (constant.verified) "" else " (unverified)"}"
            else -> null
        }
        val note = when {
            due != null -> null
            municipality == null -> NO_DUE_DAY
            else -> "TODO(legal): PM-REG-006 — no municipal deadline recorded for $municipality; the task carries no due day"
        }
        return ZmdtStatementTask(year, due, note, basis, statements(entranceId, year))
    }

    // Rule: PM-REG-007
    // Rule: PM-SEC-004
    @Transactional
    fun file(entranceId: UUID, command: FileContainerApplication, who: Asking): ContainerApplication {
        decide(Action.ENTER_BOOK, entranceId, who)
        val decisionId = requireNotNull(command.decisionId) { "PM-REG-007: an application for containers follows a GA decision: name it" }
        val containers = requireNotNull(command.containers) { "PM-REG-007: the application names how many containers it asks for" }
        require(containers > 0) { "PM-REG-007: an application asks for at least one container" }
        val submittedOn = requireNotNull(command.submittedOn) { "PM-REG-007: the application is dated the day it was filed" }
        val decision = inForce(entranceId, decisionId, "PM-REG-007")
        require(submittedOn >= decision.decidedOn) { "PM-REG-007: the application is filed on or after the day the GA decided it" }
        val id = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO registry.container_application (id, entrance_id, decision_id, containers, submitted_on, recorded_by, recorded_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            id, entranceId, decisionId, containers, submittedOn, who.party, now(),
        )
        return applications(entranceId).single { it.id == id }
    }

    /** The municipal acknowledgement slot, filled once (PM-REG-007). */
    // Rule: PM-REG-007
    // Rule: PM-SEC-004
    @Transactional
    fun acknowledge(entranceId: UUID, applicationId: UUID, command: AcknowledgeContainerApplication, who: Asking): ContainerApplication {
        decide(Action.ENTER_BOOK, entranceId, who)
        val reference = command.reference?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("PM-REG-007: the acknowledgement is the municipality's reference: name it")
        val on = requireNotNull(command.acknowledgedOn) { "PM-REG-007: the acknowledgement is dated the day the municipality gave it" }
        jdbc.queryForList("SELECT id FROM registry.container_application WHERE id = ? AND entrance_id = ?", UUID::class.java, applicationId, entranceId)
            .singleOrNull() ?: throw NoSuchElementException("no container application $applicationId in entrance $entranceId")
        val application = applications(entranceId).single { it.id == applicationId }
        if (application.acknowledgement != null) throw ContainerAcknowledged("PM-REG-007: application $applicationId is already acknowledged")
        require(on >= application.submittedOn) { "PM-REG-007: the municipality acknowledges on or after the day the application was filed" }
        jdbc.update(
            "INSERT INTO registry.container_acknowledgement (id, entrance_id, application_id, reference, acknowledged_on, recorded_by, recorded_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entranceId, applicationId, reference, on, who.party, now(),
        )
        return applications(entranceId).single { it.id == applicationId }
    }

    // Rule: PM-REG-007
    @Transactional(readOnly = true)
    fun applications(entranceId: UUID, who: Asking): List<ContainerApplication> {
        decide(Action.READ_BOOK, entranceId, who)
        return applications(entranceId)
    }

    private fun lines(entranceId: UUID, asOf: LocalDate): List<ZmdtStatementLine> {
        if (!units.entranceExists(entranceId)) throw NoSuchElementException("no entrance $entranceId")
        return units.forEntrance(entranceId, asOf).map { ZmdtStatementLine(it.unitId, it.designation, it.occupants) }.sortedBy { it.designation }
    }

    /** The decision named, of this entrance, adopted and in force — or the request is refused (400). */
    private fun inForce(entranceId: UUID, decisionId: UUID, rule: String): BindingDecision =
        decisions.of(entranceId).firstOrNull { it.id == decisionId && it.adopted && it.inForce }
            ?: throw IllegalArgumentException("$rule: $decisionId is no GA decision in force of entrance $entranceId")

    private fun statements(entranceId: UUID, year: Int): List<ZmdtStatement> = jdbc.query(
        """SELECT id, statement_year, as_of, decision_id, basis, basis_hash, law_version, engine_version, recorded_at
             FROM registry.zmdt_statement WHERE entrance_id = ? AND statement_year = ? ORDER BY recorded_at, id""",
        { rs, _ ->
            val basis = rs.getString("basis")
            check(sha256(basis) == rs.getString("basis_hash")) { "PM-REG-006: statement ${rs.getObject("id")} no longer matches its basis hash" }
            val lines: List<ZmdtStatementLine> = json.readValue<Map<String, Any?>>(basis)["lines"]
                .let { json.convertValue(it, json.typeFactory.constructCollectionType(List::class.java, ZmdtStatementLine::class.java)) }
            ZmdtStatement(
                rs.getObject("id", UUID::class.java), rs.getInt("statement_year"), rs.getObject("as_of", LocalDate::class.java),
                rs.getObject("decision_id", UUID::class.java), lines, lines.sumOf(ZmdtStatementLine::occupants), rs.getString("basis_hash"),
                rs.getString("law_version"), rs.getString("engine_version"), rs.getTimestamp("recorded_at").toInstant(),
            )
        },
        entranceId, year,
    )

    private fun applications(entranceId: UUID): List<ContainerApplication> = jdbc.query(
        """SELECT a.id, a.decision_id, a.containers, a.submitted_on, k.reference, k.acknowledged_on
             FROM registry.container_application a LEFT JOIN registry.container_acknowledgement k ON k.application_id = a.id
            WHERE a.entrance_id = ? ORDER BY a.submitted_on, a.recorded_at, a.id""",
        { rs, _ ->
            val ack = rs.getString("reference")?.let { ContainerAcknowledgement(it, rs.getObject("acknowledged_on", LocalDate::class.java)) }
            ContainerApplication(
                rs.getObject("id", UUID::class.java), rs.getObject("decision_id", UUID::class.java), rs.getInt("containers"),
                rs.getObject("submitted_on", LocalDate::class.java),
                if (ack == null) ContainerApplicationStatus.SUBMITTED else ContainerApplicationStatus.ACKNOWLEDGED, ack,
            )
        },
        entranceId,
    )

    private fun decide(action: Action, entranceId: UUID, who: Asking) {
        if (open && who.login == null && who.party == null) return
        val decision = policy.decide(who, action, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw BookReadForbidden(decision.ruleId)
    }

    private fun now() = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS))

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object {
        const val DRAFT_PURPOSE = "the ЗМДТ statement of users, drafted for the GA"
        const val ADOPT_PURPOSE = "the ЗМДТ statement of users, as the GA adopted it"
        const val EXPORT_PURPOSE = "the ЗМДТ statement of users as the GA adopted it, exported to the municipality"
        const val NO_DUE_DAY = "TODO(legal): PM-REG-006 — the municipal deadline is not sourced; the task carries no due day"
    }
}
