package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.math.BigDecimal
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * An association body's composition and the ground of a refusal to serve, stored only sealed (PM-SEC-010, ADR-017 §2.3):
 * what a new write leaves and what the one-off command makes of the rows written before the cipher, read from the raw
 * rows by a connection outside the application. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class IdentityOrgSealingIT {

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

        private const val COMPOSITION = "Иван Иванов, председател"
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var associations: AssociationStore
    @Autowired lateinit var refusals: RefusalStore
    @Autowired lateinit var compositions: BodyCompositionsToSeal
    @Autowired lateinit var grounds: RefusalReasonsToSeal

    private fun <T> connected(work: (java.sql.Connection) -> T): T =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use(work)

    private fun update(statement: String): Int = connected { c -> c.createStatement().use { it.executeUpdate(statement) } }

    private fun raw(table: String, column: String, where: String): Pair<String?, ByteArray?> = connected { c ->
        c.createStatement().use { s ->
            s.executeQuery("SELECT $column, ${column}_sealed FROM identity_org.$table WHERE $where").use { it.next(); it.getString(1) to it.getBytes(2) }
        }
    }

    private fun entrance() = registry.registerEntrance(RegisterEntrance("ул. Шипка ${UUID.randomUUID()}", "А", "ASSOCIATION")).entranceId

    private fun party(entrance: UUID) = UUID.randomUUID().also { update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES ('$it', '$entrance', 'Собственик')") }

    @Test
    fun `PM-SEC-010 a new composition is stored sealed, never in plaintext`() {
        val entrance = entrance()
        val agreement = AssociationAgreement(
            UUID.randomUUID(), entrance, "Сдружение", "София", "обновяване", "с мнозинство", listOf(AssociationBody("УС", COMPOSITION, "управлява")),
            emptyList(), LocalDate.parse("2026-03-01"), BigDecimal("67"), BigDecimal("67"), "a".repeat(64), "l", "e", Instant.parse("2026-03-01T10:00:00Z"),
        )
        EntranceScope.within(EntranceScope.of(entrance)) { associations.add(agreement, "{}", null) }

        val (plain, sealed) = raw("association_body", "composition", "agreement_id = '${agreement.agreementId}'")
        assertThat(plain).isNull()
        assertThat(String(sealed!!, Charsets.UTF_8)).doesNotContain("Иван")
        assertThat(EntranceScope.within(EntranceScope.of(entrance)) { associations.of(entrance)!!.bodies.single().composition }).isEqualTo(COMPOSITION)
    }

    @Test
    fun `PM-SEC-010 a new reason is stored sealed, never in plaintext`() {
        val entrance = entrance()
        val party = party(entrance)
        val stored = RefusalGround.entries.map { ground ->
            val refusal = BoardServiceRefusal(UUID.randomUUID(), party, LocalDate.parse("2026-03-01"), "Протокол № 1", ground, Instant.parse("2026-03-01T10:00:00Z"))
            EntranceScope.within(EntranceScope.of(entrance)) { refusals.add(entrance, refusal, null) }
            val (plain, sealed) = raw("board_service_refusal", "reason", "id = '${refusal.refusalId}'")
            assertThat(plain).isNull()
            assertThat(String(sealed!!, Charsets.UTF_8)).doesNotContain(ground.name)
            sealed
        }
        // one length for every ground, so the sealed value does not say which it is
        assertThat(stored.map { it.size }.distinct()).hasSize(1)
        assertThat(EntranceScope.within(EntranceScope.of(entrance)) { refusals.ofEntrance(entrance).map { it.reason } }).containsExactlyInAnyOrderElementsOf(RefusalGround.entries)
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val entrance = entrance()
        val agreement = UUID.randomUUID()
        val refusal = UUID.randomUUID()
        // the rows as they stood before the cipher: plaintext, their references' triggers off
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                s.execute("INSERT INTO identity_org.association_agreement (id, entrance_id, name, seat, purpose, decision_order, agreed_on, founders_pct, threshold_pct, basis, basis_hash, law_version, engine_version, at) " +
                    "VALUES ('$agreement', '$entrance', 'н', 'с', 'ц', 'р', '2026-03-01', 67, 67, '{}', '${"a".repeat(64)}', 'l', 'e', now())")
                s.execute("INSERT INTO identity_org.association_body (agreement_id, ordinal, name, composition, mandate) VALUES ('$agreement', 1, 'УС', '$COMPOSITION', 'управлява')")
                s.execute("INSERT INTO identity_org.board_service_refusal (id, entrance_id, party_id, on_day, protocol_ref, reason, at) " +
                    "VALUES ('$refusal', '$entrance', '${UUID.randomUUID()}', '2026-03-01', 'П', 'LASTING_ILLNESS', now())")
            }
        }
        val rows = listOf(
            Triple("association_body", "composition", "agreement_id = '$agreement'"),
            Triple("board_service_refusal", "reason", "id = '$refusal'"),
        )
        val shaped = "'\\x${"00".repeat(53)}'::bytea"
        fun refused(table: String, where: String, set: String) =
            assertThatThrownBy { update("UPDATE identity_org.$table SET $set WHERE $where") }.describedAs("$table: $set").isInstanceOf(SQLException::class.java)
        // on a plaintext row: another value, or the sealing shape with another column changed, is not let through
        refused(rows[0].first, rows[0].third, "composition = 'друг'")
        refused(rows[0].first, rows[0].third, "composition = NULL, composition_sealed = $shaped, mandate = 'друг'")
        refused(rows[1].first, rows[1].third, "reason = 'PROLONGED_ABSENCE'")
        refused(rows[1].first, rows[1].third, "reason = NULL, reason_sealed = $shaped, protocol_ref = 'друг'")

        // the sealing shape itself is let through in a SYSTEM scope alone: not as the scoped role, whatever it claims,
        // nor as the login outside one
        rows.forEach { (table, column, where) ->
            val sealing = "UPDATE identity_org.$table SET $column = NULL, ${column}_sealed = $shaped WHERE $where"
            assertThatThrownBy {
                connected { c ->
                    c.createStatement().use { s ->
                        s.execute("SET app.entrances = '$entrance'")      // the row is the scope's own, so the trigger answers
                        s.execute("SET ROLE domuvai_scoped")
                        s.executeUpdate(sealing)
                    }
                }
            }.describedAs("$table as domuvai_scoped").isInstanceOf(SQLException::class.java).hasMessageContaining("never changed or removed")
            assertThatThrownBy { update(sealing) }.describedAs("$table outside SYSTEM").isInstanceOf(SQLException::class.java)
        }
        // the rows as written before the cipher still read, from their plaintext
        fun readsBoth() = EntranceScope.within(EntranceScope.of(entrance)) {
            assertThat(associations.of(entrance)!!.bodies.single().composition).isEqualTo(COMPOSITION)
            assertThat(refusals.ofEntrance(entrance).single().reason).isEqualTo(RefusalGround.LASTING_ILLNESS)
        }
        readsBoth()

        val system = EntranceScope.System("IdentityOrgSealingIT: the one-off sealing")
        fun seal() = EntranceScope.within(system) { compositions.sealExisting() + grounds.sealExisting() }
        assertThat(seal()).isEqualTo(2)
        val once = rows.map { (table, column, where) ->
            val (plain, sealed) = raw(table, column, where)
            assertThat(plain).isNull()
            sealed!!.toList()
        }
        assertThat(seal()).isZero()
        assertThat(rows.map { (table, column, where) -> raw(table, column, where).second!!.toList() }).isEqualTo(once)
        readsBoth()
        // on a sealed row: neither another sealed value nor the plaintext back
        rows.forEach { (table, column, where) ->
            refused(table, where, "${column}_sealed = $shaped")
            refused(table, where, "$column = 'друг', ${column}_sealed = NULL")
        }
        // nor is a row removed, or a table emptied
        rows.forEach { (table, _, where) ->
            listOf("DELETE FROM identity_org.$table WHERE $where", "TRUNCATE identity_org.$table").forEach {
                assertThatThrownBy { update(it) }.describedAs(it).isInstanceOf(SQLException::class.java).hasMessageContaining("never changed or removed")
            }
        }
    }
}
