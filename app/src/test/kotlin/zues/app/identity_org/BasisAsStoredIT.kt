package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.security.MessageDigest

/**
 * Rule: PM-SYS-010, PM-LAW-007 against real PostgreSQL: every table outside `money` (which has its own test) that keeps
 * a `basis` and its `basis_hash` keeps the basis as `json` or `text`, never a type that rewrites it. The tables are read
 * from the catalogue, so one added later, in any schema, is checked too. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class BasisAsStoredIT {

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
    @Autowired lateinit var tx: TransactionTemplate

    /** Every table outside `money` with both a `basis` and a `basis_hash` column, and the basis column's type. */
    private fun basisTables(): Map<String, String> = jdbc.queryForList(
        """SELECT b.table_schema || '.' || b.table_name AS name, b.data_type FROM information_schema.columns b
             JOIN information_schema.columns h ON h.table_schema = b.table_schema AND h.table_name = b.table_name
                                              AND h.column_name = 'basis_hash'
            WHERE b.table_schema <> 'money' AND b.column_name = 'basis' ORDER BY 1""",
    ).associate { it["name"] as String to it["data_type"] as String }

    @Test
    fun `PM-SYS-010 every table outside money that keeps a basis and its hash keeps the basis as json or text, never jsonb`() {
        val tables = basisTables()
        assertThat(tables.keys).contains("identity_org.association_agreement", "assembly.decision", "compliance.statutory_task")
        assertThat(tables.filterValues { it != "json" && it != "text" }).isEmpty()
    }

    @Test
    fun `PM-LAW-007 a basis stored in any of those columns reads back byte for byte and its basis_hash recomputes from storage`() {
        // What jsonb would rewrite: keys not in its length-first order, no spaces, and Cyrillic text.
        val basis = """{"rule":"чл. 25 ЗУЕС","on":"2026-10-01","founders":[{"partyId":"p","idealPartsPct":"40"}]}"""
        assertThat(basis).isNotEqualTo(jdbc.queryForObject("SELECT ?::jsonb::text", String::class.java, basis))
        val hash = MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) }
        for ((table, type) in basisTables()) {
            tx.execute {
                jdbc.execute("CREATE TEMP TABLE probe ON COMMIT DROP AS SELECT basis FROM $table WITH NO DATA")
                jdbc.update("INSERT INTO probe (basis) VALUES (?::$type)", basis)
                assertThat(jdbc.queryForObject("SELECT basis::text FROM probe", String::class.java)).describedAs("$table.basis as read back").isEqualTo(basis)
                assertThat(jdbc.queryForObject("SELECT encode(sha256(convert_to(basis::text, 'UTF8')), 'hex') FROM probe", String::class.java))
                    .describedAs("$table.basis_hash recomputed by the database").isEqualTo(hash)
            }
        }
    }
}
