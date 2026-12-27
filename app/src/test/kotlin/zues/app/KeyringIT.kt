package zues.app

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.reset
import org.mockito.kotlin.whenever
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ApplicationContext
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID

/**
 * The keyring against a real Postgres (PM-SEC-010, ADR-017 §2.3, §2.4): an entrance gets its key in the flow that
 * registers it, the one-off provisioning is idempotent, the table is append-only, and a start with an entrance that
 * holds no key is refused, naming it. Docker-gated — runs in CI, on the local KMS the test task switches on.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class KeyringIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()
        private const val SCHEMAS = "registry,identity_org,assembly,money,maintenance,compliance,evidence,intake,app,public"

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$SCHEMAS" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var keyring: Keyring
    @MockitoSpyBean lateinit var kms: Kms   // the local KMS itself; one test makes it fail

    /** A connection as the login, out of the application's scoping: it sees and may try everything. */
    private fun <T> sql(work: (java.sql.Connection) -> T): T = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use(work)

    /** An entrance written straight into the registry, as one written before the keyring existed — with no key. */
    private fun keyless(): UUID = UUID.randomUUID().also { id ->
        sql { c ->
            val condominium = UUID.randomUUID()
            c.createStatement().use { it.execute("INSERT INTO registry.condominium (id, address) VALUES ('$condominium', 'ул. Ключова 1')") }
            c.createStatement().use { it.execute("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES ('$id', '$condominium', 'А', 'GA')") }
        }
    }

    private fun versions(entrance: UUID): Int = sql { c ->
        c.createStatement().use { s -> s.executeQuery("SELECT count(*) FROM app.entrance_key WHERE entrance_id = '$entrance'").use { it.next(); it.getInt(1) } }
    }

    private fun start(): Throwable? = runCatching {
        SpringApplicationBuilder(DomuvaiApplication::class.java).run(
            "--spring.datasource.url=${postgres.jdbcUrl}&currentSchema=$SCHEMAS", "--spring.datasource.username=${postgres.username}",
            "--spring.datasource.password=${postgres.password}", "--server.port=0",
        ).close()
    }.exceptionOrNull()

    private fun system(why: String) = EntranceScope.System(why)

    @Test
    fun `PM-SEC-010 a new entrance gets its key when it is created`() {
        val id = UUID.randomUUID()
        EntranceScope.within(EntranceScope.of(id)) { registry.registerEntrance(RegisterEntrance("ул. Нова 1", "А", "GA"), id) }
        assertThat(versions(id)).isEqualTo(1)
        val row = EntranceScope.within(system("test")) { keyring.all().getValue(id).first() }
        assertThat(row.kmsKeyId).startsWith("local:entrance:$id:")
        assertThat(EntranceScope.within(EntranceScope.of(id)) { keyring.dek(id) }).hasSize(Keyring.DEK_BYTES)
    }

    @Test
    fun `PM-SEC-010 a KMS that fails while an entrance is registered leaves neither the entrance nor a key`() {
        val id = UUID.randomUUID()
        doThrow(KmsUnavailable("the KMS does not answer")).whenever(kms).createKey(id)
        try {
            assertThrows<KmsUnavailable> { EntranceScope.within(EntranceScope.of(id)) { registry.registerEntrance(RegisterEntrance("ул. Тиха 1", "А", "GA"), id) } }
        } finally { reset(kms) }
        assertThat(versions(id)).isZero()
        assertThat(sql { c -> c.createStatement().use { s -> s.executeQuery("SELECT count(*) FROM registry.entrance WHERE id = '$id'").use { it.next(); it.getInt(1) } } }).isZero()
    }

    @Test
    fun `PM-SEC-010 a key row copied whole to another entrance does not give it the first one's DEK`() {
        val a = UUID.randomUUID()
        EntranceScope.within(EntranceScope.of(a)) { registry.registerEntrance(RegisterEntrance("ул. Първа 1", "А", "GA"), a) }
        val b = keyless()
        sql { c -> c.createStatement().use { it.execute("INSERT INTO app.entrance_key SELECT '$b', key_version, kms_key_id, wrapped_dek, algorithm, created_at, software_version FROM app.entrance_key WHERE entrance_id = '$a'") } }
        try {
            assertThrows<javax.crypto.AEADBadTagException> { EntranceScope.within(EntranceScope.of(b)) { keyring.dek(b) } }
            val cause = generateSequence(start()) { it.cause }.last()
            assertThat(cause).isInstanceOf(KeysNotInPlace::class.java).hasMessageContaining("the wrapped DEK does not unwrap for entrance(s) [$b v1")
            assertThat(EntranceScope.within(EntranceScope.of(a)) { keyring.dek(a) }).hasSize(Keyring.DEK_BYTES)
        } finally {   // the forged row goes, by the owner switching the guard off for that alone, so the other tests start
            sql { c -> c.createStatement().use { it.execute("ALTER TABLE app.entrance_key DISABLE TRIGGER entrance_key_kept; DELETE FROM app.entrance_key WHERE entrance_id = '$b'; ALTER TABLE app.entrance_key ENABLE TRIGGER entrance_key_kept") } }
            EntranceScope.within(system("test")) { keyring.provision(b) }
        }
    }

    @Test
    fun `PM-SEC-010 the one-off command provisions what has no key, once, checks, and stops`() {
        val id = keyless()
        val stopped = mutableListOf<Int>()
        // a context of its own to stop: SpringApplication.exit would close this class's
        val command = KeyStartCheck(kms, keyring, registry, org.mockito.kotlin.mock<ApplicationContext>(), "1").also { it.exit = { code -> stopped += code } }
        command.afterSingletonsInstantiated()
        command.afterSingletonsInstantiated()   // a second run finds nothing to do
        command.run(DefaultApplicationArguments())
        assertThat(versions(id)).isEqualTo(1)
        assertThat(stopped).containsExactly(0)
        assertThat(start()).isNull()
    }

    @Test
    fun `PM-SEC-010 provisioning twice creates no second key`() {
        val id = keyless()
        EntranceScope.within(system("test")) {
            assertThat(keyring.provisionAll(listOf(id))).containsExactly(id)
            val first = keyring.all().getValue(id).first().kmsKeyId
            assertThat(keyring.provisionAll(listOf(id))).isEmpty()
            keyring.provision(id)
            assertThat(keyring.all().getValue(id).first().kmsKeyId).isEqualTo(first)
        }
        assertThat(versions(id)).isEqualTo(1)
        // … and the KMS holds one KEK for it: the second call asked for none (the local KMS's file, made by the test task)
        val keks = java.io.File(System.getProperty("domuvai.kms.local-file")).readLines().count { it.startsWith("local:entrance:$id:") }
        assertThat(keks).isEqualTo(1)
    }

    @Test
    fun `PM-SEC-010 the keyring refuses UPDATE and DELETE`() {
        val id = UUID.randomUUID()
        EntranceScope.within(EntranceScope.of(id)) { registry.registerEntrance(RegisterEntrance("ул. Пазена 1", "А", "GA"), id) }
        val changes = listOf(
            "UPDATE app.entrance_key SET kms_key_id = 'other' WHERE entrance_id = '$id'",
            "DELETE FROM app.entrance_key WHERE entrance_id = '$id'",
            "TRUNCATE app.entrance_key",
        )
        changes.forEach { change ->   // as the login, which owns the table: the trigger refuses
            val refused = assertThrows<SQLException> { sql { c -> c.createStatement().use { it.execute(change) } } }
            assertThat(refused.message).contains("app.entrance_key is append-only")
        }
        changes.forEach { change ->   // as the scoped role every request runs as: not even granted
            val refused = assertThrows<SQLException> {
                sql { c -> c.createStatement().use { it.execute("SET ROLE domuvai_scoped; SET app.entrances = '$id'; $change") } }
            }
            assertThat(refused.message).contains("permission denied")
        }
        // a DEK in the clear does not fit the column: a wrapped one is longer than the key
        val clear = assertThrows<SQLException> {
            sql { c -> c.createStatement().use { it.execute("INSERT INTO app.entrance_key VALUES ('$id', 2, 'k', '\\x${"00".repeat(32)}', 'AES-256-GCM', now(), 'e')") } }
        }
        assertThat(clear.message).contains("entrance_key_wrapped_dek_check")
        assertThat(versions(id)).isEqualTo(1)
    }

    @Test
    fun `PM-SEC-010 a start with an entrance that holds no key is refused and names it`() {
        val id = keyless()
        val cause = generateSequence(start()) { it.cause }.last()
        assertThat(cause).isInstanceOf(KeysNotInPlace::class.java).hasMessageContaining("no keyring row for entrance(s) [$id]")
        EntranceScope.within(system("test")) { keyring.provisionAll(listOf(id)) }
        assertThat(start()).isNull()
    }
}
