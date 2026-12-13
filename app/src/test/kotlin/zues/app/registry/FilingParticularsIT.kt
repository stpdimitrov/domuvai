package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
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
import java.util.UUID

/** REG-03b against real PostgreSQL: the filing's reads read the stored rows, and only the entrance's own party. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class FilingParticularsIT {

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
        jdbc.update("INSERT INTO registry.condominium (id, address, cadastral_id, eis_code) VALUES (?, 'ул. Шипка 1', '68134.501.12', 'EIS-1')", identified)
        val bare = UUID.randomUUID()
        jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Раковски 1')", bare)

        assertThat(filing.condominium(entrance(identified, "А"))).isEqualTo(FilingCondominium(identified, "ул. Шипка 1", "68134.501.12", "EIS-1"))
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
