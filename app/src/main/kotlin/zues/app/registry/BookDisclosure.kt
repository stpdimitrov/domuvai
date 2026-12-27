package zues.app.registry

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.sql.Timestamp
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
data class BookDisclosureUnit(val unitId: UUID)

/** A disclosure of the book to the Ministry of Interior (Rule: PM-SEC-003). Insert-only (Rule: PM-SEC-004). */
data class BookDisclosureRow(
    val id: UUID,
    val entranceId: UUID,
    val requestingBody: String,
    val officerName: String,
    val officerPosition: String,
    val legalBasis: String,
    val requestReference: String,
    val requestDate: LocalDate,
    val allUnits: Boolean,
    val units: Set<BookDisclosureUnit>,   // its own table, book_disclosure_unit
    val disclosedOn: LocalDate,
    val at: Instant,
    val actor: UUID,
    val loginIssuer: String?,
    val loginSubject: String?,
)

/** The officer's name is personal data (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). No look-up reads it by value. */
internal val DISCLOSURE_OFFICER_NAME = PersonalField("registry.book_disclosure.officer_name")

/** A disclosure is written once, the officer's name sealed, and read with it opened; never saved over or deleted. */
interface BookDisclosureRepository {
    fun insert(row: BookDisclosureRow): BookDisclosureRow
    fun findByEntranceIdOrderByAtAscIdAsc(entranceId: UUID): List<BookDisclosureRow>
}

@Component
class JdbcBookDisclosures(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : BookDisclosureRepository {
    // Rule: PM-SEC-003
    // Rule: PM-SEC-010 — the officer's name sealed under the disclosure's entrance's key
    @Transactional
    override fun insert(row: BookDisclosureRow): BookDisclosureRow {
        jdbc.update(
            """INSERT INTO registry.book_disclosure (id, entrance_id, requesting_body, officer_name_sealed, officer_position, legal_basis,
                   request_reference, request_date, all_units, disclosed_on, at, actor, login_issuer, login_subject)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            row.id, row.entranceId, row.requestingBody, cipher.seal(row.entranceId, DISCLOSURE_OFFICER_NAME, row.officerName),
            row.officerPosition, row.legalBasis, row.requestReference, row.requestDate, row.allUnits, row.disclosedOn,
            Timestamp.from(row.at), row.actor, row.loginIssuer, row.loginSubject,
        )
        row.units.forEach { jdbc.update("INSERT INTO registry.book_disclosure_unit (book_disclosure, unit_id) VALUES (?, ?)", row.id, it.unitId) }
        return row
    }

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    override fun findByEntranceIdOrderByAtAscIdAsc(entranceId: UUID): List<BookDisclosureRow> {
        val units = jdbc.query(
            """SELECT u.book_disclosure, u.unit_id FROM registry.book_disclosure_unit u
                 JOIN registry.book_disclosure d ON d.id = u.book_disclosure WHERE d.entrance_id = ?""",
            { rs, _ -> rs.getObject(1, UUID::class.java) to BookDisclosureUnit(rs.getObject(2, UUID::class.java)) }, entranceId,
        ).groupBy({ it.first }, { it.second })
        return jdbc.query(
            """SELECT id, entrance_id, requesting_body, officer_name, officer_name_sealed, officer_position, legal_basis,
                      request_reference, request_date, all_units, disclosed_on, at, actor, login_issuer, login_subject
                 FROM registry.book_disclosure WHERE entrance_id = ? ORDER BY at, id""",
            { rs, _ ->
                val id = rs.getObject(1, UUID::class.java)
                val of = rs.getObject(2, UUID::class.java)
                BookDisclosureRow(
                    id, of, rs.getString(3),
                    rs.getBytes(5)?.let { cipher.open(of, DISCLOSURE_OFFICER_NAME, it) } ?: rs.getString(4),
                    rs.getString(6), rs.getString(7), rs.getString(8), rs.getObject(9, LocalDate::class.java), rs.getBoolean(10),
                    units[id].orEmpty().toSet(), rs.getObject(11, LocalDate::class.java), rs.getTimestamp(12).toInstant(),
                    rs.getObject(13, UUID::class.java), rs.getString(14), rs.getString(15),
                )
            },
            entranceId,
        )
    }
}

/**
 * The officers' names written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the
 * one-off `DOMUVAI_SEAL_EXISTING=1` command — the one change the table's trigger lets through, once.
 */
@Component
class DisclosureOfficersToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.book_disclosure (officer_name)"

    private class Plain(val id: UUID, val entranceId: UUID, val officerName: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = jdbc.query(
        "SELECT id, entrance_id, officer_name FROM registry.book_disclosure WHERE officer_name IS NOT NULL ORDER BY at, id FOR UPDATE",
        { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
    ).sumOf { row ->
        val updated = jdbc.update(
            "UPDATE registry.book_disclosure SET officer_name = NULL, officer_name_sealed = ? WHERE id = ? AND officer_name_sealed IS NULL",
            sealedAndOpened(cipher, row.entranceId, DISCLOSURE_OFFICER_NAME, row.officerName), row.id,
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the disclosure ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        updated
    }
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
            disclosures.insert(row)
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
