package zues.app

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.builder.SpringApplicationBuilder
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
    @Autowired lateinit var kms: Kms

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
        val row = EntranceScope.within(system("test")) { keyring.latest().getValue(id) }
        assertThat(row.kmsKeyId).startsWith("local:entrance:$id:")
        assertThat(EntranceScope.within(EntranceScope.of(id)) { keyring.dek(id) }).hasSize(Keyring.DEK_BYTES)
        // … and a registration that is refused leaves no key row behind
        val unknown = UUID.randomUUID()
        assertThrows<NoSuchElementException> {
            EntranceScope.within(EntranceScope.of(unknown)) { registry.registerEntrance(RegisterEntrance(null, "Б", "GA", UUID.randomUUID()), unknown) }
        }
        assertThat(versions(unknown)).isZero()
    }

    @Test
    fun `PM-SEC-010 provisioning twice creates no second key`() {
        val id = keyless()
        EntranceScope.within(system("test")) {
            assertThat(keyring.provisionAll(listOf(id))).containsExactly(id)
            val first = keyring.latest().getValue(id).kmsKeyId
            assertThat(keyring.provisionAll(listOf(id))).isEmpty()
            keyring.provision(id)
            assertThat(keyring.latest().getValue(id).kmsKeyId).isEqualTo(first)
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
