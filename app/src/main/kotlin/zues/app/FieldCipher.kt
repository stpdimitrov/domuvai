package zues.app

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.SpringApplication
import org.springframework.context.ApplicationContext
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.system.exitProcess

/**
 * A field the records-of-processing register marks personal (PM-SEC-005), named `schema.table.column` as the register
 * names it. [email] says how a value is made comparable for its blind index: trimmed, and lower-cased for an e-mail.
 */
data class PersonalField(val qualified: String, val email: Boolean = false) {
    init { require(qualified.matches(Regex("""[a-z_]+\.[a-z_]+\.[a-z_]+"""))) { "a personal field is named schema.table.column, not '$qualified'" } }

    fun normalised(value: String): String = value.trim().let { if (email) it.lowercase(Locale.ROOT) else it }
}

/**
 * The field-cipher port (PM-SEC-010, ADR-017 §2.3): the one place a personal-data field is sealed, opened or indexed.
 * A module calls it with the entrance whose row it writes or reads; it holds and reads no key of its own.
 */
interface FieldCipher {
    /** [plaintext] sealed under [entranceId]'s DEK, bound to that entrance, [field] and the key's version. */
    fun seal(entranceId: UUID, field: PersonalField, plaintext: String): ByteArray

    /** What [seal] sealed — only under the same entrance and field; anything else is [SealedValueRefused]. */
    fun open(entranceId: UUID, field: PersonalField, sealed: ByteArray): String

    /** As [seal], for a personal value held as bytes: an uploaded file, or an archive that carries personal data. */
    fun sealBytes(entranceId: UUID, field: PersonalField, plaintext: ByteArray): ByteArray

    /** What [sealBytes] sealed, on [open]'s terms. */
    fun openBytes(entranceId: UUID, field: PersonalField, sealed: ByteArray): ByteArray

    /** The blind index of [value] for an equality look-up on [field]: a keyed hash, never the plaintext (§2.3). */
    fun index(entranceId: UUID, field: PersonalField, value: String): ByteArray

    /** As [index], under the key version that sealed [sealed]: two rows' indexes then compare across a key rotation. */
    fun indexAs(entranceId: UUID, field: PersonalField, value: String, sealed: ByteArray): ByteArray
}

/** A sealed value that does not open here: named by entrance and field, never by what it holds. */
open class SealedValueRefused(entranceId: UUID, field: PersonalField, why: String) :
    IllegalStateException("a sealed ${field.qualified} of entrance $entranceId does not open: $why (PM-SEC-010)")

/**
 * The entrance's key itself is gone — no key in the keyring, or its KEK destroyed in the KMS (ADR-017 §2.5) — not a value
 * changed or misplaced: a reader may show its row without the value. Every other refusal stays a failure.
 */
class EntranceKeyGone(entranceId: UUID, field: PersonalField) : SealedValueRefused(entranceId, field, "the entrance's key is gone")

/**
 * The envelope cipher over the per-entrance keyring. A sealed value is a header — the format byte, the DEK's version and
 * a fresh 96-bit nonce — then AES-256-GCM's ciphertext and tag. The associated data binds the entrance, the field and the
 * version, so a value copied to another entrance, field or version fails its tag. The key used is always the scope's:
 * a request scoped to other entrances is refused before any key is touched (ADR-002 amendment, RLS-01).
 */
@Component
class EnvelopeFieldCipher(private val keyring: Keyring) : FieldCipher {
    private val random = SecureRandom()

    // Rule: PM-SEC-010
    override fun seal(entranceId: UUID, field: PersonalField, plaintext: String): ByteArray =
        sealBytes(entranceId, field, plaintext.toByteArray(Charsets.UTF_8))

    // Rule: PM-SEC-010
    override fun open(entranceId: UUID, field: PersonalField, sealed: ByteArray): String = String(openBytes(entranceId, field, sealed), Charsets.UTF_8)

    // Rule: PM-SEC-010
    override fun sealBytes(entranceId: UUID, field: PersonalField, plaintext: ByteArray): ByteArray {
        inScope(entranceId)
        val dek = keyring.current(entranceId)
        try {
            val nonce = ByteArray(NONCE).also(random::nextBytes)
            val header = ByteBuffer.allocate(HEADER).put(FORMAT).putInt(dek.version).put(nonce).array()
            return header + gcm(Cipher.ENCRYPT_MODE, dek.key, nonce, bound(entranceId, field, dek.version)).doFinal(plaintext)
        } finally { dek.key.fill(0) }
    }

    // Rule: PM-SEC-010
    override fun openBytes(entranceId: UUID, field: PersonalField, sealed: ByteArray): ByteArray {
        inScope(entranceId)
        if (sealed.size < HEADER + TAG || sealed[0] != FORMAT) throw SealedValueRefused(entranceId, field, "not a sealed value of this format")
        val version = ByteBuffer.wrap(sealed, 1, 4).int
        // Rule: PM-SEC-010 — a shredded key is told apart from a changed value: a version the header misnames is not "gone"
        try { keyring.current(entranceId).key.fill(0) } catch (e: NoSuchElementException) { throw EntranceKeyGone(entranceId, field) }
        val key = try { keyring.dek(entranceId, version) } catch (e: NoSuchElementException) {
            throw SealedValueRefused(entranceId, field, "it names key version $version, which the entrance does not hold")
        }
        return try {
            gcm(Cipher.DECRYPT_MODE, key, sealed.copyOfRange(5, HEADER), bound(entranceId, field, version)).doFinal(sealed, HEADER, sealed.size - HEADER)
        } catch (e: GeneralSecurityException) {
            throw SealedValueRefused(entranceId, field, "its tag fails (${e.javaClass.simpleName}) — another entrance's, another field's, or changed")
        } finally { key.fill(0) }
    }

