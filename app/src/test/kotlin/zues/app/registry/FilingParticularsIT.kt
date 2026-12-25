package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID
import zues.app.SharedPostgres

/** REG-03b against real PostgreSQL: the filing's reads read the stored rows, and only the entrance's own party. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class FilingParticularsIT {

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
    @Autowired lateinit var filing: FilingParticulars

    private fun entrance(condominium: UUID, label: String): UUID = UUID.randomUUID().also {
        jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, ?, 'GA')", it, condominium, label)
    }

    private fun party(entrance: UUID, contact: String): UUID = UUID.randomUUID().also {
        jdbc.update("INSERT INTO registry.party (id, full_name, entrance_id, contact) VALUES (?, 'Анна Петрова', ?, ?::jsonb)", it, entrance, contact)
    }

    @Test
    fun `PM-REG-003 the building is read as stored, an identifier not stored is absent, an unknown entrance has none`() {
        val identified = UUID.randomUUID()
        jdbc.update("INSERT INTO registry.condominium (id, address, cadastral_id) VALUES (?, 'ул. Шипка 1', '68134.501.12')", identified)
        val bare = UUID.randomUUID()
        jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Раковски 1')", bare)

        val coded = entrance(identified, "А")
        val code = "EIS-" + UUID.randomUUID()
        jdbc.update("UPDATE registry.entrance SET eis_code = ? WHERE id = ?", code, coded)
        assertThat(filing.condominium(coded)).isEqualTo(FilingCondominium(identified, "ул. Шипка 1", "68134.501.12", code))
        // the code is the entrance's own (PM-REG-004): a sibling of the same building reads the cadastral id, not the code
        assertThat(filing.condominium(entrance(identified, "Б"))).isEqualTo(FilingCondominium(identified, "ул. Шипка 1", "68134.501.12", null))
        assertThat(filing.condominium(entrance(bare, "А"))).isEqualTo(FilingCondominium(bare, "ул. Раковски 1", null, null))
        assertThat(filing.condominium(UUID.randomUUID())).isNull()
    }

    @Test
    fun `PM-REG-003 a party's contacts are read as stored, absent when not stored, and never for another entrance's party`() {
        val condominium = UUID.randomUUID()
        jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Витоша 5')", condominium)
        val a = entrance(condominium, "А")
        val b = entrance(condominium, "Б")
        val full = party(a, """{"phone":"+359 88 123 4567","email":"anna@example.bg"}""")
        val none = party(a, "{}")

        assertThat(filing.contacts(a, full)).isEqualTo(FilingContacts("+359 88 123 4567", "anna@example.bg"))
        assertThat(filing.contacts(a, none)).isEqualTo(FilingContacts(null, null))
        assertThat(filing.contacts(b, full)).isNull()
        assertThat(filing.contacts(a, UUID.randomUUID())).isNull()
    }
}
