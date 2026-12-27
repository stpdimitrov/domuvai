package zues.app

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.SpringApplication
import org.springframework.context.ApplicationContext
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import zues.law.ENGINE_VERSION
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** A DEK and its version, handed to one caller: its own copy, zeroed by it once used. */
class Dek(val version: Int, val key: ByteArray)

/** Gives a new entrance its key in the flow that creates it; the registry calls it, so the root depends on no module. */
fun interface EntranceKeys {
    fun provision(entranceId: UUID)
}

/** Every entrance the registry holds — the registry implements it, so the root depends on no module (ADR-003). */
fun interface RegisteredEntrances {
    fun ids(): List<UUID>
}

/**
 * One version of an entrance's DEK as the keyring keeps it: wrapped under the KEK named, never in the clear. It is
 * wrapped with its entrance and version as the context, so a row copied to another entrance or version does not unwrap.
 */
class KeyringRow(val entranceId: UUID, val version: Int, val kmsKeyId: String, val wrappedDek: ByteArray) {
    val context: ByteArray get() = context(entranceId, version)

    companion object {
        // Rule: PM-SEC-010
        fun context(entranceId: UUID, version: Int): ByteArray = "domuvai:entrance:$entranceId:v$version".toByteArray()
    }
}

/**
 * The per-entrance keyring (PM-SEC-010, ADR-017 §2.3): `app.entrance_key`, added to and never changed — a rotation adds
 * a version. A DEK is made here, wrapped by the entrance's KEK in the KMS and stored only wrapped; unwrapped, it lives
 * in memory for [cacheFor] at most (§4: an operational setting, not a legal number), and is never logged.
 */
