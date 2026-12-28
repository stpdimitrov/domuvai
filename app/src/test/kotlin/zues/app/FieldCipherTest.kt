package zues.app

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.HexFormat
import java.util.UUID

/**
 * The field cipher and its blind index (PM-SEC-010, ADR-017 §2.3) over a keyring of two entrances on the local KMS,
 * each with a random DEK of its own. ContactSealingIT runs it on a real Postgres, through the registry's writes.
 */
class FieldCipherTest {

    @TempDir lateinit var dir: Path
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val phone = PersonalField("registry.party_contact_entry.phone")
    private val email = PersonalField("registry.party_contact_entry.email", email = true)

    /** The keyring table, answering each query for the entrance (and version) it names. */
    private class Table(private val held: List<KeyringRow>) : JdbcTemplate() {
        @Suppress("UNCHECKED_CAST")
        override fun <T : Any?> query(sql: String, rowMapper: RowMapper<T>, vararg args: Any?): MutableList<T> =
            held.filter { (args.isEmpty() || it.entranceId == args[0]) && (args.size < 2 || it.version == args[1]) }
                .sortedByDescending { it.version }.toMutableList() as MutableList<T>
    }

    private val kms by lazy { LocalDevKms(dir.resolve("keys")) }

    private fun row(entrance: UUID, version: Int = 1): KeyringRow {
        val keyId = kms.createKey(entrance)
        val dek = ByteArray(32).also(SecureRandom()::nextBytes)
        return KeyringRow(entrance, version, keyId, kms.wrap(keyId, dek, KeyringRow.context(entrance, version)))
    }

    private fun cipher(vararg rows: KeyringRow) = EnvelopeFieldCipher(Keyring(Table(rows.toList()), kms, Clock.systemUTC(), Duration.ofMinutes(5)))

    private fun <T> system(work: () -> T): T = EntranceScope.within(EntranceScope.System("a test of the field cipher"), work)

