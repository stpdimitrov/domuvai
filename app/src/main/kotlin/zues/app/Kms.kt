package zues.app

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The KMS port (PM-SEC-010, ADR-017 §2.3): each entrance has its own key-encryption key (KEK) in the KMS, and the KEK
 * never leaves it — the application holds a key id, and asks the KMS to wrap or unwrap a data-encryption key (DEK).
 * No vendor is chosen yet (§6); [LocalDevKms] is the one adapter, for a machine of one's own and CI.
 */
interface Kms {
    /** What the start-up log calls this KMS — never a key. */
    val name: String

    /** The KEK of the start-up canary (§2.4, assertion 3): a key of its own, never an entrance's. */
    val canaryKeyId: String

    /** Makes a new KEK for [entranceId] inside the KMS and returns its id. */
    fun createKey(entranceId: UUID): String

    /**
     * Wraps [dek] under the KEK [keyId], bound to [context] (an AEAD's associated data, a KMS's encryption context): it
     * unwraps only with the same context — the keyring's is the entrance and the key's version.
     */
    fun wrap(keyId: String, dek: ByteArray, context: ByteArray): ByteArray

    /** A KEK the KMS does not hold (destroyed, ADR-017 §2.5) is a [NoSuchElementException]; no answer is [KmsUnavailable]. */
    fun unwrap(keyId: String, wrapped: ByteArray, context: ByteArray): ByteArray
}

/**
 * A KMS on this machine: AES-256-GCM KEKs, through the JDK alone, kept in a key file of their own (never in Postgres),
 * readable by its owner alone. A wrapped DEK is the nonce, then the ciphertext and its tag, with the context as associated
 * data: the tag refuses a DEK wrapped under another KEK or another context, or changed. Not for personal data in production.
 */
class LocalDevKms(private val file: Path, private val random: SecureRandom = SecureRandom()) : Kms {
    override val name = "LOCAL KMS (key file $file)"
    override val canaryKeyId = CANARY

    // Rule: PM-SEC-010
    init {
        change { keys -> if (CANARY !in keys) keys[CANARY] = ByteArray(32).also(random::nextBytes) }
    }

    // Rule: PM-SEC-010
    override fun createKey(entranceId: UUID): String =
        "local:entrance:$entranceId:${UUID.randomUUID()}".also { id -> change { it[id] = ByteArray(32).also(random::nextBytes) } }

    // Rule: PM-SEC-010
    override fun wrap(keyId: String, dek: ByteArray, context: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        return nonce + cipher(Cipher.ENCRYPT_MODE, keyId, nonce, context).doFinal(dek)
    }

    // Rule: PM-SEC-010
    override fun unwrap(keyId: String, wrapped: ByteArray, context: ByteArray): ByteArray {
        require(wrapped.size > NONCE + TAG) { "a wrapped key under $keyId is too short to be one" }
        return cipher(Cipher.DECRYPT_MODE, keyId, wrapped.copyOf(NONCE), context).doFinal(wrapped, NONCE, wrapped.size - NONCE)
    }

    // Rule: PM-SEC-010
    private fun cipher(mode: Int, keyId: String, nonce: ByteArray, context: ByteArray): Cipher {
        // Rule: PM-SEC-010 — a key file absent, emptied or made anew (no canary) is an outage, never every KEK destroyed
        val keys = read()
        if (CANARY !in keys) throw KmsUnavailable("the local KMS's key file $file is missing or is not the one it made: no key in it is read as destroyed")
        val kek = keys[keyId] ?: throw NoSuchElementException("the local KMS holds no key $keyId")
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(kek, "AES"), GCMParameterSpec(TAG * 8, nonce))
            updateAAD(context)
        }
    }

    private fun read(): MutableMap<String, ByteArray> = try {
        if (!Files.exists(file)) mutableMapOf()
        else Files.readAllLines(file).filter { it.isNotBlank() }
            .associate { it.substringBefore(' ') to Base64.getDecoder().decode(it.substringAfter(' ')) }.toMutableMap()
    } catch (e: IOException) {
        throw KmsUnavailable("the local KMS cannot read its key file $file (${e.javaClass.simpleName})", e)
    }

    /** One change to the key file: locked against every other writer, written whole and moved into place. */
    private fun change(edit: (MutableMap<String, ByteArray>) -> Unit) = synchronized(LOCK) {
        try {
            Files.createDirectories(file.toAbsolutePath().parent)
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), CREATE, WRITE).use { lock ->
                lock.lock().use {
                    val keys = read().also(edit)
                    val next = Files.createTempFile(file.toAbsolutePath().parent, ".${file.fileName}", ".new")
                    Files.setPosixFilePermissions(next, PosixFilePermissions.fromString("rw-------"))   // or no key file at all
                    Files.write(next, keys.map { (id, key) -> "$id ${Base64.getEncoder().encodeToString(key)}" })
                    Files.move(next, file, ATOMIC_MOVE)
                }
            }
        } catch (e: Exception) {
            if (e is KmsUnavailable) throw e
            throw KmsUnavailable("the local KMS cannot write its key file $file, readable by its owner alone (${e.javaClass.simpleName})", e)
        }
    }

    companion object {
        const val CANARY = "local:canary"
        private const val NONCE = 12
        private const val TAG = 16
        private val LOCK = Any()
    }
}