@Component
class Keyring(
    private val jdbc: JdbcTemplate,
    private val kms: Kms,
    private val clock: Clock,
    @Value("\${domuvai.keyring.dek-cache}") private val cacheFor: Duration,
) : EntranceKeys, AutoCloseable {
    private val random = SecureRandom()

    /** An unwrapped DEK, its version and the instant it is dropped. Read, filled and zeroed only inside the map's per-key lock. */
    private class Cached(val version: Int, val dek: ByteArray, val until: Instant)
    private val cache = ConcurrentHashMap<UUID, Cached>()

    /** Drops every expired DEK even when nobody asks again: an idle key is gone within twice its lifetime. */
    private val sweeper = Executors.newSingleThreadScheduledExecutor { Thread(it, "keyring-dek-sweep").apply { isDaemon = true } }.also {
        require(!cacheFor.isNegative && !cacheFor.isZero) { "domuvai.keyring.dek-cache is $cacheFor: a DEK's lifetime in memory is positive" }
        val every = maxOf(cacheFor.toMillis(), 1000)
        it.scheduleWithFixedDelay(::sweep, every, every, TimeUnit.MILLISECONDS)
    }

    // Rule: PM-SEC-010
    /** Gives [entranceId] its KEK and its first wrapped DEK, unless it has them: a second call creates no second key. */
    override fun provision(entranceId: UUID) {
        latest(entranceId)?.let { return }
        val keyId = kms.createKey(entranceId)
        val dek = ByteArray(DEK_BYTES).also(random::nextBytes)
        val wrapped = try { kms.wrap(keyId, dek, KeyringRow.context(entranceId, 1)) } finally { dek.fill(0) }
        val added = jdbc.update(
            "INSERT INTO app.entrance_key (entrance_id, key_version, kms_key_id, wrapped_dek, algorithm, created_at, software_version) " +
                "VALUES (?, 1, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
            entranceId, keyId, wrapped, ALGORITHM, Timestamp.from(clock.instant()), ENGINE_VERSION,
        )
        if (added == 1) log.info("keyring: entrance {} has its KEK {} and a wrapped DEK, version 1 (PM-SEC-010)", entranceId, keyId)
        else log.warn("keyring: entrance {} was given its key by another writer meanwhile; KEK {} is left unused", entranceId, keyId)
    }

    // Rule: PM-SEC-010
    /** The one-off operator command: every entrance of [entrances] without a key gets one. Idempotent. */
    fun provisionAll(entrances: List<UUID>): List<UUID> {
        val held = all().keys
        return entrances.filterNot { it in held }.onEach(::provision)
    }

    // Rule: PM-SEC-010
    /**
     * The entrance's DEK in force — never made here: an entrance without one is an error, not a lazy creation (§2.4).
     * The caller gets a copy of its own, made under the same lock that fills and zeroes the cached one.
     */
    fun dek(entranceId: UUID): ByteArray = current(entranceId).key

    // Rule: PM-SEC-010
    /** The DEK in force and its version, as [dek] gives it: a copy of the caller's own, which the caller zeroes. */
    fun current(entranceId: UUID): Dek {
        sweep()
        var copy: Dek? = null
        cache.compute(entranceId) { _, held ->
            val now = clock.instant()
            val live = if (held != null && now < held.until) held else {
                held?.dek?.fill(0)
                val row = latest(entranceId) ?: throw NoSuchElementException("entrance $entranceId has no key in the keyring (PM-SEC-010)")
                Cached(row.version, kms.unwrap(row.kmsKeyId, row.wrappedDek, row.context), now.plus(cacheFor))
            }
            copy = Dek(live.version, live.dek.copyOf())
            live
        }
        return copy!!
    }

    // Rule: PM-SEC-010
    /**
     * The DEK of one version — the one a sealed value names. The version in force comes from the cache; an older one is
     * unwrapped for this call alone and never cached. A copy of the caller's own either way.
     */
    fun dek(entranceId: UUID, version: Int): ByteArray {
        val inForce = current(entranceId)
        if (inForce.version == version) return inForce.key
        inForce.key.fill(0)
        val row = rows("WHERE entrance_id = ? AND key_version = ?", entranceId, version).singleOrNull()
            ?: throw NoSuchElementException("entrance $entranceId has no key version $version in the keyring (PM-SEC-010)")
        return kms.unwrap(row.kmsKeyId, row.wrappedDek, row.context)
    }

    // Rule: PM-SEC-010
    /** Zeroes and drops every DEK past its lifetime, each under its own key's lock. */
    fun sweep() {
        val now = clock.instant()
        cache.keys.forEach { id -> cache.computeIfPresent(id) { _, held -> if (now < held.until) held else { held.dek.fill(0); null } } }
    }

    /** How many DEKs are held in memory now. */
    fun cached(): Int = cache.size

    override fun close() {
        sweeper.shutdownNow()
        cache.keys.forEach { id -> cache.computeIfPresent(id) { _, held -> held.dek.fill(0); null } }
    }

    /** Every version of every entrance's key, newest first. */
    fun all(): Map<UUID, List<KeyringRow>> = rows("").groupBy { it.entranceId }

    private fun latest(entranceId: UUID): KeyringRow? = rows("WHERE entrance_id = ?", entranceId).firstOrNull()

    private fun rows(where: String, vararg args: Any): List<KeyringRow> = jdbc.query(
        "SELECT entrance_id, key_version, kms_key_id, wrapped_dek FROM app.entrance_key $where ORDER BY entrance_id, key_version DESC",
        { rs, _ -> KeyringRow(rs.getObject(1, UUID::class.java), rs.getInt(2), rs.getString(3), rs.getBytes(4)) }, *args,
    )

    companion object {
        const val ALGORITHM = "AES-256-GCM"
        const val DEK_BYTES = 32
        private val log = LoggerFactory.getLogger(Keyring::class.java)
    }
}

/**
 * ADR-017 §2.4, assertions 3 and 4, at every start: the KMS answers and a canary round-trips under its own KEK; every
 * entrance the registry holds has a keyring row whose wrapped DEK unwraps. Each logged, pass or fail, with key ids and
 * entrance ids — never a key. Any failure stops the start, naming what failed.
 */
class KeyCheck(private val kms: Kms) {

    // Rule: PM-SEC-010
    fun canary(): TransitCheck.Assertion {
        val what = "the KMS answers and a canary round-trips under ${kms.canaryKeyId}"
        val canary = ByteArray(Keyring.DEK_BYTES).also(SecureRandom()::nextBytes)
        return try {
            val wrapped = kms.wrap(kms.canaryKeyId, canary, CANARY)
            val back = kms.unwrap(kms.canaryKeyId, wrapped, CANARY)
            when {
                holds(wrapped, canary) -> TransitCheck.Assertion(3, what, false, "the wrapped canary holds the canary in the clear")
                !MessageDigest.isEqual(back, canary) -> TransitCheck.Assertion(3, what, false, "the canary unwrapped is not the canary wrapped")
                else -> TransitCheck.Assertion(3, what, true, "${kms.name}: wrap → unwrap returned the canary")
            }
        } catch (e: Exception) {
            TransitCheck.Assertion(3, what, false, "${kms.name} did not answer: ${e.javaClass.simpleName}")
        } finally { canary.fill(0) }
    }