    @Test
    fun `PM-SEC-010 a sealed contact opens only under its own entrance`() {
        val cipher = cipher(row(a), row(b))
        val sealed = EntranceScope.within(EntranceScope.of(a)) { cipher.seal(a, phone, "+359 88 123 4567") }
        assertThat(String(sealed, Charsets.ISO_8859_1)).doesNotContain("123 4567")
        assertThat(EntranceScope.within(EntranceScope.of(a)) { cipher.open(a, phone, sealed) }).isEqualTo("+359 88 123 4567")
        // under the other entrance's key the tag fails, and the refusal names no value
        val refused = assertThrows<SealedValueRefused> { system { cipher.open(b, phone, sealed) } }
        assertThat(refused.message).contains(b.toString(), phone.qualified).doesNotContain("4567")
        // a request scoped to one entrance never uses another's key, to seal or to open
        assertThrows<IllegalStateException> { EntranceScope.within(EntranceScope.of(b)) { cipher.open(a, phone, sealed) } }
        assertThrows<IllegalStateException> { EntranceScope.within(EntranceScope.of(b)) { cipher.seal(a, phone, "x") } }
        assertThrows<IllegalStateException> { cipher.seal(a, phone, "x") }   // nothing scoped
        // a changed byte does not open either
        assertThrows<SealedValueRefused> { system { cipher.open(a, phone, sealed.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() }) } }
        assertThrows<SealedValueRefused> { system { cipher.open(a, phone, "+359 88 123 4567".toByteArray()) } }
    }

    @Test
    fun `PM-SEC-010 a key that is gone is told apart from a value that was changed`() { system {
        val kept = row(a)
        val sealed = cipher(kept, row(b)).seal(a, phone, "+359 88 123 4567")
        // no keyring row, or a KEK the KMS no longer holds (ADR-017 §2.5): the key is gone
        assertThrows<EntranceKeyGone> { cipher(row(b)).open(a, phone, sealed) }
        val destroyed = KeyringRow(a, 1, "local:entrance:destroyed", kept.wrappedDek)
        assertThrows<EntranceKeyGone> { cipher(destroyed).open(a, phone, sealed) }
        // a changed byte, or a header naming a version the entrance never held, is refused — never read as a key gone
        val changed = sealed.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() }
        val misnamed = sealed.copyOf().also { it[4] = 9 }
        for (value in listOf(changed, misnamed)) {
            val refused = assertThrows<SealedValueRefused> { cipher(kept).open(a, phone, value) }
            assertThat(refused).isNotInstanceOf(EntranceKeyGone::class.java)
        }
    } }

    @Test
    fun `PM-SEC-010 a key file that is gone or emptied is an outage, never a shredded key`() { system {
        val kept = row(a)
        val sealed = cipher(kept).seal(a, phone, "+359 88 123 4567")
        val file = dir.resolve("keys")
        Files.delete(file)
        assertThrows<KmsUnavailable> { cipher(kept).open(a, phone, sealed) }
        Files.write(file, ByteArray(0))
        assertThrows<KmsUnavailable> { cipher(kept).open(a, phone, sealed) }
        kms.createKey(b)   // a file made anew by a later write holds none of the old keys, and is no more believed
        assertThrows<KmsUnavailable> { cipher(kept).open(a, phone, sealed) }
    } }

    @Test
    fun `PM-SEC-010 a ciphertext moved to another field does not open`() { system {
        val cipher = cipher(row(a))
        val sealed = cipher.seal(a, phone, "anna@example.bg")
        assertThrows<SealedValueRefused> { cipher.open(a, email, sealed) }
        assertThat(cipher.open(a, phone, sealed)).isEqualTo("anna@example.bg")
    } }

    @Test
    fun `PM-SEC-010 a value sealed under an older key version still opens, and a new seal uses the version in force`() { system {
        val v1 = row(a, 1)
        val sealed = cipher(v1).seal(a, phone, "+359 2 000 000")
        val rotated = cipher(v1, row(a, 2))
        assertThat(rotated.open(a, phone, sealed)).isEqualTo("+359 2 000 000")
        assertThat(rotated.seal(a, phone, "x")[4].toInt()).isEqualTo(2)   // the header names version 2
        // the version is bound in: a header rewritten to name another version does not open
        assertThrows<SealedValueRefused> { rotated.open(a, phone, sealed.copyOf().also { it[4] = 2 }) }
        // … and one naming a version the entrance does not hold is refused the same way, naming no value
        val absent = assertThrows<SealedValueRefused> { rotated.open(a, phone, sealed.copyOf().also { it[4] = 9 }) }
        assertThat(absent.message).contains("key version 9").doesNotContain("000 000")
    } }

    @Test
    fun `PM-SEC-010 two seals of one value differ but share a blind index`() { system {
        val cipher = cipher(row(a))
        assertThat(cipher.seal(a, email, "anna@example.bg")).isNotEqualTo(cipher.seal(a, email, "anna@example.bg"))
        val index = cipher.index(a, email, "anna@example.bg")
        assertThat(index).hasSize(32).isEqualTo(cipher.index(a, email, "  Anna@Example.BG "))   // trimmed, an e-mail lower-cased
        assertThat(cipher.index(a, phone, " +359 88 ")).isEqualTo(cipher.index(a, phone, "+359 88"))
        assertThat(cipher.index(a, email, "anna@example.bg")).isNotEqualTo(cipher.index(a, phone, "anna@example.bg"))   // a key per field
        assertThat(cipher.index(a, email, "anna@example.bg")).isNotEqualTo(cipher.index(a, email, "ivan@example.bg"))
    } }

    @Test
    fun `PM-SEC-010 the blind index differs between entrances`() { system {
        val cipher = cipher(row(a), row(b))
        assertThat(cipher.index(a, phone, "+359 88 123 4567")).isNotEqualTo(cipher.index(b, phone, "+359 88 123 4567"))
        // and it is not a bare hash of the value: without the entrance's key it cannot be recomputed
        val bare = java.security.MessageDigest.getInstance("SHA-256").digest("+359 88 123 4567".toByteArray())
        assertThat(cipher.index(a, phone, "+359 88 123 4567")).isNotEqualTo(bare)
    } }

    @Test
    fun `PM-SEC-010 HKDF-SHA256 gives RFC 5869's test vectors`() {
        val hex = HexFormat.of()
        // RFC 5869 appendix A.1 (test case 1) and A.3 (test case 3: no salt, no info)
        assertThat(hex.formatHex(EnvelopeFieldCipher.hkdf(hex.parseHex("0b".repeat(22)), hex.parseHex("000102030405060708090a0b0c"), hex.parseHex("f0f1f2f3f4f5f6f7f8f9"), 42)))
            .isEqualTo("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")
        assertThat(hex.formatHex(EnvelopeFieldCipher.hkdf(hex.parseHex("0b".repeat(22)), ByteArray(32), ByteArray(0), 42)))
            .isEqualTo("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8")
    }

    @Test
    fun `PM-SEC-010 the one-off sealing command takes only 1, seals every module's rows in a SYSTEM scope, and stops`() {
        assertThrows<IllegalArgumentException> { SealExisting(org.mockito.kotlin.mock(), org.mockito.kotlin.mock(), "yes") }
        val scopes = mutableListOf<EntranceScope>()
        val module = object : PlaintextToSeal {
            override val what = "a.t (c)"
            override fun sealExisting(): Int { scopes += EntranceScope.current(); return 3 }
        }
        val modules = org.mockito.kotlin.mock<org.springframework.beans.factory.ObjectProvider<PlaintextToSeal>>()
        org.mockito.kotlin.whenever(modules.orderedStream()).thenAnswer { java.util.stream.Stream.of(module) }
        val args = org.springframework.boot.DefaultApplicationArguments()
        var exited: Int? = null
        SealExisting(modules, org.mockito.kotlin.mock(), "").apply { exit = { exited = it } }.run(args)
        assertThat(scopes).isEmpty()   // an ordinary start seals nothing
        assertThat(exited).isNull()
        SealExisting(modules, org.mockito.kotlin.mock(), " 1 ").apply { exit = { exited = it } }.run(args)
        assertThat(scopes.single()).isInstanceOf(EntranceScope.System::class.java)
        assertThat(exited).isEqualTo(0)
    }
}
