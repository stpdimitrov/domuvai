package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceKeys
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.SharedPostgres
import zues.app.policy.Asking
import java.util.UUID

/** REG-06 against real PostgreSQL: the filing's particulars are written, kept, and read back through the published read. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class FilingParticularsEntriesIT {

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

    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var entries: FilingParticularsEntries
    @Autowired lateinit var filing: FilingParticulars
    @Autowired lateinit var keys: EntranceKeys
    @Autowired lateinit var cipher: FieldCipher

    /** The deployment's own scope: the entrances here are written straight into the registry, and given their keys. */
    private var before: EntranceScope? = null
    @BeforeEach fun scope() { before = EntranceScope.enter(EntranceScope.System("FilingParticularsEntriesIT")) }
    @AfterEach fun unscope() = EntranceScope.restore(before)

    private val nobody = Asking(null, null)

    private fun entrance(condominium: UUID, label: String): UUID = UUID.randomUUID().also {
        jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, ?, 'GA')", it, condominium, label)
        keys.provision(it)
    }

    private fun condominium(): UUID = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Шипка 1')", it) }

    private fun party(entrance: UUID): UUID = UUID.randomUUID().also {
        jdbc.update("INSERT INTO registry.party (id, full_name, entrance_id) VALUES (?, 'Анна Петрова', ?)", it, entrance)
    }

    @Test
    fun `PM-REG-003 the packet's building identifier and member contacts read complete once both are written, the newest standing`() {
        val condominium = condominium()
        val a = entrance(condominium, "А")
        val member = party(a)
        assertThat(filing.condominium(a)).isEqualTo(FilingCondominium(condominium, "ул. Шипка 1", null, null))
        assertThat(filing.contacts(a, member)).isEqualTo(FilingContacts(null, null))

        val code = "EIS-" + UUID.randomUUID() // the code is unique across every entrance (PM-REG-004), the database shared by the ITs
        entries.identifiers(a, EnterIdentifiers(" 68134.501.12 ", "EIS-0-$code"), nobody)
        entries.identifiers(a, EnterIdentifiers("68134.501.12", code), nobody)
        entries.contacts(a, member, EnterContacts("+359 88 000 0000", null), nobody)
        entries.contacts(a, member, EnterContacts("+359 88 123 4567", "anna@example.bg"), nobody)

        assertThat(filing.condominium(a)).isEqualTo(FilingCondominium(condominium, "ул. Шипка 1", "68134.501.12", code))
        assertThat(filing.contacts(a, member)).isEqualTo(FilingContacts("+359 88 123 4567", "anna@example.bg"))

        // a party of another entrance is not this one's to write; an unknown entrance has no building
        val b = entrance(condominium, "Б")
        assertThatThrownBy { entries.contacts(b, member, EnterContacts("x", null), nobody) }.isInstanceOf(NoSuchElementException::class.java)
        assertThatThrownBy { entries.identifiers(UUID.randomUUID(), EnterIdentifiers("x"), nobody) }.isInstanceOf(NoSuchElementException::class.java)
        assertThatThrownBy { entries.contacts(a, member, EnterContacts("   ", null), nobody) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(filing.contacts(a, member)).isEqualTo(FilingContacts("+359 88 123 4567", "anna@example.bg"))
    }

    @Test
    fun `PM-REG-002 each contact entry is read back as whose and when, of its own entrance only, never what it says`() {
        val condominium = condominium()
        val a = entrance(condominium, "А")
        val b = entrance(condominium, "Б")
        val member = party(a)
        val other = party(b)
        entries.contacts(a, member, EnterContacts("+359 88 123 4567", null), nobody)
        entries.contacts(b, other, EnterContacts("+359 88 765 4321", null), nobody)
        entries.contacts(a, member, EnterContacts(null, "anna@example.bg"), nobody)

        val entered = filing.contactsEntered(a)
        assertThat(entered.map { it.partyId }).containsExactly(member, member)
        assertThat(entered[0].enteredAt).isBeforeOrEqualTo(entered[1].enteredAt)
        assertThat(filing.contactsEntered(b).map { it.partyId }).containsExactly(other)
    }

    @Test
    fun `PM-SEC-004 every write is a history row with when, and no UPDATE, DELETE or TRUNCATE removes one`() {
        val a = entrance(condominium(), "А")
        val member = party(a)
        entries.identifiers(a, EnterIdentifiers("68134.501.12", null), nobody)
        entries.contacts(a, member, EnterContacts("+359 88 123 4567", null), nobody)
        entries.contacts(a, member, EnterContacts(null, "anna@example.bg"), nobody)

        fun contactRows() = jdbc.queryForList("SELECT phone, email, phone_sealed, email_sealed FROM registry.party_contact_entry WHERE party_id = ? ORDER BY entered_at", member)
            .map { listOf(it["phone"], it["email"], (it["phone_sealed"] as ByteArray?)?.let { s -> cipher.open(a, CONTACT_PHONE, s) }, (it["email_sealed"] as ByteArray?)?.let { s -> cipher.open(a, CONTACT_EMAIL, s) }) }
        assertThat(contactRows()).containsExactly(listOf(null, null, "+359 88 123 4567", null), listOf(null, null, null, "anna@example.bg"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.party_contact_entry WHERE party_id = ? AND entered_at IS NOT NULL", Int::class.java, member)).isEqualTo(2)

        jdbc.update("UPDATE registry.party_contact_entry SET phone = 'x' WHERE party_id = ?", member)
        jdbc.update("UPDATE registry.party_contact_entry SET phone_sealed = NULL, email_sealed = NULL WHERE party_id = ?", member)
        jdbc.update("DELETE FROM registry.party_contact_entry WHERE party_id = ?", member)
        jdbc.update("UPDATE registry.condominium_identifier_entry SET cadastral_id = 'x' WHERE entrance_id = ?", a)
        jdbc.update("DELETE FROM registry.condominium_identifier_entry WHERE entrance_id = ?", a)
        assertThat(contactRows()).containsExactly(listOf(null, null, "+359 88 123 4567", null), listOf(null, null, null, "anna@example.bg"))
        assertThat(jdbc.queryForList("SELECT cadastral_id FROM registry.condominium_identifier_entry WHERE entrance_id = ?", String::class.java, a))
            .containsExactly("68134.501.12")
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.party_contact_entry") }.hasMessageContaining("not emptied")
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.condominium_identifier_entry") }.hasMessageContaining("not emptied")
    }
    @Test
    fun `PM-REG-004 two entrances of one building keep two codes, an entry of the cadastral id alone keeps the code`() {
        val condominium = condominium()
        val a = entrance(condominium, "А")
        val b = entrance(condominium, "Б")
        val codeA = "EIS-A-" + UUID.randomUUID()
        val codeB = "EIS-B-" + UUID.randomUUID()

        entries.identifiers(a, EnterIdentifiers(null, codeA), nobody)
        assertThat(entries.identifiers(b, EnterIdentifiers(null, codeB), nobody)).isEqualTo(EnterIdentifiers(null, codeB))
        assertThat(filing.condominium(a)?.eisCode).isEqualTo(codeA)
        assertThat(filing.condominium(b)?.eisCode).isEqualTo(codeB)

        // the cadastral id is the building's: entered alone it keeps each entrance's code, and is read by both
        assertThat(entries.identifiers(a, EnterIdentifiers("68134.501.12", null), nobody)).isEqualTo(EnterIdentifiers("68134.501.12", codeA))
        assertThat(filing.condominium(a)).isEqualTo(FilingCondominium(condominium, "ул. Шипка 1", "68134.501.12", codeA))
        assertThat(filing.condominium(b)).isEqualTo(FilingCondominium(condominium, "ул. Шипка 1", "68134.501.12", codeB))
        // and a code entered alone keeps the cadastral id
        assertThat(entries.identifiers(b, EnterIdentifiers(null, codeB), nobody)).isEqualTo(EnterIdentifiers("68134.501.12", codeB))
        // an entry of nothing is refused, never read as "clear both"
        assertThatThrownBy { entries.identifiers(a, EnterIdentifiers(null, null), nobody) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(filing.condominium(a)?.eisCode).isEqualTo(codeA)
    }

    @Test
    fun `PM-REG-004 a code another entrance holds is refused, in this building or another, and nothing is written`() {
        val a = entrance(condominium(), "А")
        val sibling = entrance(jdbc.queryForObject("SELECT condominium_id FROM registry.entrance WHERE id = ?", UUID::class.java, a)!!, "Б")
        val elsewhere = entrance(condominium(), "А")
        val code = "EIS-" + UUID.randomUUID()
        entries.identifiers(a, EnterIdentifiers(null, code), nobody)
        entries.identifiers(a, EnterIdentifiers(null, code), nobody) // its own code again is no clash

        for (other in listOf(sibling, elsewhere)) {
            assertThatThrownBy { entries.identifiers(other, EnterIdentifiers("68134.9.9", code), nobody) }.isInstanceOf(EisCodeHeld::class.java)
            assertThat(filing.condominium(other)?.eisCode).isNull()
            assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.condominium_identifier_entry WHERE entrance_id = ?", Int::class.java, other)).isZero()
        }
        assertThat(filing.condominium(sibling)?.cadastralId).isNull()
        // the database refuses it too, whatever writes it
        assertThatThrownBy { jdbc.update("UPDATE registry.entrance SET eis_code = ? WHERE id = ?", code, elsewhere) }
            .isInstanceOf(org.springframework.dao.DuplicateKeyException::class.java)
    }
}