    // Rule: PM-SEC-010
    /** Every entrance has a key, and every version still kept unwraps — each under its own entrance and version. */
    fun keys(entrances: List<UUID>, rows: Map<UUID, List<KeyringRow>>): TransitCheck.Assertion {
        val what = "every entrance has a KEK in the KMS and a wrapped DEK in the keyring"
        val missing = entrances.filter { rows[it].isNullOrEmpty() }
        val unwrapping = entrances.flatMap { rows[it].orEmpty() }.filterNot { row ->
            runCatching { kms.unwrap(row.kmsKeyId, row.wrappedDek, row.context).let { dek -> (dek.size == Keyring.DEK_BYTES).also { dek.fill(0) } } }.getOrDefault(false)
        }
        if (missing.isEmpty() && unwrapping.isEmpty()) {
            return TransitCheck.Assertion(4, what, true, "${entrances.size} entrance(s), KEKs ${entrances.flatMap { e -> rows.getValue(e).map { it.kmsKeyId } }}")
        }
        return TransitCheck.Assertion(4, what, false, listOfNotNull(
            missing.takeIf { it.isNotEmpty() }?.let { "no keyring row for entrance(s) $it" },
            unwrapping.takeIf { it.isNotEmpty() }?.let { r -> "the wrapped DEK does not unwrap for entrance(s) ${r.map { "${it.entranceId} v${it.version} (KEK ${it.kmsKeyId})" }}" },
        ).joinToString("; "))
    }

    // Rule: PM-SEC-010
    fun enforce(entrances: () -> List<UUID>, rows: () -> Map<UUID, List<KeyringRow>>): List<TransitCheck.Assertion> {
        val all = listOf(canary(), keys(entrances(), rows()))
        all.forEach { if (it.passed) log.info("encryption at rest (${TransitCheck.ADR} §2.4): {}", it) else log.error("encryption at rest (${TransitCheck.ADR} §2.4): {}", it) }
        val failed = all.filterNot { it.passed }
        if (failed.isNotEmpty()) throw KeysNotInPlace(failed)
        return all
    }

    private fun holds(wrapped: ByteArray, plain: ByteArray) =
        (0..wrapped.size - plain.size).any { at -> plain.indices.all { wrapped[at + it] == plain[it] } }

    private companion object {
        val log = LoggerFactory.getLogger(KeyCheck::class.java)
        val CANARY = "domuvai:canary".toByteArray()
    }
}

/** The start refused: each failed assertion, named — entrance and key ids, never a key. */
class KeysNotInPlace(val failed: List<TransitCheck.Assertion>) : IllegalStateException(
    "the application does not start: the per-entrance keys are not in place (PM-SEC-010, ${TransitCheck.ADR} §2.3, §2.4) — " +
        failed.joinToString("; ") + ". An existing entrance gets its key by the one-off command DOMUVAI_KEYRING_PROVISION_EXISTING=1",
)

/**
 * Runs [KeyCheck] at every start, once the migrations have run and before the application serves anything, in a SYSTEM
 * scope. With `domuvai.keyring.provision-existing=1` — the one-off operator command — it first gives every entrance
 * without a key its key, then checks, and the process stops: an ordinary start never creates a key.
 */
@Component
class KeyStartCheck(
    private val kms: Kms,
    private val keyring: Keyring,
    private val entrances: RegisteredEntrances,
    private val context: ApplicationContext,
    @Value("\${domuvai.keyring.provision-existing:}") provision: String,
) : SmartInitializingSingleton, ApplicationRunner {
    private val provisioning = provision.trim().also {
        require(it.isEmpty() || it == "1") { "DOMUVAI_KEYRING_PROVISION_EXISTING is '$provision': the only value it takes is 1" }
    } == "1"

    /** How the one-off command stops the process; a test watches it instead. */
    internal var exit: (Int) -> Unit = { exitProcess(it) }

    // Rule: PM-SEC-010
    override fun afterSingletonsInstantiated() = EntranceScope.within(EntranceScope.System("start-up check of the per-entrance keys")) {
        if (provisioning) log.warn("keyring: the one-off command gave entrance(s) {} their keys", keyring.provisionAll(entrances.ids()))
        KeyCheck(kms).enforce(entrances::ids, keyring::all)
        Unit
    }

    // Rule: PM-SEC-010
    override fun run(args: ApplicationArguments) {
        if (!provisioning) return
        log.warn("keyring: the one-off provisioning command is done; the process stops")
        exit(SpringApplication.exit(context))
    }

    private companion object {
        val log = LoggerFactory.getLogger(KeyStartCheck::class.java)
    }
}
