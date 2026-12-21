package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.util.UUID

/**
 * The migration of GOV-05 against rows already stored: the schema is brought to the version before
 * it, an entrance of each earlier form is stored there, and the CHECK is replaced. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
class ManagementFormMigrationIT {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))
    }

    private val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"

    private fun flywayTo(version: String) = Flyway.configure()
        .dataSource("${postgres.jdbcUrl}&currentSchema=$schemas", postgres.username, postgres.password)
        .defaultSchema("public").locations("classpath:db/migration").target(version).load()

    @Test
    fun `PM-GOV-001 the migration keeps the rows stored, admits the fourth form and refuses a fifth`() {
        val before = flywayTo("202611231146").also { it.migrate() }
        val jdbc = JdbcTemplate(before.configuration.dataSource)
        val condominium = UUID.randomUUID()
        jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Раковски 1')", condominium)
        fun store(form: String) = jdbc.update(
            "INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, ?, ?)",
            UUID.randomUUID(), condominium, form, form,
        )
        val earlier = listOf("GA", "ASSOCIATION", "CLOSED_COMPLEX")
        earlier.forEach { store(it) }
        assertThatThrownBy { store("GA+ASSOCIATION") }.isInstanceOf(DataIntegrityViolationException::class.java)

        flywayTo("latest").migrate()

        store("GA+ASSOCIATION")
        assertThatThrownBy { store("COOPERATIVE") }.isInstanceOf(DataIntegrityViolationException::class.java)
            .hasMessageContaining("entrance_management_form_check")
        // each row was labelled with the form it was stored with
        assertThat(jdbc.queryForList("SELECT label FROM registry.entrance WHERE management_form = label", String::class.java))
            .containsExactlyInAnyOrderElementsOf(earlier + "GA+ASSOCIATION")
    }
}
