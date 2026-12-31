package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.jdbc.core.ConnectionCallback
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
 * The book's remaining personal fields — an animal's passport number, a contract's notary deed, the agreed owner–user
 * terms and document reference, the reason of an answered declaration and the purpose of an access to the book — sealed under the entrance's key (PM-SEC-010, ADR-017 §2.3), read
 * from the raw row. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class BookRecordSealingIT {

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
    @Autowired lateinit var animals: AnimalRepository
    @Autowired lateinit var contracts: ManagementContractRepository
    @Autowired lateinit var rights: OwnerUserRightsRepository
    @Autowired lateinit var aggregates: JdbcAggregateTemplate
    @Autowired lateinit var decisions: BookDeclarationDecisionRepository
    @Autowired lateinit var accesses: BookAccessRepository
    @Autowired lateinit var purposeSealing: BookPurposesToSeal
    @Autowired lateinit var documentRefSealing: RightsDocumentRefsToSeal
    @Autowired lateinit var animalSealing: AnimalPassportsToSeal
    @Autowired lateinit var deedSealing: NotaryDeedsToSeal
    @Autowired lateinit var termsSealing: RightsTermsToSeal
    @Autowired lateinit var reasonSealing: DecisionReasonsToSeal
    @Autowired lateinit var jdbc: JdbcTemplate

    private val day: LocalDate = LocalDate.parse("2026-09-01")
    private val at: Instant = Instant.parse("2026-09-01T08:00:00Z")
    private val secret = "Анна Петрова"

    private class Flat(val entrance: UUID, val unit: UUID, val owner: UUID, val user: UUID)

    private fun flat(): Flat {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
        return EntranceScope.within(EntranceScope.of(entrance)) {
            val unit = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
            Flat(entrance, unit, ownership.registerParty(RegisterParty(entrance, "Петър Колев")), ownership.registerParty(RegisterParty(entrance, "Иван Колев")))
        }
    }

    private fun <T> scoped(flat: Flat, work: () -> T): T = EntranceScope.within(EntranceScope.of(flat.entrance), work)
    private fun <T> system(work: () -> T): T = EntranceScope.within(EntranceScope.System("BookRecordSealingIT: the one-off sealing"), work)

    /** [sql] by the login itself, its session naming no scope: the trigger's own check of the SYSTEM scope is what refuses. */
    private fun outsideSystem(sql: String, seal: ByteArray, id: UUID): Int = system {
        jdbc.execute(ConnectionCallback { connection ->
            connection.createStatement().use { it.execute("SELECT set_config('app.entrances', '', false)") }
            connection.prepareStatement(sql).use { it.setBytes(1, seal); it.setObject(2, id); it.executeUpdate() }
        })!!
    }

    private fun declaration(flat: Flat): UUID = scoped(flat) {
        aggregates.insert(BookDeclaration(UUID.randomUUID(), flat.entrance, flat.unit, flat.owner, "CHANGE", day, "t-1", awaitsApproval = true)).let { it.id }
    }

    /** The row as stored: the plaintext column and the sealed one. */
    private fun raw(table: String, column: String, id: UUID): Pair<String?, ByteArray?> =
        jdbc.queryForObject("SELECT $column, ${column}_sealed FROM registry.$table WHERE id = ?", { rs, _ -> rs.getString(1) to rs.getBytes(2) }, id)!!

    private fun assertSealed(row: Pair<String?, ByteArray?>) {
        assertThat(row.first).isNull()
        assertThat(String(row.second!!, Charsets.UTF_8)).doesNotContain("Анна", "Петрова")
    }

    @Test
    fun `PM-SEC-010 a new animal passport number is stored sealed, never in plaintext`() {
        val flat = flat()
        val animal = Animal(UUID.randomUUID(), flat.entrance, flat.unit, "cat", secret, day, null)
        scoped(flat) { animals.insert(animal) }
        assertSealed(raw("animal", "vet_passport_no", animal.id))
        assertThat(scoped(flat) { animals.findById(animal.id) }).isEqualTo(animal)
        // an animal with no number holds neither, and a cleared number (PM-BOOK-010) leaves neither
        scoped(flat) { animals.update(animal.copy(vetPassportNo = null)) }
        assertThat(raw("animal", "vet_passport_no", animal.id)).isEqualTo(null to null)
    }

    @Test
    fun `PM-SEC-010 a new notary deed is stored sealed, never in plaintext`() {
        val flat = flat()
        val record = ManagementContract(UUID.randomUUID(), flat.entrance, secret, day, null, null, UUID.randomUUID(), "a".repeat(64), null, null, null, at)
        scoped(flat) { contracts.insert(record) }
        assertSealed(raw("management_contract", "notary_deed", record.id))
        assertThat(scoped(flat) { contracts.findByEntranceId(flat.entrance) }).containsExactly(record)
    }

    @Test
    fun `PM-SEC-010 new agreed owner–user terms are stored sealed, never in plaintext`() {
        val flat = flat()
        val entry = OwnerUserRights(UUID.randomUUID(), flat.entrance, flat.unit, flat.owner, flat.user, day, secret, null, null, null, at)
        scoped(flat) { rights.insert(entry) }
        assertSealed(raw("owner_user_rights", "terms", entry.id))
        assertThat(scoped(flat) { rights.findByUnitId(flat.unit) }).containsExactly(entry)
    }

    @Test
    fun `PM-SEC-010 a new decision reason is stored sealed, never in plaintext`() {
        val flat = flat()
        val decision = BookDeclarationDecision(UUID.randomUUID(), flat.entrance, declaration(flat), "REJECTED", secret, day, at, flat.owner)
        scoped(flat) { decisions.insert(decision) }
        assertSealed(raw("book_declaration_decision", "reason", decision.id))
        assertThat(scoped(flat) { decisions.findByEntranceId(flat.entrance) }).containsExactly(decision)
    }

    @Test
    fun `PM-SEC-010 a new book access purpose is stored sealed, never in plaintext`() {
        val flat = flat()
        val entry = BookAccessRow(UUID.randomUUID(), flat.entrance, flat.owner, secret, "BOOK_READ", day, at)
        scoped(flat) { accesses.insert(entry) }
        assertSealed(raw("book_access", "purpose", entry.id))
        assertThat(scoped(flat) { accesses.findByEntranceIdOrderByAtAscIdAsc(flat.entrance) }).containsExactly(entry)
    }

    @Test
    fun `PM-SEC-010 a new document reference is stored sealed, never in plaintext`() {
        val flat = flat()
        val entry = OwnerUserRights(UUID.randomUUID(), flat.entrance, flat.unit, flat.owner, flat.user, day, "ползва мазето", secret, null, null, at)
        scoped(flat) { rights.insert(entry) }
        assertSealed(raw("owner_user_rights", "document_ref", entry.id))
        assertThat(scoped(flat) { rights.findByUnitId(flat.unit) }).containsExactly(entry)
        // an entry that names no document holds neither
        val none = entry.copy(id = UUID.randomUUID(), documentRef = null)
        scoped(flat) { rights.insert(none) }
        assertThat(raw("owner_user_rights", "document_ref", none.id)).isEqualTo(null to null)
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val flat = flat()
        val declaration = declaration(flat)
        val ids = List(5) { UUID.randomUUID() }
        val (animal, contract, right) = ids
        val decision = ids[3]
        val access = ids[4]
        // rows as written before the cipher: in plaintext
        jdbc.update("INSERT INTO registry.animal (id, entrance_id, unit_id, species, vet_passport_no, valid_from) VALUES (?, ?, ?, 'cat', ?, ?)",
            animal, flat.entrance, flat.unit, secret, day)
        jdbc.update("INSERT INTO registry.management_contract (id, entrance_id, notary_deed, deed_date, document_id, document_hash, recorded_at) VALUES (?, ?, ?, ?, ?, ?, now())",
            contract, flat.entrance, secret, day, UUID.randomUUID(), "a".repeat(64))
        jdbc.update("""INSERT INTO registry.owner_user_rights (id, entrance_id, unit_id, owner_party_id, user_party_id, agreed_on, terms, document_ref, entered_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, now())""", right, flat.entrance, flat.unit, flat.owner, flat.user, day, secret, secret)
        jdbc.update("INSERT INTO registry.book_access (id, entrance_id, actor, purpose, kind, book_date, at) VALUES (?, ?, ?, ?, 'BOOK_READ', ?, now())",
            access, flat.entrance, flat.owner, secret, day)
        jdbc.update("""INSERT INTO registry.book_declaration_decision (id, entrance_id, declaration_id, outcome, reason, decided_on, decided_at, decided_by)
               VALUES (?, ?, ?, 'APPROVED', ?, ?, now(), ?)""", decision, flat.entrance, declaration, secret, day, flat.owner)

        val records = listOf(Triple("management_contract", "notary_deed", contract), Triple("owner_user_rights", "terms", right),
            Triple("owner_user_rights", "document_ref", right), Triple("book_declaration_decision", "reason", decision),
            Triple("book_access", "purpose", access))
        val seal = byteArrayOf(1, 0, 0, 0, 1) + ByteArray(40)
        records.forEach { (table, column, id) ->
            val sealing = "UPDATE registry.$table SET $column = NULL, ${column}_sealed = ? WHERE id = ?"
            // the scoped role of a request holds no UPDATE at all
            assertThatThrownBy { scoped(flat) { jdbc.update(sealing, seal, id) } }.rootCause().hasMessageContaining("permission denied")
            // the sealing itself outside the SYSTEM scope, and a changed or moved value, change nothing
            assertThat(outsideSystem(sealing, seal, id)).describedAs(table).isZero()
            system {
                assertThat(jdbc.update("UPDATE registry.$table SET $column = 'x' WHERE id = ?", id)).describedAs(table).isZero()
                assertThat(jdbc.update("UPDATE registry.$table SET $column = NULL, entrance_id = ?, ${column}_sealed = ? WHERE id = ?", flat().entrance, seal, id))
                    .describedAs(table).isZero()
            }
            assertThat(raw(table, column, id)).isEqualTo(secret to null)
        }

        val sealers = listOf(animalSealing, deedSealing, termsSealing, documentRefSealing, reasonSealing, purposeSealing)
        fun stored() = listOf(raw("animal", "vet_passport_no", animal)) + records.map { (table, column, id) -> raw(table, column, id) }
        system { sealers.forEach { assertThat(it.sealExisting()).isEqualTo(1) } }
        val once = stored()
        once.forEach(::assertSealed)
        system { sealers.forEach { assertThat(it.sealExisting()).isZero() } }
        assertThat(stored().map { it.second!!.toList() }).isEqualTo(once.map { it.second!!.toList() })
        assertThat(scoped(flat) { animals.findById(animal)!!.vetPassportNo }).isEqualTo(secret)
        assertThat(scoped(flat) { contracts.findByEntranceId(flat.entrance).single().notaryDeed }).isEqualTo(secret)
        assertThat(scoped(flat) { rights.findByEntranceId(flat.entrance).single() }.let { it.terms to it.documentRef }).isEqualTo(secret to secret)
        assertThat(scoped(flat) { accesses.findByEntranceIdOrderByAtAscIdAsc(flat.entrance).single().purpose }).isEqualTo(secret)
        assertThat(scoped(flat) { decisions.findByEntranceId(flat.entrance).single().reason }).isEqualTo(secret)

        // a sealed row takes no change, not even in the SYSTEM scope, and none is deleted or emptied
        records.forEach { (table, column, id) ->
            system {
                assertThat(jdbc.update("UPDATE registry.$table SET $column = 'x', ${column}_sealed = NULL WHERE id = ?", id)).isZero()
                assertThat(jdbc.update("UPDATE registry.$table SET ${column}_sealed = ? WHERE id = ?", seal, id)).isZero()
            }
            assertThat(jdbc.update("DELETE FROM registry.$table WHERE id = ?", id)).describedAs(table).isZero()
            if (table == "management_contract") {
                // its clauses' foreign key refuses a bare TRUNCATE before any trigger; CASCADE reaches the table's own
                assertThatThrownBy { jdbc.execute("TRUNCATE registry.$table") }.hasMessageContaining("referenced in a foreign key constraint")
                assertThatThrownBy { jdbc.execute("TRUNCATE registry.$table CASCADE") }
                    .hasMessageContaining("registry.$table holds a closed complex's management contracts, and is not emptied")
            } else {
                assertThatThrownBy { jdbc.execute("TRUNCATE registry.$table") }.hasMessageContaining("not emptied")
            }
            // nor by the scoped role of a request: its DELETE changes nothing, and it holds no TRUNCATE at all
            assertThat(scoped(flat) { jdbc.update("DELETE FROM registry.$table WHERE id = ?", id) }).describedAs(table).isZero()
            assertThatThrownBy { scoped(flat) { jdbc.execute("TRUNCATE registry.$table") } }.rootCause().hasMessageContaining("permission denied")
        }
        assertThat(stored().map { it.second!!.toList() }).isEqualTo(once.map { it.second!!.toList() })
    }
}