    // Rule: PM-SEC-010 — a keyed hash under a per-entrance index key derived from the DEK, never the DEK itself (§2.3)
    override fun index(entranceId: UUID, field: PersonalField, value: String): ByteArray {
        inScope(entranceId)
        val dek = keyring.current(entranceId)
        return indexUnder(entranceId, field, value, dek.key, dek.version)
    }

    // Rule: PM-SEC-010
    override fun indexAs(entranceId: UUID, field: PersonalField, value: String, sealed: ByteArray): ByteArray {
        inScope(entranceId)
        if (sealed.size < HEADER + TAG || sealed[0] != FORMAT) throw SealedValueRefused(entranceId, field, "not a sealed value of this format")
        val version = ByteBuffer.wrap(sealed, 1, 4).int
        return indexUnder(entranceId, field, value, keyring.dek(entranceId, version), version)
    }

    /** [dek] is this call's own copy, zeroed here. */
    private fun indexUnder(entranceId: UUID, field: PersonalField, value: String, dek: ByteArray, version: Int): ByteArray {
        val indexKey = try { hkdf(dek, INDEX_SALT, "$entranceId:${field.qualified}:k$version".toByteArray()) } finally { dek.fill(0) }
        return try { hmac(indexKey, field.normalised(value).toByteArray(Charsets.UTF_8)) } finally { indexKey.fill(0) }
    }

    private fun inScope(entranceId: UUID) = when (val scope = EntranceScope.current()) {
        is EntranceScope.System -> Unit
        is EntranceScope.Entrances -> check(entranceId in scope.ids) { "entrance $entranceId is outside this work's scope: its key is not used (PM-SEC-010)" }
        EntranceScope.None -> throw IllegalStateException("no entrance scope: no entrance's key is used (PM-SEC-010)")
    }

    private fun bound(entranceId: UUID, field: PersonalField, version: Int) = "domuvai:field:v1:$entranceId:${field.qualified}:k$version".toByteArray()

    private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, associated: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, nonce))
        updateAAD(associated)
    }

    companion object {
        const val FORMAT: Byte = 1
        private const val NONCE = 12
        private const val TAG = 16
        private const val HEADER = 1 + 4 + NONCE
        private val INDEX_SALT = "domuvai:blind-index:v1".toByteArray()

        fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

        /** HKDF-SHA256, RFC 5869 §2.2–2.3: extract a PRK from [ikm] under [salt], expand it under [info] to [length] bytes. */
        fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
            require(length in 1..255 * 32) { "HKDF-SHA256 gives 1 to ${255 * 32} bytes" }
            val prk = hmac(salt, ikm)
            val out = ByteArray(length)
            var block = ByteArray(0)
            var at = 0
            var i = 1
            while (at < length) {
                block = hmac(prk, block + info + byteArrayOf(i++.toByte()))
                block.copyInto(out, at, 0, minOf(block.size, length - at))
                at += block.size
            }
            prk.fill(0)
            block.fill(0)
            return out
        }
    }
}

/** Plaintext a module still holds in a column the register marks personal; the module seals it in place, idempotently. */
interface PlaintextToSeal {
    /** What is sealed, as the log names it: the table and columns, never a value. */
    val what: String

    /** Seals every row still in plaintext and empties its plaintext; a second call finds none. Returns how many. */
    fun sealExisting(): Int
}

/**
 * The one-off operator command `DOMUVAI_SEAL_EXISTING=1` (PM-SEC-010, ADR-017 §2.3): every module's plaintext personal
 * fields sealed in a SYSTEM scope, after the start-up key check passed; then the process stops. An ordinary start seals
 * nothing it did not write.
 */
@Component
@Order(100)
class SealExisting(
    private val modules: ObjectProvider<PlaintextToSeal>,
    private val context: ApplicationContext,
    @Value("\${domuvai.cipher.seal-existing:}") flag: String,
) : ApplicationRunner {
    private val on = flag.trim().also { require(it.isEmpty() || it == "1") { "DOMUVAI_SEAL_EXISTING is '$flag': the only value it takes is 1" } } == "1"

    /** How the one-off command stops the process; a test watches it instead. */
    internal var exit: (Int) -> Unit = { exitProcess(it) }

    // Rule: PM-SEC-010
    override fun run(args: ApplicationArguments) {
        if (!on) return
        EntranceScope.within(EntranceScope.System("the one-off sealing of existing personal data")) {
            modules.orderedStream().forEach { log.warn("cipher: {} — {} row(s) sealed (PM-SEC-010)", it.what, it.sealExisting()) }
        }
        log.warn("cipher: the one-off sealing command is done; the process stops")
        exit(SpringApplication.exit(context))
    }

    private companion object {
        val log = LoggerFactory.getLogger(SealExisting::class.java)
    }
}
