package zues.app

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.slf4j.LoggerFactory
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.Base64
import java.util.HexFormat
import java.util.UUID

/**
 * The start-up check of the per-entrance keys (PM-SEC-010, ADR-017 §2.4, assertions 3–4), each guard broken on purpose,
 * on the local KMS with KEKs made here, in a key file of this test's own. KeyringIT runs the keyring on a real Postgres.
 */
class KeyCheckTest {

    @TempDir lateinit var dir: Path
    private val log = ListAppender<ILoggingEvent>()
    private val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger

    @BeforeEach fun listen() { log.start(); root.addAppender(log) }
    @AfterEach fun stop() { root.detachAppender(log) }

    private fun local() = LocalDevKms(dir.resolve("keys"))
    private companion object { val DEK = ByteArray(32) { it.toByte() } }
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()

    /** A row as provisioning writes it: a new KEK, a random DEK wrapped under it. */
    private fun row(kms: Kms, entrance: UUID): KeyringRow {
        val keyId = kms.createKey(entrance)
        return KeyringRow(entrance, 1, keyId, kms.wrap(keyId, DEK, KeyringRow.context(entrance, 1)))
    }

    /** A KMS that answers as told — the canary path broken on purpose. */
    private fun kms(wrap: (ByteArray) -> ByteArray, unwrap: (ByteArray) -> ByteArray) = object : Kms {
        override val name = "a test KMS"
        override val canaryKeyId = "test:canary"
        override fun createKey(entranceId: UUID) = "test:$entranceId"
        override fun wrap(keyId: String, dek: ByteArray, context: ByteArray) = wrap(dek)
        override fun unwrap(keyId: String, wrapped: ByteArray, context: ByteArray) = unwrap(wrapped)
    }

    private fun refused(kms: Kms, entrances: List<UUID> = emptyList(), rows: Map<UUID, List<KeyringRow>> = emptyMap()) =
        assertThrows<KeysNotInPlace> { KeyCheck(kms).enforce({ entrances }, { rows }) }

    @Test
    fun `PM-SEC-010 a start with an unreachable KMS fails closed`() {
        val down = kms({ throw java.io.IOException("connection refused") }, { throw java.io.IOException("connection refused") })
        assertThat(refused(down).failed.map { it.toString() })
            .contains("assertion 3 FAIL — the KMS answers and a canary round-trips under test:canary: a test KMS did not answer: IOException")
        // the local KMS whose key file cannot be made: no KMS, no start
        val blocked = Files.writeString(dir.resolve("a-file"), "")
        assertThrows<KmsUnavailable> { LocalDevKms(blocked.resolve("keys")) }
    }

    @Test
    fun `PM-SEC-010 a canary that does not round-trip fails the start`() {
        val wrong = kms({ it.reversedArray() + 1 }, { ByteArray(32) })
        assertThat(refused(wrong).failed.single().detail).isEqualTo("the canary unwrapped is not the canary wrapped")
        val clear = kms({ byteArrayOf(9) + it }, { it.copyOfRange(1, it.size) })   // round-trips, and seals nothing
        assertThat(refused(clear).failed.single().detail).isEqualTo("the wrapped canary holds the canary in the clear")
        // the local KMS round-trips, and logs it
        assertThat(KeyCheck(local()).enforce({ emptyList() }, { emptyMap() })).allMatch { it.passed }
        assertThat(log.list.map { it.formattedMessage }).anyMatch { "assertion 3 PASS — the KMS answers and a canary round-trips under local:canary" in it }
    }

    @Test
    fun `PM-SEC-010 an entrance without a keyring row fails the start and is named`() {
        val kms = local()
        val failed = refused(kms, listOf(a, b), mapOf(a to listOf(row(kms, a)), b to emptyList())).failed.single()
        assertThat(failed.toString()).isEqualTo("assertion 4 FAIL — every entrance has a KEK in the KMS and a wrapped DEK in the keyring: no keyring row for entrance(s) [$b]")
        val both = KeyCheck(kms).enforce({ listOf(a, b) }, { mapOf(a to listOf(row(kms, a)), b to listOf(row(kms, b))) })
        assertThat(both.last().passed).isTrue()
    }

