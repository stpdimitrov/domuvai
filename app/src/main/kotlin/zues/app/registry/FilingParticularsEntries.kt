package zues.app.registry

import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The building's cadastral identifier and the entrance's ЕИСЕС code: each a trimmed text, or null when not given (or, in an answer, not stored). */
data class EnterIdentifiers(val cadastralId: String? = null, val eisCode: String? = null)

/** A party's contacts as entered: each a trimmed text, or null when the party gave none. */
data class EnterContacts(val phone: String? = null, val email: String? = null)

/**
 * A ЕИСЕС code another entrance already holds: the code is unique (PM-REG-004), so the entry is refused, and which
 * entrance holds it is not said — a manager here learns nothing of other entrances (ADR-005).
 */
class EisCodeHeld : RuntimeException("PM-REG-004: this ЕИСЕС code is already held by another entrance")

/** The longest identifier or contact kept — a bound on a short text, no legal number. */
const val FILING_TEXT_MAX = 200

/** What an entry stores of a text: trimmed, null when not given; a blank or an over-long one is refused, never guessed at. */
// Rule: PM-REG-003
internal fun filingText(value: String?, what: String): String? = value?.trim()?.also {
    require(it.isNotEmpty() && it.length <= FILING_TEXT_MAX) { "PM-REG-003: $what is a text of 1 to $FILING_TEXT_MAX characters, or left out" }
}

/**
 * The entries a municipal filing reads (Rule: PM-REG-003): the identifiers of the building an entrance belongs to, and
 * a party's phone and e-mail. Each write is a new row of its history, never edited — who entered it and when
 * (PM-SEC-004) — and the newest row's values become the current ones in the same transaction, the row locked first so
 * two writes are kept in the order they took effect. Entered by the manager or the board of the entrance, as the book
 * is (ENTER_BOOK, PM-BOOK-005; no access rule of its own), decided as at today in Sofia before anything is read: a
 * caller refused learns nothing. With sign-in switched off in so many words nobody is asking, as elsewhere in the book.
 * A contact is personal data: it is read through [FilingParticulars] alone, never in a list other residents read
 * (PM-BOOK-011).
 */
