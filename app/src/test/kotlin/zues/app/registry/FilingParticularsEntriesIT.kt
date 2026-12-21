package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.app.policy.Asking
import java.util.UUID

/** REG-06 against real PostgreSQL: the filing's particulars are written, kept, and read back through the published read. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class FilingParticularsEntriesIT {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }

    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var entries: FilingParticularsEntries
    @Autowired lateinit var filing: FilingParticulars

    private val nobody = Asking(null, null)

    private fun entrance(condominium: UUID, label: String): UUID = UUID.randomUUID().also {
        jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, ?, 'GA')", it, condominium, label)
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

        entries.identifiers(a, EnterIdentifiers(" 68134.501.12 ", "EIS-0"), nobody)
        entries.identifiers(a, EnterIdentifiers("68134.501.12", "EIS-1"), nobody)
        entries.contacts(a, member, EnterContacts("+359 88 000 0000", null), nobody)
        entries.contacts(a, member, EnterContacts("+359 88 123 4567", "anna@example.bg"), nobody)

        assertThat(filing.condominium(a)).isEqualTo(FilingCondominium(condominium, "ул. Шипка 1", "68134.501.12", "EIS-1"))
        assertThat(filing.contacts(a, member)).isEqualTo(FilingContacts("+359 88 123 4567", "anna@example.bg"))

        // a party of another entrance is not this one's to write; an unknown entrance has no building
        val b = entrance(condominium, "Б")
        assertThatThrownBy { entries.contacts(b, member, EnterContacts("x", null), nobody) }.isInstanceOf(NoSuchElementException::class.java)
        assertThatThrownBy { entries.identifiers(UUID.randomUUID(), EnterIdentifiers("x"), nobody) }.isInstanceOf(NoSuchElementException::class.java)
        assertThatThrownBy { entries.contacts(a, member, EnterContacts("   ", null), nobody) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(filing.contacts(a, member)).isEqualTo(FilingContacts("+359 88 123 4567", "anna@example.bg"))
    }

    @Test
    fun `PM-SEC-004 every write is a history row with when, and no UPDATE, DELETE or TRUNCATE removes one`() {
        val a = entrance(condominium(), "А")
        val member = party(a)
        entries.identifiers(a, EnterIdentifiers("68134.501.12", null), nobody)
        entries.contacts(a, member, EnterContacts("+359 88 123 4567", null), nobody)
        entries.contacts(a, member, EnterContacts(null, "anna@example.bg"), nobody)

        fun contactRows() = jdbc.queryForList("SELECT phone, email FROM registry.party_contact_entry WHERE party_id = ? ORDER BY entered_at", member)
        assertThat(contactRows().map { it["phone"] to it["email"] }).containsExactly("+359 88 123 4567" to null, null to "anna@example.bg")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.party_contact_entry WHERE party_id = ? AND entered_at IS NOT NULL", Int::class.java, member)).isEqualTo(2)

        jdbc.update("UPDATE registry.party_contact_entry SET phone = 'x' WHERE party_id = ?", member)
        jdbc.update("DELETE FROM registry.party_contact_entry WHERE party_id = ?", member)
        jdbc.update("UPDATE registry.condominium_identifier_entry SET cadastral_id = 'x' WHERE entrance_id = ?", a)
        jdbc.update("DELETE FROM registry.condominium_identifier_entry WHERE entrance_id = ?", a)
        assertThat(contactRows().map { it["phone"] to it["email"] }).containsExactly("+359 88 123 4567" to null, null to "anna@example.bg")
        assertThat(jdbc.queryForList("SELECT cadastral_id FROM registry.condominium_identifier_entry WHERE entrance_id = ?", String::class.java, a))
            .containsExactly("68134.501.12")
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.party_contact_entry") }.hasMessageContaining("not emptied")
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.condominium_identifier_entry") }.hasMessageContaining("not emptied")
    }
}