    @Test
    fun `PM-SEC-010 a wrapped DEK that does not unwrap fails the start`() {
        val kms = local()
        val good = row(kms, a)
        val tampered = row(kms, b).let { KeyringRow(b, 1, it.kmsKeyId, it.wrappedDek.copyOf().also { w -> w[w.size - 1] = (w.last() + 1).toByte() }) }
        val otherKey = KeyringRow(b, 1, good.kmsKeyId, row(kms, b).wrappedDek)   // wrapped under b's KEK, named as a's
        for (bad in listOf(tampered, otherKey)) {
            val failed = refused(kms, listOf(a, b), mapOf(a to listOf(good), b to listOf(bad))).failed.single()
            assertThat(failed.detail).isEqualTo("the wrapped DEK does not unwrap for entrance(s) [$b v1 (KEK ${bad.kmsKeyId})]")
        }
        // every version still kept is checked, not only the newest
        val older = KeyringRow(a, 1, good.kmsKeyId, tampered.wrappedDek)
        val newer = row(kms, a).let { KeyringRow(a, 2, it.kmsKeyId, kms.wrap(it.kmsKeyId, DEK, KeyringRow.context(a, 2))) }
        assertThat(refused(kms, listOf(a), mapOf(a to listOf(newer, older))).failed.single().detail).contains("[$a v1 (KEK ${good.kmsKeyId})]")
    }

    @Test
    fun `PM-SEC-010 a key row copied whole from one entrance to another does not unwrap`() {
        val kms = local()
        val ofA = row(kms, a)
        val copied = KeyringRow(b, 1, ofA.kmsKeyId, ofA.wrappedDek)   // A's KEK id and wrapped DEK, filed under B
        val failed = refused(kms, listOf(a, b), mapOf(a to listOf(ofA), b to listOf(copied))).failed.single()
        assertThat(failed.detail).isEqualTo("the wrapped DEK does not unwrap for entrance(s) [$b v1 (KEK ${ofA.kmsKeyId})]")
        // … nor through the keyring: B's DEK is never A's
        val keyring = Keyring(rows(copied), kms, Clock.systemUTC(), Duration.ofMinutes(5))
        assertThrows<javax.crypto.AEADBadTagException> { keyring.dek(b) }
        // … and a version copied to another version does not either
        assertThrows<javax.crypto.AEADBadTagException> { Keyring(rows(KeyringRow(a, 2, ofA.kmsKeyId, ofA.wrappedDek)), kms, Clock.systemUTC(), Duration.ofMinutes(5)).dek(a) }
        assertThat(Keyring(rows(ofA), kms, Clock.systemUTC(), Duration.ofMinutes(5)).dek(a)).isEqualTo(DEK)
    }

    /** A keyring table that holds these rows, and nothing else. */
    private fun rows(vararg held: KeyringRow): JdbcTemplate = mock {
        on { query(any<String>(), any<RowMapper<KeyringRow>>(), org.mockito.kotlin.anyVararg<Any>()) } doReturn held.toList()
    }

    /** A clock a test moves. */
    private class Moving(@Volatile var now: Instant) : Clock() {
        override fun instant() = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
    }

    @Test
    fun `PM-SEC-010 a cached DEK is never handed out zeroed while another caller drops it`() {
        val kms = local()
        val clock = Moving(Instant.parse("2026-12-27T10:00:00Z"))
        Keyring(rows(row(kms, a)), kms, clock, Duration.ofSeconds(1)).use { keyring ->
            val wrong = AtomicInteger()
            val pool = Executors.newFixedThreadPool(8)
            val callers = (1..7).map { pool.submit { repeat(300) { if (!keyring.dek(a).contentEquals(DEK)) wrong.incrementAndGet() } } }
            val mover = pool.submit { repeat(600) { clock.now = clock.now.plusSeconds(2); keyring.sweep() } }
            (callers + mover).forEach { it.get(60, TimeUnit.SECONDS) }
            pool.shutdown()
            assertThat(wrong.get()).isZero()
            // what a caller gets is its own: zeroing it changes nothing the next caller sees
            keyring.dek(a).fill(0)
            assertThat(keyring.dek(a)).isEqualTo(DEK)
        }
    }

    @Test
    fun `PM-SEC-010 a DEK leaves memory once its lifetime is over, asked for again or not`() {
        val kms = local()
        val clock = Moving(Instant.parse("2026-12-27T10:00:00Z"))
        Keyring(rows(row(kms, a)), kms, clock, Duration.ofMinutes(5)).use { keyring ->
            keyring.dek(a)
            assertThat(keyring.cached()).isEqualTo(1)
            clock.now = clock.now.plus(Duration.ofMinutes(4))
            keyring.sweep()
            assertThat(keyring.cached()).isEqualTo(1)
            clock.now = clock.now.plus(Duration.ofMinutes(1))
            keyring.sweep()
            assertThat(keyring.cached()).isZero()
        }
        // nobody asks again: the keyring's own sweep drops it
        Keyring(rows(row(kms, a)), kms, clock, Duration.ofSeconds(1)).use { keyring ->
            keyring.dek(a)
            clock.now = clock.now.plusSeconds(2)
            val until = System.nanoTime() + Duration.ofSeconds(10).toNanos()
            while (keyring.cached() > 0 && System.nanoTime() < until) Thread.sleep(50)
            assertThat(keyring.cached()).isZero()
        }
    }

