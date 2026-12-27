package zues.app.registry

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
import zues.app.SealedValueRefused
import zues.app.SharedPostgres
import zues.app.policy.Asking
import java.sql.DriverManager
import java.util.UUID

/**
 * The party's contacts as entered, sealed under the entrance's key (PM-SEC-010, ADR-017 §2.3), read from the raw row by a
 * connection outside the application, as an operator or a stolen backup would see it. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class ContactSealingIT {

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

    @Autowired lateinit var entries: FilingParticularsEntries
    @Autowired lateinit var sealing: ContactEntriesToSeal
    @Autowired lateinit var cipher: FieldCipher
    @Autowired lateinit var keys: EntranceKeys
    @Autowired lateinit var parties: PartyContactToSeal
    @Autowired lateinit var filing: FilingParticulars

    /** One raw row of the table, as the login reads it: each column as stored. */
    private class Raw(val phone: String?, val email: String?, val phoneSealed: ByteArray?, val emailSealed: ByteArray?)

    private fun <T> sql(query: String, vararg args: Any, read: (java.sql.ResultSet) -> T): List<T> =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { c ->
            c.prepareStatement(query).use { s ->
                args.forEachIndexed { i, v -> s.setObject(i + 1, v) }
                if (!query.trimStart().startsWith("SELECT")) { s.executeUpdate(); emptyList() }
                else s.executeQuery().use { rs -> generateSequence { if (rs.next()) read(rs) else null }.toList() }
            }
        }

    private fun raw(party: UUID): List<Raw> = sql(
        "SELECT phone, email, phone_sealed, email_sealed FROM registry.party_contact_entry WHERE party_id = ? ORDER BY entered_at, id", party,
    ) { Raw(it.getString(1), it.getString(2), it.getBytes(3), it.getBytes(4)) }

    /** An entrance and a party of it, written straight into the registry, the entrance given its key. */
    private fun party(): Pair<UUID, UUID> {
        val condominium = UUID.randomUUID()
        val entrance = UUID.randomUUID()
        val party = UUID.randomUUID()
        sql("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Шипка 1')", condominium) {}
        sql("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", entrance, condominium) {}
        sql("INSERT INTO registry.party (id, full_name, entrance_id) VALUES (?, 'Анна Петрова', ?)", party, entrance) {}
        EntranceScope.within(EntranceScope.of(entrance)) { keys.provision(entrance) }
        return entrance to party
    }

    private fun opened(entrance: UUID, row: Raw) = EntranceScope.within(EntranceScope.of(entrance)) {
        row.phoneSealed?.let { cipher.open(entrance, CONTACT_PHONE, it) } to row.emailSealed?.let { cipher.open(entrance, CONTACT_EMAIL, it) }
    }

    @Test
    fun `PM-SEC-010 a new contact is stored sealed, never in plaintext`() {
        val (entrance, party) = party()
        val answer = EntranceScope.within(EntranceScope.of(entrance)) {
            entries.contacts(entrance, party, EnterContacts("+359 88 123 4567", "anna@example.bg"), Asking(null, null))
        }
        assertThat(answer).isEqualTo(EnterContacts("+359 88 123 4567", "anna@example.bg"))   // the answer is unchanged
        val row = raw(party).single()
        assertThat(row.phone).isNull()
        assertThat(row.email).isNull()
        assertThat(String(row.phoneSealed!!, Charsets.ISO_8859_1)).doesNotContain("4567")
        assertThat(String(row.emailSealed!!, Charsets.ISO_8859_1)).doesNotContain("anna")
        assertThat(opened(entrance, row)).isEqualTo("+359 88 123 4567" to "anna@example.bg")
        // a value written in plaintext beside a sealed one is refused by the table itself
        val both = runCatching {
            sql("INSERT INTO registry.party_contact_entry (id, entrance_id, party_id, phone, phone_sealed, entered_at) VALUES (?, ?, ?, 'x', ?, now())",
                UUID.randomUUID(), entrance, party, row.phoneSealed!!) {}
        }.exceptionOrNull()
        assertThat(both).hasMessageContaining("party_contact_entry_phone_one_way")
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val (entrance, party) = party()
        val (other, ofOther) = party()
        // rows as written before the cipher: in plaintext
        sql("INSERT INTO registry.party_contact_entry (id, entrance_id, party_id, phone, email, entered_at) VALUES (?, ?, ?, '+359 2 000 000', 'Anna@Example.bg', now())", UUID.randomUUID(), entrance, party) {}
        sql("INSERT INTO registry.party_contact_entry (id, entrance_id, party_id, phone, entered_at) VALUES (?, ?, ?, '+359 2 111 111', now())", UUID.randomUUID(), other, ofOther) {}
        EntranceScope.within(EntranceScope.of(entrance)) { entries.contacts(entrance, party, EnterContacts(null, "new@example.bg"), Asking(null, null)) }

        val system = EntranceScope.System("ContactSealingIT: the one-off sealing")
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isEqualTo(2)
        val once = raw(party) + raw(ofOther)
        assertThat(once).allMatch { it.phone == null && it.email == null }
        assertThat(raw(party).map { opened(entrance, it) }).containsExactly("+359 2 000 000" to "Anna@Example.bg", null to "new@example.bg")
        assertThat(raw(ofOther).map { opened(other, it) }).containsExactly("+359 2 111 111" to null)   // each under its own entrance's key

        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        val twice = raw(party) + raw(ofOther)
        assertThat(twice.map { it.phoneSealed?.toList() to it.emailSealed?.toList() }).isEqualTo(once.map { it.phoneSealed?.toList() to it.emailSealed?.toList() })

        // the sealing is the one change the table lets through: a sealed row is not unsealed, swapped or emptied
        sql("UPDATE registry.party_contact_entry SET phone = 'x', phone_sealed = NULL WHERE party_id = ?", party) {}
        sql("UPDATE registry.party_contact_entry SET email_sealed = phone_sealed WHERE party_id = ?", party) {}
        assertThat(raw(party).map { it.phoneSealed?.toList() to it.emailSealed?.toList() })
            .isEqualTo(once.take(2).map { it.phoneSealed?.toList() to it.emailSealed?.toList() })

        // … and on a row still in plaintext, only the sealing itself goes through: not one that also moves the row,
        // seals a value the row does not hold, or leaves the plaintext beside its seal
        val (third, ofThird) = party()
        sql("INSERT INTO registry.party_contact_entry (id, entrance_id, party_id, phone, entered_at) VALUES (?, ?, ?, '+359 2 222 222', now())", UUID.randomUUID(), third, ofThird) {}
        val seal = byteArrayOf(1, 0, 0, 0, 1) + ByteArray(40)
        listOf(
            "UPDATE registry.party_contact_entry SET phone = NULL, phone_sealed = ?, entered_at = entered_at + interval '1 day' WHERE party_id = ?",
            "UPDATE registry.party_contact_entry SET phone = NULL, phone_sealed = ?, email_sealed = '\\x01'::bytea WHERE party_id = ?",
            "UPDATE registry.party_contact_entry SET phone = NULL, email_sealed = ? WHERE party_id = ?",
            "UPDATE registry.party_contact_entry SET phone = '+359 2 333 333', email_sealed = ? WHERE party_id = ?",
            "UPDATE registry.party_contact_entry SET phone_sealed = ? WHERE party_id = ?",
            "UPDATE registry.party_contact_entry SET phone = NULL WHERE ?::bytea IS NOT NULL AND party_id = ?",   // a value dropped, not sealed
        ).forEach { tamper -> runCatching { sql(tamper, seal, ofThird) {} } }
        val untouched = raw(ofThird).single()
        assertThat(listOf(untouched.phone, untouched.email, untouched.phoneSealed, untouched.emailSealed)).containsExactly("+359 2 222 222", null, null, null)
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isEqualTo(1)
        assertThat(raw(ofThird).map { opened(third, it) }).containsExactly("+359 2 222 222" to null)
    }

    /** The party's own row as stored: its plaintext document and its sealed one. */
    private fun current(party: UUID): Pair<String?, ByteArray?> =
        sql("SELECT contact::text, contact_sealed FROM registry.party WHERE id = ?", party) { it.getString(1) to it.getBytes(2) }.single()

    private fun <T> scoped(entrance: UUID, work: () -> T): T = EntranceScope.within(EntranceScope.of(entrance), work)

    @Test
    fun `PM-SEC-010 a party's new contact is stored sealed, never in plaintext`() {
        val (entrance, party) = party()
        // a document from before the cipher, with a key the entry does not touch
        sql("UPDATE registry.party SET contact = '{\"phone\": \"+359 2 000 000\", \"note\": \"вход Б\"}'::jsonb WHERE id = ?", party) {}
        scoped(entrance) { entries.contacts(entrance, party, EnterContacts(null, "anna@example.bg"), Asking(null, null)) }
        val (plain, sealed) = current(party)
        assertThat(plain).isNull()
        assertThat(String(sealed!!, Charsets.ISO_8859_1)).doesNotContain("anna", "note", "000")
        // the newest entry stands, the other key is kept, and the filing reads it as before
        assertThat(scoped(entrance) { cipher.open(entrance, PARTY_CONTACT, sealed) }).isEqualTo("""{"note":"вход Б","email":"anna@example.bg"}""")
        assertThat(scoped(entrance) { filing.contacts(entrance, party) }).isEqualTo(FilingContacts(null, "anna@example.bg"))
        // a party registered now starts with no document at all; a plaintext one beside a sealed one is refused
        val (_, fresh) = party()
        assertThat(current(fresh)).isEqualTo(null to null)
        val both = runCatching { sql("UPDATE registry.party SET contact = '{}'::jsonb WHERE id = ?", party) {} }.exceptionOrNull()
        assertThat(both).hasMessageContaining("party_contact_one_way")
    }

    @Test
    fun `PM-SEC-010 a party's contact opens only under its own entrance`() {
        val (entrance, party) = party()
        val (other, ofOther) = party()
        scoped(entrance) { entries.contacts(entrance, party, EnterContacts("+359 88 123 4567", null), Asking(null, null)) }
        val sealed = current(party).second!!
        // another entrance's work does not reach this entrance's key …
        assertThat(runCatching { scoped(other) { cipher.open(entrance, PARTY_CONTACT, sealed) } }.exceptionOrNull()).hasMessageContaining("outside this work's scope")
        // … and the value copied into another entrance's party fails its tag under that entrance's key
        sql("UPDATE registry.party SET contact = NULL, contact_sealed = ? WHERE id = ?", sealed, ofOther) {}
        assertThat(runCatching { scoped(other) { filing.contacts(other, ofOther) } }.exceptionOrNull()).isInstanceOf(SealedValueRefused::class.java)
        assertThat(scoped(entrance) { filing.contacts(entrance, party) }).isEqualTo(FilingContacts("+359 88 123 4567", null))
    }

    @Test
    fun `PM-SEC-010 sealing existing parties twice changes nothing`() {
        val (entrance, party) = party()
        val (other, ofOther) = party()
        val (_, empty) = party()
        sql("UPDATE registry.party SET contact = '{\"phone\": \"+359 2 000 000\", \"email\": \"Anna@Example.bg\"}'::jsonb WHERE id = ?", party) {}
        sql("UPDATE registry.party SET contact = '{\"phone\": \"+359 2 111 111\"}'::jsonb WHERE id = ?", ofOther) {}
        sql("UPDATE registry.party SET contact = '{}'::jsonb WHERE id = ?", empty) {}
        val system = EntranceScope.System("ContactSealingIT: the one-off sealing of parties")
        assertThat(EntranceScope.within(system) { parties.sealExisting() }).isEqualTo(2)
        assertThat(current(party).first).isNull()
        assertThat(current(ofOther).first).isNull()
        assertThat(current(empty)).isEqualTo("{}" to null)   // an empty document holds nothing to seal
        assertThat(scoped(entrance) { filing.contacts(entrance, party) }).isEqualTo(FilingContacts("+359 2 000 000", "Anna@Example.bg"))
        assertThat(scoped(other) { filing.contacts(other, ofOther) }).isEqualTo(FilingContacts("+359 2 111 111", null))   // each under its own entrance's key
        val once = listOf(party, ofOther, empty).map { current(it).second?.toList() }
        assertThat(EntranceScope.within(system) { parties.sealExisting() }).isZero()
        assertThat(listOf(party, ofOther, empty).map { current(it).second?.toList() }).isEqualTo(once)
    }
}
