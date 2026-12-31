package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.MUNICIPALITY_CODE
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The building's cadastral identifier, the entrance's ЕИСЕС code and its municipality's EKATTE code (PM-REG-006, as
 * SOF46): each a trimmed text, or null when not given (or, in an answer, not stored).
 */
data class EnterIdentifiers(val cadastralId: String? = null, val eisCode: String? = null, val municipalityCode: String? = null)

/** A party's contacts as entered: each a trimmed text, or null when the party gave none. */
data class EnterContacts(val phone: String? = null, val email: String? = null)

/**
 * A ЕИСЕС code another entrance already holds: the code is unique (PM-REG-004), so the entry is refused, and which
 * entrance holds it is not said — a manager here learns nothing of other entrances (ADR-005).
 */
class EisCodeHeld : RuntimeException("PM-REG-004: this ЕИСЕС code is already held by another entrance")

/** A party's contacts as entered are personal data the register marks (PM-SEC-005): each is stored sealed (PM-SEC-010). */
internal val CONTACT_PHONE = PersonalField("registry.party_contact_entry.phone")
internal val CONTACT_EMAIL = PersonalField("registry.party_contact_entry.email", email = true)

/** A party's current contact document — its phone and e-mail as they now stand — is personal data too (PM-SEC-005, PM-SEC-010). */
internal val PARTY_CONTACT = PersonalField("registry.party.contact")

internal val DOCUMENTS = ObjectMapper()

/**
 * The party's current contact document as JSON text, opened through the field cipher under [entranceId], the party's own
 * entrance (PM-SEC-010): the sealed value when there is one, else the plaintext of a row not yet sealed, else none (`{}`).
 */
// Rule: PM-SEC-010
internal fun currentContact(cipher: FieldCipher, entranceId: UUID, plain: String?, sealed: ByteArray?): String =
    sealed?.let { cipher.open(entranceId, PARTY_CONTACT, it) } ?: plain ?: "{}"

/**
 * Stores [document] as the party's current contact document, sealed under [entranceId], its own entrance — or none at
 * all when it holds nothing (the retention, PM-BOOK-010, after it removed the phone and the e-mail).
 */