    @Test
    fun `PM-SEC-010 the one-off provisioning command takes only 1`() {
        for (value in listOf("yes", "true", "0")) {
            assertThrows<IllegalArgumentException> { KeyStartCheck(local(), mock(), mock(), mock(), value) }
                .also { assertThat(it).hasMessageContaining("DOMUVAI_KEYRING_PROVISION_EXISTING is '$value': the only value it takes is 1") }
        }
        var stopped: Int? = null
        KeyStartCheck(local(), mock(), mock(), mock(), "").also { it.exit = { code -> stopped = code } }.run(mock())
        assertThat(stopped).describedAs("an ordinary start does not stop").isNull()
    }

    @Test
    fun `PM-SEC-010 a professional start without a real KMS or the local switch fails closed`() {
        val runner = ApplicationContextRunner().withUserConfiguration(KmsConfig::class.java)
            .withPropertyValues("domuvai.kms.local-file=${dir.resolve("keys")}")
        for (mode in listOf("PROFESSIONAL", "SELF_MANAGED")) {
            runner.withPropertyValues("domuvai.deployment.mode=$mode", "domuvai.kms.local=").run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().isInstanceOf(KmsUnavailable::class.java).hasMessageContaining("no KMS is configured")
            }
        }
        runner.withPropertyValues("domuvai.kms.local=yes").run { assertThat(it.startupFailure).rootCause().hasMessageContaining("the only value it takes is 1") }
        runner.withPropertyValues("domuvai.kms.local=1", "domuvai.auth.issuer-uri=https://id.example.com/realms/domuvai").run {
            assertThat(it.startupFailure).rootCause().hasMessageContaining("DOMUVAI_LOCAL_KMS is set and the issuer https://id.example.com/realms/domuvai is a real one")
        }
        runner.withPropertyValues("domuvai.kms.local=1", "domuvai.kms.local-file=").run { assertThat(it.startupFailure).rootCause().hasMessageContaining("names no key file") }
        runner.withPropertyValues("domuvai.kms.local=1", "domuvai.kms.local-file=local-kms/keys").run { assertThat(it.startupFailure).rootCause().hasMessageContaining("an absolute path") }
        val checkout = Files.createDirectories(dir.resolve("checkout/.git")).parent   // a repository or a worktree (.git a folder or a file)
        runner.withPropertyValues("domuvai.kms.local=1", "domuvai.kms.local-file=${checkout.resolve("app/build/keys")}").run {
            assertThat(it.startupFailure).rootCause().hasMessageContaining("inside the repository or worktree $checkout")
        }
        runner.withPropertyValues("domuvai.kms.local=1", "domuvai.deployment.mode=PROFESSIONAL").run { context ->
            assertThat(context).hasNotFailed()
            assertThat(log.list.map { it.formattedMessage }).anyMatch { it.startsWith("LOCAL KMS, NOT FOR PERSONAL DATA IN PRODUCTION: DOMUVAI_LOCAL_KMS=1") }
        }
    }

    @Test
    fun `PM-SEC-010 no log line holds a DEK or KEK`() {
        val kms = KmsSetting("1", dir.resolve("keys").toString(), "").kms()
        val jdbc = mock<JdbcTemplate> { on { update(any<String>(), org.mockito.kotlin.anyVararg<Any>()) } doReturn 1 }
        val keyring = Keyring(jdbc, kms, Clock.systemUTC(), Duration.ofMinutes(5))
        keyring.provision(a)
        val args = argumentCaptor<Any>()
        verify(jdbc).update(any<String>(), args.capture(), args.capture(), args.capture(), args.capture(), args.capture(), args.capture())
        val (keyId, wrapped) = args.allValues[1] as String to args.allValues[2] as ByteArray
        val dek = kms.unwrap(keyId, wrapped, KeyringRow.context(a, 1))
        val row = KeyringRow(a, 1, keyId, wrapped)
        KeyCheck(kms).enforce({ listOf(a) }, { mapOf(a to listOf(row)) })
        runCatching { KeyCheck(kms).enforce({ listOf(a, b) }, { mapOf(a to listOf(row), b to listOf(KeyringRow(b, 1, keyId, wrapped.copyOf(40)))) }) }
            .onFailure { LoggerFactory.getLogger(javaClass).error("the start is refused", it) }

        val keks = Files.readAllLines(dir.resolve("keys")).map { Base64.getDecoder().decode(it.substringAfter(' ')) }
        val secrets = (keks + listOf(dek)).flatMap { listOf(Base64.getEncoder().encodeToString(it), HexFormat.of().formatHex(it), it.contentToString()) }
        val logged = log.list.map { it.formattedMessage + (it.throwableProxy?.let(ThrowableProxyUtil::asString) ?: "") }
        assertThat(keks).hasSize(2)
        assertThat(logged).anyMatch { "KEK $keyId" in it }.anyMatch { "the start is refused" in it }
        secrets.forEach { secret -> assertThat(logged).noneMatch { secret in it } }
    }
}
