package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * A temporary occupant's display name and a disclosure's officer name, sealed under the entrance's key (PM-SEC-010,
 * ADR-017 §2.3), read from the raw row. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class BookNameSealingIT {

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
    @Autowired lateinit var disclosures: BookDisclosureRepository
    @Autowired lateinit var occupantSealing: TemporaryOccupantsToSeal
    @Autowired lateinit var officerSealing: DisclosureOfficersToSeal
    @Autowired lateinit var jdbc: JdbcTemplate

    private val day: LocalDate = LocalDate.parse("2026-09-01")
    private val at: Instant = Instant.parse("2026-09-01T08:00:00Z")

    private class Flat(val entrance: UUID, val unit: UUID, val actor: UUID)

    private fun flat(): Flat {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
        return EntranceScope.within(EntranceScope.of(entrance)) {
            val unit = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
            Flat(entrance, unit, ownership.registerParty(RegisterParty(entrance, "Петър Колев")))
        }
    }

    private fun <T> scoped(flat: Flat, work: () -> T): T = EntranceScope.within(EntranceScope.of(flat.entrance), work)

    private val system = EntranceScope.System("BookNameSealingIT: the one-off sealing")

    private fun occupant(flat: Flat, name: String) = TemporaryOccupant(UUID.randomUUID(), flat.entrance, flat.unit, name, day, day, null, null, at)

    private fun disclosure(flat: Flat, officer: String) = BookDisclosureRow(
        UUID.randomUUID(), flat.entrance, "МВР", officer, "разузнавач", "чл. 7, ал. 4 ЗУЕС", "рег. № 1", day, true, emptySet(), day, at, flat.actor, null, null,
    )

    /** The row as stored: the plaintext column and the sealed one. */
    private fun raw(table: String, column: String, id: UUID): Pair<String?, ByteArray?> =
        jdbc.queryForObject("SELECT $column, ${column}_sealed FROM registry.$table WHERE id = ?", { rs, _ -> rs.getString(1) to rs.getBytes(2) }, id)!!

    private fun occupantRow(id: UUID) = raw("temporary_occupant", "display_name", id)
    private fun officerRow(id: UUID) = raw("book_disclosure", "officer_name", id)

    private fun assertSealed(row: Pair<String?, ByteArray?>) {
        assertThat(row.first).isNull()
        assertThat(String(row.second!!, Charsets.UTF_8)).doesNotContain("Анна", "Петрова")
    }

    @Test
    fun `PM-SEC-010 a new temporary occupant's display name is stored sealed, never in plaintext`() {
        val flat = flat()
        val entry = occupant(flat, "Анна Петрова")
        scoped(flat) { occupants.insert(entry) }
        assertSealed(occupantRow(entry.id))
        assertThat(scoped(flat) { occupants.findByEntranceId(flat.entrance) }).containsExactly(entry)
    }

    @Test
    fun `PM-SEC-010 a new disclosure's officer name is stored sealed, never in plaintext`() {
        val flat = flat()
        val row = disclosure(flat, "Анна Петрова")
        scoped(flat) { disclosures.insert(row) }
        assertSealed(officerRow(row.id))
        assertThat(scoped(flat) { disclosures.findByEntranceIdOrderByAtAscIdAsc(flat.entrance) }).containsExactly(row)
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val flat = flat()
        val occupant = UUID.randomUUID()
        val disclosure = UUID.randomUUID()
        // rows as written before the cipher: in plaintext
        jdbc.update(
            "INSERT INTO registry.temporary_occupant (id, entrance_id, unit_id, display_name, stay_from, stay_to, entered_at) VALUES (?, ?, ?, 'Анна Петрова', ?, ?, now())",
            occupant, flat.entrance, flat.unit, day, day,
        )
        jdbc.update(
            """INSERT INTO registry.book_disclosure (id, entrance_id, requesting_body, officer_name, officer_position, legal_basis, request_reference,
                   request_date, all_units, disclosed_on, at, actor) VALUES (?, ?, 'МВР', 'Анна Петрова', 'разузнавач', 'чл. 7', 'рег. № 1', ?, true, ?, now(), ?)""",
            disclosure, flat.entrance, day, day, flat.actor,
        )
        // a plaintext row takes the sealing and nothing else: not a name changed, not a sealed value beside it, not a column moved with it
        val seal = byteArrayOf(1, 0, 0, 0, 1) + ByteArray(40)
        // the sealing itself, moving the row to another entrance with it, is no sealing either (#1347)
        val elsewhere = flat().entrance
        listOf("temporary_occupant" to "display_name", "book_disclosure" to "officer_name").forEach { (table, column) ->
            val tamper = "UPDATE registry.$table SET $column = NULL, entrance_id = ?, ${column}_sealed = ? WHERE id = ?"
            assertThat(jdbc.update(tamper, elsewhere, seal, if (table == "temporary_occupant") occupant else disclosure)).describedAs(tamper).isZero()
        }
        listOf(
            "UPDATE registry.temporary_occupant SET display_name = 'друго' WHERE id = ? AND ?::bytea IS NOT NULL",
            "UPDATE registry.temporary_occupant SET display_name = NULL, stay_to = stay_to + 1, display_name_sealed = v.s FROM (SELECT ?::uuid AS i, ?::bytea AS s) v WHERE id = v.i",
            "UPDATE registry.book_disclosure SET officer_name = 'друго' WHERE id = ? AND ?::bytea IS NOT NULL",
            "UPDATE registry.book_disclosure SET officer_name = NULL, legal_basis = 'друго', officer_name_sealed = v.s FROM (SELECT ?::uuid AS i, ?::bytea AS s) v WHERE id = v.i",
        ).forEach { tamper -> assertThat(jdbc.update(tamper, if ("temporary" in tamper) occupant else disclosure, seal)).describedAs(tamper).isZero() }
        assertThat(occupantRow(occupant)).isEqualTo("Анна Петрова" to null)
        assertThat(officerRow(disclosure)).isEqualTo("Анна Петрова" to null)

        // other tests of this class leave no plaintext behind, so each command finds exactly the row made here
        assertThat(EntranceScope.within(system) { occupantSealing.sealExisting() }).isEqualTo(1)
        assertThat(EntranceScope.within(system) { officerSealing.sealExisting() }).isEqualTo(1)
        assertSealed(occupantRow(occupant))
        assertSealed(officerRow(disclosure))
        assertThat(scoped(flat) { occupants.findByEntranceId(flat.entrance) }.map { it.displayName }).containsExactly("Анна Петрова")
        assertThat(scoped(flat) { disclosures.findByEntranceIdOrderByAtAscIdAsc(flat.entrance) }.map { it.officerName }).containsExactly("Анна Петрова")

        val once = occupantRow(occupant).second!!.toList() to officerRow(disclosure).second!!.toList()
        assertThat(EntranceScope.within(system) { occupantSealing.sealExisting() }).isZero()
        assertThat(EntranceScope.within(system) { officerSealing.sealExisting() }).isZero()
        assertThat(occupantRow(occupant).second!!.toList() to officerRow(disclosure).second!!.toList()).isEqualTo(once)

        // and a sealed row takes no change at all: not unsealed, not resealed
        assertThat(jdbc.update("UPDATE registry.temporary_occupant SET display_name = 'x', display_name_sealed = NULL WHERE id = ?", occupant)).isZero()
        assertThat(jdbc.update("UPDATE registry.temporary_occupant SET display_name_sealed = ? WHERE id = ?", seal, occupant)).isZero()
        assertThat(jdbc.update("UPDATE registry.book_disclosure SET officer_name = 'x', officer_name_sealed = NULL WHERE id = ?", disclosure)).isZero()
        assertThat(jdbc.update("UPDATE registry.book_disclosure SET officer_name_sealed = ? WHERE id = ?", seal, disclosure)).isZero()
        assertThat(occupantRow(occupant).second!!.toList() to officerRow(disclosure).second!!.toList()).isEqualTo(once)
    }

    // Sealed by hand, as no code of the application writes it: only the table's own length check is in the way
    @Test
    fun `PM-SEC-010 a sealed name shorter or longer than a sealed name can be is refused by the table`() {
        val flat = flat()
        val day = java.sql.Date.valueOf(day)
        val occupant = { bytes: Int ->
            jdbc.update(
                "INSERT INTO registry.temporary_occupant (id, entrance_id, unit_id, display_name_sealed, stay_from, stay_to, entered_at) VALUES (?, ?, ?, ?, ?, ?, now())",
                UUID.randomUUID(), flat.entrance, flat.unit, ByteArray(bytes), day, day,
            )
        }
        val officer = { bytes: Int ->
            jdbc.update(
                """INSERT INTO registry.book_disclosure (id, entrance_id, requesting_body, officer_name_sealed, officer_position, legal_basis, request_reference,
                       request_date, all_units, disclosed_on, at, actor) VALUES (?, ?, 'МВР', ?, 'разузнавач', 'чл. 7', 'рег. № 1', ?, true, ?, now(), ?)""",
                UUID.randomUUID(), flat.entrance, ByteArray(bytes), day, day, flat.actor,
            )
        }
        // 33 bytes of header, nonce and tag; then 1 byte to the old limit of characters at 4 bytes each
        listOf(occupant to 833, officer to 2033).forEach { (insert, longest) ->
            assertThat(insert(34)).isEqualTo(1)
            assertThat(insert(longest)).isEqualTo(1)
            listOf(33, longest + 1).forEach { bytes ->
                assertThatThrownBy { insert(bytes) }.isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("_sealed_length")
            }
        }
    }
}