// Rule: PM-SEC-010
internal fun storeContactDocument(jdbc: JdbcTemplate, cipher: FieldCipher, entranceId: UUID, partyId: UUID, document: ObjectNode) {
    if (document.isEmpty) {
        jdbc.update("UPDATE registry.party SET contact = NULL, contact_sealed = NULL WHERE id = ? AND entrance_id = ?", partyId, entranceId)
    } else {
        jdbc.update(
            "UPDATE registry.party SET contact = NULL, contact_sealed = ? WHERE id = ? AND entrance_id = ?",
            cipher.seal(entranceId, PARTY_CONTACT, DOCUMENTS.writeValueAsString(document)), partyId, entranceId,
        )
    }
}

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
    private val cipher: FieldCipher,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) {
    private val open = mode.trim().equals("off", ignoreCase = true)

    /**
     * The building's cadastral identifier and the entrance's own ЕИСЕС code (PM-REG-004): each given field becomes the
     * current one and a field left out keeps what stands — an entry of one never blanks the other. The code is the
     * entrance's, never its building's: a sibling entrance's entry leaves it as it is, and a code another entrance
     * holds is refused. The municipality code is the entrance's own too, and any other form is refused. The answer is
     * what now stands.
     */
    // Rule: PM-REG-003
    // Rule: PM-REG-004
    // Rule: PM-REG-006
    // Rule: PM-SEC-004
    @Transactional
    fun identifiers(entranceId: UUID, entry: EnterIdentifiers, who: Asking): EnterIdentifiers {
        decide(entranceId, who)
        val cadastralId = filingText(entry.cadastralId, "the cadastral identifier")
        val eisCode = filingText(entry.eisCode, "the ЕИСЕС identification code")
        val municipality = filingText(entry.municipalityCode, "the municipality code")
        require(municipality == null || MUNICIPALITY_CODE.matches(municipality)) {
            "PM-REG-006: a municipality is its EKATTE code, three Latin capitals and two digits, as SOF46"
        }
        require(cadastralId != null || eisCode != null || municipality != null) {
            "PM-REG-003: enter the cadastral identifier, the ЕИСЕС code or the municipality code"
        }
        val condominium = jdbc.queryForList(
            """SELECT c.id FROM registry.entrance e JOIN registry.condominium c ON c.id = e.condominium_id
                WHERE e.id = ? FOR UPDATE OF c, e""",
            UUID::class.java, entranceId,
        ).singleOrNull() ?: throw NoSuchElementException("no entrance $entranceId")
        if (eisCode != null && heldElsewhere(entranceId, eisCode)) throw EisCodeHeld()
        jdbc.update(
            """INSERT INTO registry.condominium_identifier_entry (id, condominium_id, entrance_id, cadastral_id, eis_code, municipality_code, entered_by, entered_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
            UUID.randomUUID(), condominium, entranceId, cadastralId, eisCode, municipality, who.party, now(),
        )
        if (cadastralId != null) jdbc.update("UPDATE registry.condominium SET cadastral_id = ? WHERE id = ?", cadastralId, condominium)
        if (municipality != null) jdbc.update("UPDATE registry.entrance SET municipality_code = ? WHERE id = ?", municipality, entranceId)
        // the UNIQUE constraint is the backstop for two entrances entering one code at once
        if (eisCode != null) {
            try { jdbc.update("UPDATE registry.entrance SET eis_code = ? WHERE id = ?", eisCode, entranceId) } catch (e: DuplicateKeyException) { throw EisCodeHeld() }
        }
        return jdbc.queryForObject(
            """SELECT c.cadastral_id, e.eis_code, e.municipality_code FROM registry.entrance e JOIN registry.condominium c ON c.id = e.condominium_id WHERE e.id = ?""",
            { rs, _ -> EnterIdentifiers(rs.getString("cadastral_id"), rs.getString("eis_code"), rs.getString("municipality_code")) },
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
        val current = jdbc.query(
            "SELECT contact::text, contact_sealed FROM registry.party WHERE id = ? AND entrance_id = ? FOR UPDATE",
            { rs, _ -> currentContact(cipher, entranceId, rs.getString(1), rs.getBytes(2)) }, partyId, entranceId,
        ).singleOrNull() ?: throw NoSuchElementException("no party $partyId in entrance $entranceId")
        // Rule: PM-SEC-010 — the entry keeps the contacts sealed under the entrance's key, never in plaintext
        jdbc.update(
            """INSERT INTO registry.party_contact_entry (id, entrance_id, party_id, phone_sealed, email_sealed, entered_by, entered_at)
               VALUES (?, ?, ?, ?, ?, ?, ?)""",
            UUID.randomUUID(), entranceId, partyId, phone?.let { cipher.seal(entranceId, CONTACT_PHONE, it) },
            email?.let { cipher.seal(entranceId, CONTACT_EMAIL, it) }, who.party, now(),
        )
        // the newest entry is the current one; any other key the document holds is kept as it was. Rule: PM-SEC-010 — the
        // document is stored sealed under the entrance's key, and its plaintext column left empty
        val document = (DOCUMENTS.readTree(current) as? ObjectNode ?: DOCUMENTS.createObjectNode()).apply {
            remove(listOf("phone", "email"))
            phone?.let { put("phone", it) }
            email?.let { put("email", it) }
        }
        jdbc.update(
            "UPDATE registry.party SET contact = NULL, contact_sealed = ? WHERE id = ?",
            cipher.seal(entranceId, PARTY_CONTACT, DOCUMENTS.writeValueAsString(document)), partyId,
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
 * The contact entries written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the
 * one-off command: each value is sealed under its own row's entrance, opened again to prove it, and its plaintext
 * emptied — the one change the table's trigger lets through, once. A second run finds no row in plaintext.
 */
@Component
class ContactEntriesToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.party_contact_entry (phone, email)"

    private class Plain(val id: UUID, val entranceId: UUID, val phone: String?, val email: String?)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = jdbc.query(
        "SELECT id, entrance_id, phone, email FROM registry.party_contact_entry WHERE phone IS NOT NULL OR email IS NOT NULL ORDER BY entered_at, id FOR UPDATE",
        { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3), rs.getString(4)) },
    ).sumOf { row ->
        val updated = jdbc.update(
            "UPDATE registry.party_contact_entry SET phone = NULL, email = NULL, phone_sealed = ?, email_sealed = ? WHERE id = ? AND phone_sealed IS NULL AND email_sealed IS NULL",
            row.phone?.let { sealed(row.entranceId, CONTACT_PHONE, it) }, row.email?.let { sealed(row.entranceId, CONTACT_EMAIL, it) }, row.id,
        )
        // a row the table's trigger let nothing through for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the contact entry ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        updated
    }

    private fun sealed(entranceId: UUID, field: PersonalField, plaintext: String) = sealedAndOpened(cipher, entranceId, field, plaintext)
}

/** Sealed, and opened again before the plaintext is let go: a value that does not round-trip stops the command. */
// Rule: PM-SEC-010
internal fun sealedAndOpened(cipher: FieldCipher, entranceId: UUID, field: PersonalField, plaintext: String): ByteArray = cipher.seal(entranceId, field, plaintext).also {
    check(cipher.open(entranceId, field, it) == plaintext) { "a sealed ${field.qualified} of entrance $entranceId does not open to what was sealed; nothing is emptied" }
}

/**
 * The parties' current contact documents written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed
 * in place by the same one-off command: each under the key of the party's own entrance — a party belongs to exactly one
 * (BOOK-02e) — opened again to prove it, and its plaintext emptied. An empty document holds nothing and is left as it
 * is. A party with no entrance yet has no key to be sealed under: it is named in the log, by id only, and left for the
 * operator. A second run finds no row to seal.
 */
@Component
class PartyContactToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.party (contact)"

    private class Plain(val id: UUID, val entranceId: UUID?, val document: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int {
        val plain = jdbc.query(
            "SELECT id, entrance_id, contact::text FROM registry.party WHERE contact IS NOT NULL AND contact <> '{}'::jsonb ORDER BY id FOR UPDATE",
            { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
        )
        val (keyed, unkeyed) = plain.partition { it.entranceId != null }
        if (unkeyed.isNotEmpty()) log.warn(
            "cipher: {} party contact(s) stay in plaintext, no entrance to seal under: {} — tie each party to its entrance, then run the command again (PM-SEC-010)",
            unkeyed.size, unkeyed.map { it.id },
        )
        return keyed.sumOf { row ->
            val updated = jdbc.update(
                "UPDATE registry.party SET contact = NULL, contact_sealed = ? WHERE id = ? AND entrance_id = ? AND contact_sealed IS NULL",
                sealedAndOpened(cipher, row.entranceId!!, PARTY_CONTACT, row.document), row.id, row.entranceId,
            )
            // a row nothing was changed for stops the command, and the transaction rolls every row back
            check(updated == 1) { "the contact of party ${row.id} was not sealed: the table let no change through; nothing is sealed" }
            updated
        }
    }

    private companion object {
        val log = org.slf4j.LoggerFactory.getLogger(PartyContactToSeal::class.java)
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
