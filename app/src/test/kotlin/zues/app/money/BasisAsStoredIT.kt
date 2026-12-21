package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.postgresql.util.PGobject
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

/**
 * Rule: PM-SYS-010, PM-LAW-007 against real PostgreSQL: every money table that keeps a `basis` and its `basis_hash`
 * keeps the basis as the very text that was hashed, so the hash recomputes from storage alone. The tables are read
 * from the catalogue, so one added later is checked too. Docker-gated — runs in CI.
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

    /** Every money table with both a `basis` and a `basis_hash` column, and the basis column's type. */
    private fun basisTables(): Map<String, String> = jdbc.queryForList(
        """SELECT b.table_name, b.data_type FROM information_schema.columns b
             JOIN information_schema.columns h ON h.table_schema = b.table_schema AND h.table_name = b.table_name
                                              AND h.column_name = 'basis_hash'
            WHERE b.table_schema = 'money' AND b.column_name = 'basis' ORDER BY b.table_name""",
    ).associate { it["table_name"] as String to it["data_type"] as String }

    /** What jsonb would rewrite: keys not in its length-first order, no spaces, and Cyrillic text. */
    private val basis = BasisJson.canonical(
        sortedMapOf("aa" to "чл. 50 ЗУЕС", "b" to 1, "legalDate" to "2027-01-01", "units" to listOf(sortedMapOf("idealPartsPpm" to 125000, "c" to null))),
    )

    @Test
    fun `PM-SYS-010 every money table that keeps a basis and its hash keeps the basis as json, never jsonb`() {
        val tables = basisTables()
        assertThat(tables.keys).contains("charge_run", "payment", "tariff_version", "fund_handover_statement", "monthly_report")
        assertThat(tables.filterValues { it != "json" }).isEmpty()
    }

    @Test
    fun `PM-LAW-007 a basis written through the money mapping reads back byte for byte and its basis_hash recomputes from storage`() {
        assertThat(basis).isNotEqualTo(jdbc.queryForObject("SELECT ?::jsonb::text", String::class.java, basis))   // the probe is one jsonb would rewrite
        val hash = BasisJson.hash(basis)
        val written = JsonbWritingConverter().convert(JsonbValue(basis))
        for (table in basisTables().keys) {
            tx.execute {
                jdbc.execute("CREATE TEMP TABLE probe ON COMMIT DROP AS SELECT basis, basis_hash FROM money.$table WITH NO DATA")
                jdbc.update("INSERT INTO probe (basis, basis_hash) VALUES (?, ?)", written, hash)
                val read = JsonbReadingConverter().convert(jdbc.queryForObject("SELECT basis FROM probe", PGobject::class.java)!!)
                assertThat(read.json).describedAs("money.$table.basis as read back").isEqualTo(basis)
                assertThat(BasisJson.hash(read.json)).describedAs("money.$table.basis_hash recomputed").isEqualTo(hash)
                assertThat(jdbc.queryForObject("SELECT encode(sha256(convert_to(basis::text, 'UTF8')), 'hex') FROM probe", String::class.java))
                    .describedAs("money.$table.basis_hash recomputed by the database").isEqualTo(hash)
            }
        }
    }
}
