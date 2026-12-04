package zues.app.registry

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.MappedCollection
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.time.LocalDate
import java.util.UUID

/**
 * What the Ministry of Interior's request says, as the manager enters it (Rule: PM-SEC-003): the requesting body, the
 * officer's name and position, the legal basis as the request states it with its reference and date, and the units it
 * covers — all of the entrance's, or those listed. The officer never signs in: the manager records the request.
 */
data class DisclosureRequest(
    val requestingBody: String?,
    val officerName: String?,
    val officerPosition: String?,
    val legalBasis: String?,
    val requestReference: String?,
    val requestDate: LocalDate?,
    val allUnits: Boolean?,
    val unitIds: List<UUID>?,
)

/** A request missing a field, or naming what it cannot: a 400 naming PM-SEC-003, and nothing stored. */
class DisclosureIncomplete(message: String) : RuntimeException(message)

/** One unit a disclosure lists; the units are the disclosure's own, written with it and never apart. */
@Table("book_disclosure_unit")
data class BookDisclosureUnit(val unitId: UUID)

/** A disclosure of the book to the Ministry of Interior (Rule: PM-SEC-003). Insert-only (Rule: PM-SEC-004). */
@Table("book_disclosure")
data class BookDisclosureRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val requestingBody: String,
    val officerName: String,
    val officerPosition: String,
    val legalBasis: String,
    val requestReference: String,
    val requestDate: LocalDate,
    val allUnits: Boolean,
    @MappedCollection(idColumn = "book_disclosure") val units: Set<BookDisclosureUnit>,   // not-a-column: its own table, book_disclosure_unit
    val disclosedOn: LocalDate,
    val at: Instant,
    val actor: UUID,
    val loginIssuer: String?,
    val loginSubject: String?,
)

/** Reads only: a disclosure is written once, through the aggregate template, and never saved over or deleted. */
interface BookDisclosureRepository : Repository<BookDisclosureRow, UUID> {
    fun findByEntranceIdOrderByAtAscIdAsc(entranceId: UUID): List<BookDisclosureRow>
}

/** A disclosure as read back: the units it listed, none where it covered them all. */
data class BookDisclosureView(
    val id: UUID,
    val requestingBody: String,
    val officerName: String,
    val officerPosition: String,
    val legalBasis: String,
    val requestReference: String,
    val requestDate: LocalDate,
    val allUnits: Boolean,
    val unitIds: List<UUID>,
    val disclosedOn: LocalDate,
    val at: Instant,
    val actor: UUID,
) {
    constructor(row: BookDisclosureRow) : this(
        row.id, row.requestingBody, row.officerName, row.officerPosition, row.legalBasis, row.requestReference, row.requestDate,
        row.allUnits, row.units.map { it.unitId }.sorted(), row.disclosedOn, row.at, row.actor,
    )
}

/** The answer to a disclosure: its record, and the book's extract for the units it covers — produced nowhere else. */
data class BookDisclosed(val disclosure: BookDisclosureView, val extract: CondominiumBook)

/** Rule: PM-SEC-003 — every field present, each a line, the units all or listed and the entrance's own, the request not after the day it is answered. */
object DisclosureValidation {
    // Rule: PM-SEC-003
    fun check(request: DisclosureRequest, entranceUnits: Set<UUID>, today: LocalDate) {
        val texts = mapOf(
            "requestingBody" to request.requestingBody, "officerName" to request.officerName, "officerPosition" to request.officerPosition,
            "legalBasis" to request.legalBasis, "requestReference" to request.requestReference,
        )
        texts.forEach { (field, value) ->
            if (value.isNullOrBlank()) incomplete("$field is required")
            if (value.trim().length > PURPOSE_MAX) incomplete("$field is at most $PURPOSE_MAX characters")
        }
        val dated = request.requestDate ?: incomplete("requestDate is required")
        if (dated.isAfter(today)) incomplete("requestDate is after the day it is answered")
        val listed = request.unitIds.orEmpty()
        when (request.allUnits) {
            null -> incomplete("allUnits is required")
            true -> if (listed.isNotEmpty()) incomplete("a disclosure covers all the units or lists them, not both")
            false -> {
                if (listed.isEmpty()) incomplete("unitIds is required when allUnits is false")
                if (!entranceUnits.containsAll(listed)) incomplete("unitIds names a unit that is not this entrance's")
            }
        }
    }

    private fun incomplete(why: String): Nothing = throw DisclosureIncomplete("$why (PM-SEC-003)")
}

/**
 * The one way the book reaches the Ministry of Interior (Rule: PM-SEC-003): the manager or the board records the
 * request, and the extract for the units it covers is that record's answer — the record first, then the extract; no
 * record, no extract. Decided by the policy as at today in Sofia, the day of the disclosure, and entered in the book's
 * access log whether served or refused (Rule: PM-BOOK-007). A refused caller learns nothing of what was wrong with the
 * request; an allowed one missing a field is refused with nothing stored. The record is append-only (Rule: PM-SEC-004).
 */
@Service
class BookDisclosures(
    private val access: BookAccessService,
    private val book: BookService,
    private val units: PropertyUnitRepository,
    private val disclosures: BookDisclosureRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val policy: Policy,
    private val clock: Clock,
) {
    // Rule: PM-SEC-003
    // Rule: PM-SEC-004
    // Rule: PM-BOOK-007
    @Transactional
    fun disclose(entranceId: UUID, who: Asking, request: DisclosureRequest): BookAnswer<BookDisclosed> {
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val today = LocalDate.parse(toSofiaDate(now))
        val purpose = listOfNotNull("a disclosure to the Ministry of Interior", request.requestingBody?.trim()?.ifEmpty { null }, request.requestReference?.trim()?.ifEmpty { null })
            .joinToString(", ").take(PURPOSE_MAX)
        return access.decided(
            entranceId, who, purpose, BookAccessKind.DISCLOSURE, today, Action.DISCLOSE_BOOK,
            check = { DisclosureValidation.check(request, units.findByEntranceId(entranceId).mapTo(mutableSetOf()) { it.id }, today) },
        ) {
            val row = BookDisclosureRow(
                UUID.randomUUID(), entranceId, request.requestingBody!!.trim(), request.officerName!!.trim(), request.officerPosition!!.trim(),
                request.legalBasis!!.trim(), request.requestReference!!.trim(), request.requestDate!!, request.allUnits!!,
                request.unitIds.orEmpty().mapTo(mutableSetOf()) { BookDisclosureUnit(it) }, today, now, who.party!!, who.login?.issuer, who.login?.subject,
            )
            aggregates.insert(row)
            val whole = book.forEntrance(entranceId, today)
            val covered = row.units.mapTo(mutableSetOf()) { it.unitId }
            val kept = if (row.allUnits) whole.units else whole.units.filter { it.unitId in covered }
            BookDisclosed(BookDisclosureView(row), whole.copy(units = kept, complete = kept.isNotEmpty() && kept.all { it.complete }))
        }
    }

    /** Rule: PM-SEC-003 — the entrance's disclosures, oldest first, for whoever may read the book: the manager, the board and the controller. */
    // Rule: PM-SEC-003
    @Transactional(readOnly = true)
    fun list(entranceId: UUID, who: Asking): BookAnswer<List<BookDisclosureView>> {
        val decision = policy.decide(who, Action.READ_BOOK, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed || who.party == null) return BookAnswer.Refused(Action.READ_BOOK.governedBy)
        return BookAnswer.Served(disclosures.findByEntranceIdOrderByAtAscIdAsc(entranceId).map(::BookDisclosureView))
    }
}
