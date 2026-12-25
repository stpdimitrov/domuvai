package zues.app.assembly

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import java.util.UUID

/** The archive location's tables on a real Postgres: what is entered is never changed, removed or emptied. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class ProtocolArchivePersistenceIT {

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

    @Test
    fun `PM-GA-022 the archive's history and the log of who read it are kept - the database refuses a change`() {
        val read = UUID.randomUUID()
        jdbc.update("INSERT INTO assembly.protocol_archive_read (id, entrance_id, assembly_id, at, outcome) VALUES (?, ?, ?, now(), 'OPEN')", read, UUID.randomUUID(), UUID.randomUUID())
        for (change in listOf("UPDATE assembly.protocol_archive_read SET outcome = 'SERVED' WHERE id = '$read'", "DELETE FROM assembly.protocol_archive_read WHERE id = '$read'",
            "TRUNCATE assembly.protocol_archive_read", "TRUNCATE assembly.protocol_archive")) {
            assertThatThrownBy { jdbc.execute(change) }.isInstanceOf(DataAccessException::class.java)
        }
    }
}
