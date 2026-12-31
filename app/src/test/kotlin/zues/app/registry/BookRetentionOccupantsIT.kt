package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.SharedPostgres
import zues.app.policy.Asking
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The retention of temporary occupants' names and former residents' contacts against real PostgreSQL (PM-BOOK-010):
 * the triggers let through the retention's own change and refuse every other, and each pass leaves one count per field
 * group that nobody can delete (PM-SEC-004). Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class BookRetentionOccupantsIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var occupants: TemporaryOccupantRepository
    @Autowired lateinit var contacts: FilingParticularsEntries
    @Autowired lateinit var retention: BookRetentionService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var cipher: FieldCipher

    private val movedOut = LocalDate.parse("2026-06-30")
    private val due = movedOut.plusMonths(3)

    private class Flat(val entrance: UUID, val unit: UUID)

    private fun flat(): Flat {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 11", "Б", "GA")).entranceId
        return scoped(entrance) { Flat(entrance, registry.registerUnits(entrance, listOf(RegisterUnit("ап. 2", "APARTMENT", idealParts = "100.0000"))).single()) }
    }

    private fun <T> scoped(entrance: UUID, work: () -> T): T = EntranceScope.within(EntranceScope.of(entrance), work)

    private fun stay(flat: Flat, to: LocalDate) =
        TemporaryOccupant(UUID.randomUUID(), flat.entrance, flat.unit, "Анна Петрова", to.minusDays(9), to, null, null, Instant.parse("2026-06-01T08:00:00Z"))
            .also { scoped(flat.entrance) { occupants.insert(it) } }

    /** A party of the flat with a phone and an e-mail, living there until [until]. */
    private fun resident(flat: Flat, until: LocalDate?): UUID = scoped(flat.entrance) {
        val party = ownership.registerParty(RegisterParty(flat.entrance, "Иван Иванов"))
        jdbc.update(
            "INSERT INTO registry.household_member (id, entrance_id, unit_id, party_id, is_child_under_6, valid_from, valid_to, end_recorded_on) VALUES (?, ?, ?, ?, false, ?, ?, ?)",
            UUID.randomUUID(), flat.entrance, flat.unit, party, LocalDate.parse("2024-01-01"), until, until,
        )
        contacts.contacts(flat.entrance, party, EnterContacts("+359 88 123 4567", "ivan@example.bg"), Asking(null, null))
        party
    }

    private fun stayRow(id: UUID): List<Any?> = jdbc.queryForObject(
        "SELECT display_name, display_name_sealed IS NULL, anonymised_on, stay_from, stay_to, unit_id FROM registry.temporary_occupant WHERE id = ?",
        { rs, _ -> listOf(rs.getString(1), rs.getBoolean(2), rs.getObject(3, LocalDate::class.java), rs.getObject(4, LocalDate::class.java), rs.getObject(5, LocalDate::class.java), rs.getObject(6, UUID::class.java)) },
        id,
    )!!

    private fun contactsHeld(party: UUID): Int = jdbc.queryForObject(
        """SELECT (SELECT count(*) FROM registry.party_contact_entry WHERE party_id = ? AND (phone_sealed IS NOT NULL OR email_sealed IS NOT NULL))
                + (SELECT count(*) FROM registry.party WHERE id = ? AND contact_sealed IS NOT NULL)""",
        Int::class.java, party, party,
    )!!

    @Test
    fun `PM-BOOK-010 a former occupant's record is anonymised after the window, and a current stay is untouched`() {
        val flat = flat()
        val over = stay(flat, movedOut)
        val current = stay(flat, LocalDate.parse("2027-03-01"))
        val former = resident(flat, movedOut)
        val living = resident(flat, null)

        assertThat(scoped(flat.entrance) { retention.anonymiseDue(flat.entrance, due.minusDays(1)) }.temporaryOccupantsAnonymised).isZero()
        val applied = scoped(flat.entrance) { retention.anonymiseDue(flat.entrance, due) }

        assertThat(applied.temporaryOccupantsAnonymised).isEqualTo(1)
        assertThat(applied.contactsCleared).isEqualTo(1)
        // the name goes; the unit and the days a charge may be computed from stay
        assertThat(stayRow(over.id)).containsExactly(null, true, due, over.from, over.to, flat.unit)
        assertThat(stayRow(current.id)[0] to stayRow(current.id)[1]).isEqualTo(null to false)
        assertThat(contactsHeld(former)).isZero()
        assertThat(contactsHeld(living)).isEqualTo(2)
        assertThat(scoped(flat.entrance) { occupants.findByEntranceId(flat.entrance) }.single { it.id == over.id }.displayName).isNull()

        // PM-SEC-004 — one count per field group, which no UPDATE or DELETE moves
        val passes = "SELECT field_group || '=' || anonymised FROM registry.book_retention_pass WHERE entrance_id = ? AND applied_on = ?"
        assertThat(jdbc.queryForList(passes, String::class.java, flat.entrance, due))
            .containsExactlyInAnyOrder("HOUSEHOLD=1", "ANIMAL=0", "TEMPORARY_OCCUPANT=1", "CONTACT=1")
        assertThat(jdbc.update("DELETE FROM registry.book_retention_pass WHERE entrance_id = ?", flat.entrance)).isZero()
        assertThat(jdbc.update("UPDATE registry.book_retention_pass SET anonymised = 0 WHERE entrance_id = ?", flat.entrance)).isZero()
        assertThat(jdbc.queryForList(passes, String::class.java, flat.entrance, due)).hasSize(4)
    }

    @Test
    fun `PM-BOOK-010 a party unlinked by one pass has contacts entered since cleared by the next`() {
        val flat = flat()
        val former = resident(flat, movedOut)
        assertThat(scoped(flat.entrance) { retention.anonymiseDue(flat.entrance, due) }.householdUnlinked).isEqualTo(1)
        // the party's contacts are entered again after the link went, so nothing but the recorded end dates them
        scoped(flat.entrance) { contacts.contacts(flat.entrance, former, EnterContacts("+359 88 765 4321", null), Asking(null, null)) }
        val stranger = scoped(flat.entrance) {
            ownership.registerParty(RegisterParty(flat.entrance, "Петър Петров")).also {
                contacts.contacts(flat.entrance, it, EnterContacts(null, "petar@example.bg"), Asking(null, null))
            }
        }

        val applied = scoped(flat.entrance) { retention.anonymiseDue(flat.entrance, due.plusDays(1)) }

        assertThat(applied.contactsCleared to applied.contactsKeptNoDatableLink).isEqualTo(1 to 1)
        assertThat(contactsHeld(former)).isZero()
        assertThat(contactsHeld(stranger)).isEqualTo(2)
        assertThat(jdbc.queryForList("SELECT ended_on FROM registry.party_link_end WHERE party_id = ?", LocalDate::class.java, former))
            .containsExactly(movedOut)
        // PM-SEC-004 — the recorded end is neither moved, deleted nor emptied
        assertThat(jdbc.update("UPDATE registry.party_link_end SET ended_on = ended_on + 1 WHERE party_id = ?", former)).isZero()
        assertThat(jdbc.update("DELETE FROM registry.party_link_end WHERE party_id = ?", former)).isZero()
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.party_link_end") }.hasMessageContaining("not emptied")
    }

    @Test
    fun `PM-BOOK-010 a former owner's contacts are untouched`() {
        val flat = flat()
        val owner = resident(flat, movedOut)
        jdbc.update(
            "INSERT INTO registry.title (id, entrance_id, unit_id, party_id, title_role, share, valid_from, valid_to) VALUES (?, ?, ?, ?, 'OWN', 1, ?, ?)",
            UUID.randomUUID(), flat.entrance, flat.unit, owner, LocalDate.parse("2024-01-01"), movedOut,
        )

        assertThat(scoped(flat.entrance) { retention.anonymiseDue(flat.entrance, due.plusYears(1)) }.contactsCleared).isZero()
        assertThat(contactsHeld(owner)).isEqualTo(2)
    }

    @Test
    fun `PM-BOOK-010 an owner-user right's owner and user keep their contacts`() {
        val flat = flat()
        val owner = resident(flat, movedOut)
        val user = resident(flat, movedOut)
        jdbc.update(
            "INSERT INTO registry.owner_user_rights (id, entrance_id, unit_id, owner_party_id, user_party_id, agreed_on, terms, entered_at) VALUES (?, ?, ?, ?, ?, ?, 'безвъзмездно ползване', now())",
            UUID.randomUUID(), flat.entrance, flat.unit, owner, user, LocalDate.parse("2024-01-01"),
        )

        assertThat(scoped(flat.entrance) { retention.anonymiseDue(flat.entrance, due.plusYears(1)) }.contactsCleared).isZero()
        assertThat(contactsHeld(owner)).isEqualTo(2)
        assertThat(contactsHeld(user)).isEqualTo(2)
    }

    @Test
    fun `PM-BOOK-010 a cleared contact document keeps its other keys, and an anonymised entry takes no second stamp`() {
        val flat = flat()
        val former = resident(flat, movedOut)
        val document = DOCUMENTS.readTree(currentContact(cipher, flat.entrance, null, sealedContact(former))) as com.fasterxml.jackson.databind.node.ObjectNode
        document.put("note", "звънец 2")
        jdbc.update(
            "UPDATE registry.party SET contact_sealed = ? WHERE id = ?",
            cipher.seal(flat.entrance, PARTY_CONTACT, DOCUMENTS.writeValueAsString(document)), former,
        )

        assertThat(scoped(flat.entrance) { retention.anonymiseDue(flat.entrance, due) }.contactsCleared).isEqualTo(1)
        val kept = DOCUMENTS.readTree(currentContact(cipher, flat.entrance, null, sealedContact(former)))
        assertThat(kept.fieldNames().asSequence().toList()).containsExactly("note")
        assertThat(kept.get("note").asText()).isEqualTo("звънец 2")

        val restamp = "UPDATE registry.party_contact_entry SET anonymised_on = ? WHERE party_id = ?"
        assertThat(jdbc.update(restamp, due.plusDays(1), former)).isZero()
        assertThat(jdbc.queryForList("SELECT anonymised_on FROM registry.party_contact_entry WHERE party_id = ?", LocalDate::class.java, former)).containsOnly(due)
        // PM-SEC-004 — the passes are not emptied either
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.book_retention_pass") }.hasMessageContaining("not emptied")
    }

    private fun sealedContact(party: UUID): ByteArray? =
        jdbc.queryForObject("SELECT contact_sealed FROM registry.party WHERE id = ?", { rs, _ -> rs.getBytes(1) }, party)

    @Test
    fun `PM-BOOK-010 the triggers refuse every change of a stay or a contact entry but the retention's own`() {
        val flat = flat()
        val entry = stay(flat, movedOut)
        val party = resident(flat, movedOut)
        listOf(
            "UPDATE registry.temporary_occupant SET display_name_sealed = NULL, anonymised_on = '2026-10-01', stay_to = stay_to + 1 WHERE id = ?",
            "UPDATE registry.temporary_occupant SET display_name = 'друго', display_name_sealed = NULL WHERE id = ?",
            "UPDATE registry.temporary_occupant SET stay_to = stay_to + 1 WHERE id = ?",
            "DELETE FROM registry.temporary_occupant WHERE id = ?",
        ).forEach { tamper -> assertThat(jdbc.update(tamper, entry.id)).describedAs(tamper).isZero() }
        listOf(
            "UPDATE registry.party_contact_entry SET phone_sealed = NULL, email_sealed = NULL, anonymised_on = '2026-10-01', entered_by = NULL, entered_at = now() WHERE party_id = ?",
            "UPDATE registry.party_contact_entry SET email_sealed = NULL, anonymised_on = '2026-10-01' WHERE party_id = ?",
            "UPDATE registry.party_contact_entry SET phone_sealed = NULL WHERE party_id = ?",
            "DELETE FROM registry.party_contact_entry WHERE party_id = ?",
        ).forEach { tamper -> assertThat(jdbc.update(tamper, party)).describedAs(tamper).isZero() }
        assertThat(stayRow(entry.id)[1]).isEqualTo(false)
        assertThat(contactsHeld(party)).isEqualTo(2)

        // the retention's own change goes through once, and the anonymised row takes no further change
        val anonymise = "UPDATE registry.temporary_occupant SET display_name = NULL, display_name_sealed = NULL, anonymised_on = ? WHERE id = ?"
        assertThat(jdbc.update(anonymise, due, entry.id)).isEqualTo(1)
        assertThat(jdbc.update(anonymise, due.plusDays(1), entry.id)).isZero()
        assertThat(stayRow(entry.id)[2]).isEqualTo(due)
    }
}
