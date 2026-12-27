package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.sql.DriverManager
import java.util.UUID

/**
 * The name a fund account is held in, sealed under its entrance's key (PM-SEC-010, ADR-017 §2.3), read from the raw row
 * by a connection outside the application, as an operator or a stolen backup would see it. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class FundHolderSealingIT {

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
    @Autowired lateinit var service: FundAccountService
    @Autowired lateinit var sealing: FundHolderToSeal

    private class Raw(val name: String?, val sealed: ByteArray?)

    private fun <T> sql(query: String, vararg args: Any?, read: (java.sql.ResultSet) -> T): List<T> =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { c ->
            c.prepareStatement(query).use { s ->
                args.forEachIndexed { i, v -> s.setObject(i + 1, v) }
                if (!query.trimStart().startsWith("SELECT")) { s.executeUpdate(); emptyList() }
                else s.executeQuery().use { rs -> generateSequence { if (rs.next()) read(rs) else null }.toList() }
            }
        }

    private fun raw(account: UUID): Raw = sql("SELECT holder_name, holder_name_sealed FROM money.fund_account WHERE id = ?", account) {
        Raw(it.getString(1), it.getBytes(2))
    }.single()

    private fun <T> scoped(entrance: UUID, work: () -> T): T = EntranceScope.within(EntranceScope.of(entrance), work)

    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Шипка ${UUID.randomUUID()}", "А", "GA")).entranceId

    private fun iban() = "BG80BNBG" + "%014d".format(System.nanoTime() % 100_000_000_000_000)

    private fun registered(entrance: UUID, name: String): UUID =
        scoped(entrance) { service.register(entrance, RegisterFundAccount(iban(), "REPAIR_RENEWAL", name, "ASSOCIATION")).fundAccountId }

    /** An account written straight into the table as before the cipher: its holder in plaintext. */
    private fun legacy(entrance: UUID, name: String): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO money.fund_account (id, entrance_id, iban, purpose, holder_name, holder_kind) VALUES (?, ?, ?, 'OPERATING', ?, 'MANAGER')",
            it, entrance, iban(), name,
        ) {}
    }

    @Test
    fun `PM-SEC-010 a new holder name is stored sealed, never in plaintext`() {
        val entrance = entrance()
        val account = registered(entrance, "Мария Иванова")
        val row = raw(account)
        assertThat(row.name).isNull()
        assertThat(String(row.sealed!!, Charsets.ISO_8859_1) + String(row.sealed, Charsets.UTF_8)).doesNotContain("Мария", "Иванова")
        assertThat(scoped(entrance) { service.list(entrance) }.single().holderName).isEqualTo("Мария Иванова")
        // a plaintext name beside a sealed one, or none at all, is refused by the table itself
        val both = runCatching { sql("UPDATE money.fund_account SET holder_name = 'x' WHERE id = ?", account) {} }.exceptionOrNull()
        assertThat(both).hasMessageContaining("fund_account_holder_name_one_way")
        val neither = runCatching { sql("UPDATE money.fund_account SET holder_name_sealed = NULL WHERE id = ?", account) {} }.exceptionOrNull()
        assertThat(neither).hasMessageContaining("fund_account_holder_name_one_way")
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val entrance = entrance()
        val old = legacy(entrance, "Иван Петров")
        val fresh = registered(entrance, "Етажна собственост")
        val before = raw(fresh).sealed!!.toList()
        assertThat(scoped(entrance) { service.list(entrance) }.map { it.holderName })
            .containsExactlyInAnyOrder("Иван Петров", "Етажна собственост")   // a row not yet sealed reads as it stands
        val system = EntranceScope.System("FundHolderSealingIT: the one-off sealing of holders")

        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isEqualTo(1)
        assertThat(raw(old).name).isNull()
        assertThat(scoped(entrance) { service.list(entrance) }.map { it.holderName })
            .containsExactlyInAnyOrder("Иван Петров", "Етажна собственост")
        assertThat(raw(fresh).sealed!!.toList()).isEqualTo(before)   // an account sealed when written is not sealed again

        val once = listOf(old, fresh).map { raw(it).sealed!!.toList() }
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        assertThat(listOf(old, fresh).map { raw(it).sealed!!.toList() }).isEqualTo(once)
    }
}
