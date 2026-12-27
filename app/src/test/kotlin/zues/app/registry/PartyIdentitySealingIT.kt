package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceKeys
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.SharedPostgres
import java.sql.DriverManager
import java.time.LocalDate
import java.util.Base64
import java.util.UUID

/**
 * A party's name and identity number, sealed under its entrance's key and its number indexed blind (PM-SEC-010,
 * ADR-017 §2.3), read from the raw row by a connection outside the application, as an operator or a stolen backup would
 * see it. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class PartyIdentitySealingIT {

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

        const val EGN = "7501010010"
    }

    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var identities: PartyIdentities
    @Autowired lateinit var sealing: PartyIdentityToSeal
    @Autowired lateinit var cipher: FieldCipher
    @Autowired lateinit var keys: EntranceKeys
    @Autowired lateinit var book: BookService

    /** The party's row as stored: its plaintext name and number, their seals, and the number's index. */
    private class Raw(val name: String?, val idValue: String?, val nameSealed: ByteArray?, val idSealed: ByteArray?, val index: ByteArray?) {
        fun sealedBytes() = listOf(nameSealed?.toList(), idSealed?.toList(), index?.toList())
    }

    private fun <T> sql(query: String, vararg args: Any?, read: (java.sql.ResultSet) -> T): List<T> =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { c ->
            c.prepareStatement(query).use { s ->
                args.forEachIndexed { i, v -> s.setObject(i + 1, v) }
                if (!query.trimStart().startsWith("SELECT")) { s.executeUpdate(); emptyList() }
                else s.executeQuery().use { rs -> generateSequence { if (rs.next()) read(rs) else null }.toList() }
            }
        }

    private fun raw(party: UUID): Raw = sql("SELECT full_name, id_value, full_name_sealed, id_value_sealed, id_value_index FROM registry.party WHERE id = ?", party) {
        Raw(it.getString(1), it.getString(2), it.getBytes(3), it.getBytes(4), it.getBytes(5))
    }.single()

    private fun <T> scoped(entrance: UUID, work: () -> T): T = EntranceScope.within(EntranceScope.of(entrance), work)

    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Шипка ${UUID.randomUUID()}", "А", "GA")).entranceId

    private fun registered(entrance: UUID, name: String, idType: String? = null, idValue: String? = null): UUID =
        scoped(entrance) { ownership.registerParty(RegisterParty(entrance, name, idType, idValue)) }

    /** A party written straight into the registry as before the cipher: in plaintext. */
    private fun legacy(entrance: UUID?, name: String, idType: String?, idValue: String?): UUID = UUID.randomUUID().also {
        val insert = "INSERT INTO registry.party (id, full_name, id_type, id_value, entrance_id) VALUES (?, ?, ?, ?, ?)"
        if (entrance != null) sql(insert, it, name, idType, idValue, entrance) {}
        else {   // as BOOK-02e left it: registered before parties named their entrance
            sql("ALTER TABLE registry.party DROP CONSTRAINT party_registered_in_an_entrance") {}
            sql(insert, it, name, idType, idValue, null) {}
            sql("ALTER TABLE registry.party ADD CONSTRAINT party_registered_in_an_entrance CHECK (entrance_id IS NOT NULL) NOT VALID") {}
        }
    }

    @Test
    fun `PM-SEC-010 a new party's name and identity number are stored sealed, never in plaintext`() {
        val entrance = entrance()
        val party = registered(entrance, "Анна Петрова", "EGN", EGN)
        val row = raw(party)
        assertThat(row.name).isNull()
        assertThat(row.idValue).isNull()
        assertThat(String(row.nameSealed!!, Charsets.ISO_8859_1) + String(row.nameSealed, Charsets.UTF_8)).doesNotContain("Анна", "Петрова")
        assertThat(String(row.idSealed!!, Charsets.ISO_8859_1)).doesNotContain(EGN, "750101")
        assertThat(String(row.index!!, Charsets.ISO_8859_1)).doesNotContain(EGN)
        assertThat(scoped(entrance) { cipher.open(entrance, PARTY_ID_VALUE, row.idSealed) }).isEqualTo(EGN)
        // the reads are unchanged: the name opens for whoever reads it through the registry
        assertThat(scoped(entrance) { identities.names(listOf(party)) }).isEqualTo(mapOf(party to "Анна Петрова"))
        // a plaintext name beside a sealed one, or none at all, is refused by the table itself
        val both = runCatching { sql("UPDATE registry.party SET full_name = 'x' WHERE id = ?", party) {} }.exceptionOrNull()
        assertThat(both).hasMessageContaining("party_full_name_one_way")
        val neither = runCatching { sql("UPDATE registry.party SET full_name_sealed = NULL WHERE id = ?", party) {} }.exceptionOrNull()
        assertThat(neither).hasMessageContaining("party_full_name_one_way")
        val unindexed = runCatching { sql("UPDATE registry.party SET id_value_index = NULL WHERE id = ?", party) {} }.exceptionOrNull()
        assertThat(unindexed).hasMessageContaining("party_id_value_indexed")
    }

    @Test
    fun `PM-SEC-010 a party is found by its identity number through the blind index`() {
        val entrance = entrance()
        val party = registered(entrance, "Иван Петров", "EGN", EGN)
        val passport = registered(entrance, "Мария Иванова", "PASSPORT", "ab12345")
        registered(entrance, "Петър Колев")
        // the number as written down — spaced, lower-cased — finds the same party; the kind is part of the number
        assertThat(scoped(entrance) { identities.withIdentity(entrance, "EGN", " $EGN ") }).containsExactly(party)
        assertThat(scoped(entrance) { identities.withIdentity(entrance, "LNCH", EGN) }).isEmpty()
        assertThat(scoped(entrance) { identities.withIdentity(entrance, "PASSPORT", "AB12345") }).containsExactly(passport)
        assertThat(scoped(entrance) { identities.withIdentity(entrance, "EGN", "7501010011") }).isEmpty()
        // the look-up reads no plaintext: there is none to read
        assertThat(sql("SELECT count(*) FROM registry.party WHERE entrance_id = ? AND id_value IS NOT NULL", entrance) { it.getLong(1) }.single()).isZero()
    }

    @Test
    fun `PM-SEC-010 the same identity number indexes differently in two entrances`() {
        val a = entrance()
        val b = entrance()
        val inA = registered(a, "Иван Петров", "EGN", EGN)
        val inB = registered(b, "Иван Петров", "EGN", EGN)
        assertThat(raw(inA).index!!.toList()).isNotEqualTo(raw(inB).index!!.toList())
        assertThat(raw(inA).idSealed!!.toList()).isNotEqualTo(raw(inB).idSealed!!.toList())
        // each entrance finds its own party, and never the other's
        assertThat(scoped(a) { identities.withIdentity(a, "EGN", EGN) }).containsExactly(inA)
        assertThat(scoped(b) { identities.withIdentity(b, "EGN", EGN) }).containsExactly(inB)
    }

    @Test
    fun `PM-SEC-010 sealing existing parties twice changes nothing`() {
        val entrance = entrance()
        val other = entrance()
        val named = legacy(entrance, "Анна Петрова", "EGN", " $EGN")
        val nameOnly = legacy(other, "Иван Петров", null, null)
        val nowhere = legacy(null, "Никой Никъде", "EGN", "8001010010")   // a party tied to no entrance has no key to seal under
        val fresh = registered(entrance, "Мария Иванова", "EGN", "7601010010")
        val before = raw(fresh).sealedBytes()
        val system = EntranceScope.System("PartyIdentitySealingIT: the one-off sealing of parties")

        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isEqualTo(2)
        listOf(named, nameOnly).map(::raw).forEach { assertThat(listOf(it.name, it.idValue)).containsOnlyNulls() }
        assertThat(raw(nameOnly).idSealed).isNull()
        assertThat(raw(nameOnly).index).isNull()
        assertThat(scoped(entrance) { identities.names(listOf(named)) }).isEqualTo(mapOf(named to "Анна Петрова"))
        assertThat(scoped(other) { identities.names(listOf(nameOnly)) }).isEqualTo(mapOf(nameOnly to "Иван Петров"))   // under its own entrance's key
        assertThat(scoped(entrance) { cipher.open(entrance, PARTY_ID_VALUE, raw(named).idSealed!!) }).isEqualTo(" $EGN")   // as it was written
        assertThat(scoped(entrance) { identities.withIdentity(entrance, "EGN", EGN) }).containsExactly(named)                // found as typed
        assertThat(raw(nowhere).name).isEqualTo("Никой Никъде")
        assertThat(raw(nowhere).nameSealed).isNull()
        assertThat(raw(fresh).sealedBytes()).isEqualTo(before)   // a party sealed when written is not sealed again

        val once = listOf(named, nameOnly, nowhere, fresh).map { raw(it).sealedBytes() }
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        assertThat(listOf(named, nameOnly, nowhere, fresh).map { raw(it).sealedBytes() }).isEqualTo(once)
    }

    @Test
    fun `PM-BOOK-011 a sealed identity number is still never in a list visible to other residents`() {
        val entrance = entrance()
        val unit = scoped(entrance) { registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "FLAT", idealParts = "100.0000"))) }.single()
        val owner = registered(entrance, "Иван Петров", "EGN", EGN)
        scoped(entrance) { ownership.assignTitle(entrance, unit, AssignTitle(owner, "OWN", validFrom = "2026-01-01")) }
        val on = LocalDate.parse("2026-06-01")
        val row = raw(owner)
        val json = ObjectMapper().findAndRegisterModules().writeValueAsString(
            scoped(entrance) { listOf(ownership.ownersAsOf(entrance, on), book.forEntrance(entrance, on)) },
        )
        assertThat(json).contains("Иван Петров").doesNotContain(EGN, "idValue", "idType")
        // nor the number's seal or index, in any encoding a list could carry them
        listOf(row.idSealed!!, row.index!!).forEach { bytes ->
            assertThat(json).doesNotContain(Base64.getEncoder().encodeToString(bytes), bytes.joinToString("") { "%02x".format(it) })
        }
    }
}