@Service
class FilingParticularsEntries(
    private val jdbc: JdbcTemplate,
    private val policy: Policy,
    private val clock: Clock,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) {
    private val open = mode.trim().equals("off", ignoreCase = true)

    /**
     * The building's cadastral identifier and the entrance's own ЕИСЕС code (PM-REG-004): each given field becomes the
     * current one and a field left out keeps what stands — an entry of one never blanks the other. The code is the
     * entrance's, never its building's: a sibling entrance's entry leaves it as it is, and a code another entrance
     * holds is refused. The answer is what now stands.
     */
    // Rule: PM-REG-003
    // Rule: PM-REG-004
    // Rule: PM-SEC-004
    @Transactional
    fun identifiers(entranceId: UUID, entry: EnterIdentifiers, who: Asking): EnterIdentifiers {
        decide(entranceId, who)
        val cadastralId = filingText(entry.cadastralId, "the cadastral identifier")
        val eisCode = filingText(entry.eisCode, "the ЕИСЕС identification code")
        require(cadastralId != null || eisCode != null) { "PM-REG-003: enter the cadastral identifier, the ЕИСЕС code, or both" }
        val condominium = jdbc.queryForList(
            """SELECT c.id FROM registry.entrance e JOIN registry.condominium c ON c.id = e.condominium_id
                WHERE e.id = ? FOR UPDATE OF c, e""",
            UUID::class.java, entranceId,
        ).singleOrNull() ?: throw NoSuchElementException("no entrance $entranceId")
        if (eisCode != null && heldElsewhere(entranceId, eisCode)) throw EisCodeHeld()
        jdbc.update(
            """INSERT INTO registry.condominium_identifier_entry (id, condominium_id, entrance_id, cadastral_id, eis_code, entered_by, entered_at)
               VALUES (?, ?, ?, ?, ?, ?, ?)""",
            UUID.randomUUID(), condominium, entranceId, cadastralId, eisCode, who.party, now(),
        )
        if (cadastralId != null) jdbc.update("UPDATE registry.condominium SET cadastral_id = ? WHERE id = ?", cadastralId, condominium)
        // the UNIQUE constraint is the backstop for two entrances entering one code at once
        if (eisCode != null) {
            try { jdbc.update("UPDATE registry.entrance SET eis_code = ? WHERE id = ?", eisCode, entranceId) } catch (e: DuplicateKeyException) { throw EisCodeHeld() }
        }
        return jdbc.queryForObject(
            """SELECT c.cadastral_id, e.eis_code FROM registry.entrance e JOIN registry.condominium c ON c.id = e.condominium_id WHERE e.id = ?""",
            { rs, _ -> EnterIdentifiers(rs.getString("cadastral_id"), rs.getString("eis_code")) },
            entranceId,
        )!!
    }

    private fun heldElsewhere(entranceId: UUID, eisCode: String): Boolean =
        jdbc.queryForObject("SELECT count(*) FROM registry.entrance WHERE eis_code = ? AND id <> ?", Int::class.java, eisCode, entranceId)!! > 0

    // Rule: PM-REG-003
    // Rule: PM-SEC-004
    // Rule: PM-BOOK-011 — the contacts are the party's own, kept in its entrance's book and in no list
    @Transactional
    fun contacts(entranceId: UUID, partyId: UUID, entry: EnterContacts, who: Asking): EnterContacts {
        decide(entranceId, who)
        val phone = filingText(entry.phone, "the phone")
        val email = filingText(entry.email, "the e-mail")
        // one answer whether the party is missing or of another entrance: a manager here learns nothing of other entrances (ADR-005)
        jdbc.queryForList("SELECT id FROM registry.party WHERE id = ? AND entrance_id = ? FOR UPDATE", UUID::class.java, partyId, entranceId)
            .singleOrNull() ?: throw NoSuchElementException("no party $partyId in entrance $entranceId")
        jdbc.update(
            """INSERT INTO registry.party_contact_entry (id, entrance_id, party_id, phone, email, entered_by, entered_at)
               VALUES (?, ?, ?, ?, ?, ?, ?)""",
            UUID.randomUUID(), entranceId, partyId, phone, email, who.party, now(),
        )
        // the newest entry is the current one; any other key the document holds is kept as it was
        jdbc.update(
            """UPDATE registry.party
                  SET contact = (contact - 'phone' - 'email') || jsonb_strip_nulls(jsonb_build_object('phone', ?::text, 'email', ?::text))
                WHERE id = ?""",
            phone, email, partyId,
        )
        return EnterContacts(phone, email)
    }

    private fun now() = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS))

    private fun decide(entranceId: UUID, who: Asking) {
        if (open && who.login == null && who.party == null) return
        val decision = policy.decide(who, Action.ENTER_BOOK, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw BookReadForbidden(decision.ruleId)
    }
}

/**
 * The building's identifiers and a party's contacts over HTTP (PM-REG-003): entered by the manager or the board of the
 * entrance, as the sign-in says who is asking; anybody else is a 403. Each write is kept; the answer is what now stands.
 */
@RestController
@RequestMapping("/api/registry/entrances/{entranceId}")
class FilingParticularsController(private val entries: FilingParticularsEntries, private val who: WhoAsks) {

    // Rule: PM-REG-003
    // Rule: PM-REG-004
    @PutMapping("/identifiers")
    fun identifiers(@PathVariable entranceId: UUID, @RequestBody request: EnterIdentifiers, signedIn: JwtAuthenticationToken?): EnterIdentifiers =
        entries.identifiers(entranceId, request, who.of(signedIn))

    // Rule: PM-REG-003
    // Rule: PM-BOOK-011
    @PutMapping("/parties/{partyId}/contact")
    fun contacts(
        @PathVariable entranceId: UUID,
        @PathVariable partyId: UUID,
        @RequestBody request: EnterContacts,
        signedIn: JwtAuthenticationToken?,
    ): EnterContacts = entries.contacts(entranceId, partyId, request, who.of(signedIn))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    @ExceptionHandler(EisCodeHeld::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onHeld(e: EisCodeHeld): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))
}