/** The KMS does not answer: the start is refused (PM-SEC-010, ADR-017 §2.4). */
class KmsUnavailable(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Which KMS this start uses — and none means no start, in either deployment mode: no vendor's adapter exists yet (§6),
 * so the one way to start is the local KMS, switched on in so many words with [SWITCH]=1, logged on every start, and
 * refused with an issuer that is not on this machine — the transit escape's rule (ADR-017 §2.4, §7 Q4). Nothing falls
 * back to a KMS nobody chose.
 */
class KmsSetting(local: String, private val file: String, private val issuer: String) {
    private val on: Boolean

    init {
        val value = local.trim()
        // Rule: PM-SEC-010
        require(value.isEmpty() || value == "1") { "$SWITCH is '$local': the only value it takes is 1 (${TransitCheck.ADR} §2.4)" }
        on = value == "1"
    }

    // Rule: PM-SEC-010
    fun kms(): Kms {
        if (!on) throw KmsUnavailable(
            "the application does not start: no KMS is configured, and each entrance's personal data is sealed under its own key " +
                "(PM-SEC-010, ${TransitCheck.ADR} §2.3, §2.4). No vendor's adapter exists yet (§6); $SWITCH=1 is for a machine of one's own and CI",
        )
        require(issuer.isBlank() || TransitCheck.local(issuer.trim())) {
            "$SWITCH is set and the issuer ${TransitCheck.shown(issuer)} is a real one: the local KMS is for a machine of one's own, " +
                "never a deployment that signs real people in (PM-SEC-010, ${TransitCheck.ADR} §2.4, §7 Q4)"
        }
        require(file.isNotBlank()) { "$SWITCH is set and $FILE names no key file for the local KMS" }
        val path = Path.of(file.trim())
        require(path.isAbsolute) { "$FILE is '$file': the local KMS's key file is named by an absolute path" }
        // Rule: PM-SEC-010 — no KEK beside the code that a commit could carry off
        val repo = generateSequence(path.toAbsolutePath().normalize().parent) { it.parent }.firstOrNull { Files.exists(it.resolve(".git")) }
        require(repo == null) { "$FILE is '$file', inside the repository or worktree $repo: the local KMS's keys live outside it" }
        log.warn("LOCAL KMS, NOT FOR PERSONAL DATA IN PRODUCTION: {}=1, the KEKs in {} (PM-SEC-010, {} §2.4)", SWITCH, file, TransitCheck.ADR)
        return LocalDevKms(path)
    }

    companion object {
        const val SWITCH = "DOMUVAI_LOCAL_KMS"
        const val FILE = "DOMUVAI_LOCAL_KMS_FILE"
        private val log = LoggerFactory.getLogger(KmsSetting::class.java)
    }
}

@Configuration
class KmsConfig {
    // Rule: PM-SEC-010
    @Bean
    fun kms(env: Environment): Kms = KmsSetting(
        env.getProperty("domuvai.kms.local").orEmpty(), env.getProperty("domuvai.kms.local-file").orEmpty(),
        env.getProperty("domuvai.auth.issuer-uri").orEmpty(),
    ).kms()
}
