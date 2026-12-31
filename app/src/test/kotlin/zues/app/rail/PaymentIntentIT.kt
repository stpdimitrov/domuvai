package zues.app.rail

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.money.FundAccountService
import zues.app.money.RegisterFundAccount
import zues.app.policy.Login
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * The rail against real PostgreSQL: an intent is stored once, append-only, under its entrance's row-level security, with its
 * basis; the agent's role holds nothing in the schema. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class PaymentIntentIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=registry,money,rail,app,public" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }

        private val ibanSeq = AtomicLong(0)
        private fun freshIban(): String = "BG80BNBG" + "%014d".format(ibanSeq.incrementAndGet())
    }

    private val payer = Login("https://id.example.test", "owner-1")

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var funds: FundAccountService
    @Autowired lateinit var intents: PaymentIntents
    @Autowired lateinit var provider: RailProvider

    private fun entrance(): UUID {
        val response = mvc.perform(
            post("/api/registry/entrances").contentType(MediaType.APPLICATION_JSON)
                .content("""{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(json.readTree(response).get("entranceId").asText())
    }

    private fun unit(entranceId: UUID): UUID = UUID.randomUUID().also {
        // a designation of its own: an entrance's designations are unique (registry.unit), and a test may add several units
        jdbc.update("INSERT INTO registry.unit (id, entrance_id, designation, unit_type, ideal_parts_pct) VALUES (?, ?, ?, 'APARTMENT', 0)", it, entranceId, "ап. $it")
    }

    private fun withFund(entranceId: UUID, iban: String = freshIban()) = entranceId.also {
        funds.register(it, RegisterFundAccount(iban, "REPAIR_RENEWAL", "Сдружение на собствениците", "ASSOCIATION"))
    }

    private fun <T> as_(entranceId: UUID, work: () -> T): T = EntranceScope.within(EntranceScope.of(entranceId), work)

    @Test
    fun `PM-FUND-004 an intent is stored with its destination's last four, its basis and versions, and handed to the sandbox`() {
        val iban = freshIban()
        val a = withFund(entrance(), iban)
        val u = unit(a)
        val done = as_(a) { intents.initiate(a, u, 4250, UUID.randomUUID().toString(), payer).intent }
        assertThat(done.destinationIbanLast4).isEqualTo(iban.takeLast(4))
        assertThat(provider.name).isEqualTo("sandbox")
        assertThat((provider as SandboxRailProvider).initiated).contains(done.intentId)
        val row = jdbc.queryForMap("SELECT * FROM rail.payment_intent WHERE id = ?", done.intentId)
        assertThat(row["amount_minor"]).isEqualTo(4250L)
        assertThat(row["provider"]).isEqualTo("sandbox")
        assertThat(PaymentIntents.sha256(row["basis"].toString())).isEqualTo(row["basis_hash"]).isEqualTo(done.basisHash)
        assertThat(row["law_version"].toString()).isNotBlank()
        assertThat(row["engine_version"].toString()).isNotBlank()
        assertThat(row.values.map { it.toString() }).noneMatch { it.contains(iban) }
    }

    @Test
    fun `PM-SEC-001 the login that initiated is kept, and a retry under the same key initiates nothing more`() {
        val a = withFund(entrance())
        val u = unit(a)
        val first = as_(a) { intents.initiate(a, u, 900, "key-1", payer) }.also { assertThat(it.created).isTrue() }.intent
        val again = as_(a) { intents.initiate(a, u, 900, "key-1", payer) }
        assertThat(again.created).isFalse()
        assertThat(again.intent.intentId).isEqualTo(first.intentId)
        // another person of the unit under the same key is never handed this one's intent
        assertThatThrownBy { as_(a) { intents.initiate(a, u, 900, "key-1", Login(payer.issuer, "someone-else")) } }.isInstanceOf(IdempotencyKeyReused::class.java)
        assertThat((provider as SandboxRailProvider).initiated.count { it == first.intentId }).isEqualTo(1)
        assertThatThrownBy { as_(a) { intents.initiate(a, u, 901, "key-1", payer) } }.isInstanceOf(IdempotencyKeyReused::class.java)
        val row = jdbc.queryForMap("SELECT initiated_by_issuer, initiated_by_subject, idempotency_key FROM rail.payment_intent WHERE id = ?", first.intentId)
        assertThat(row).containsEntry("initiated_by_issuer", payer.issuer).containsEntry("initiated_by_subject", payer.subject).containsEntry("idempotency_key", "key-1")
    }

    @Test
    fun `PM-FUND-004 an entrance with no fund account recorded is refused and nothing is stored`() {
        val a = entrance()
        val u = unit(a)
        assertThatThrownBy { as_(a) { intents.initiate(a, u, 100, UUID.randomUUID().toString(), payer) } }.isInstanceOf(IntentRefused::class.java)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM rail.payment_intent WHERE entrance_id = ?", Long::class.java, a)).isZero()
    }

    @Test
    fun `PM-PMC-008 a unit of another entrance cannot pay into this one's fund, and no row can be written outside the scope`() {
        val a = withFund(entrance())
        val b = withFund(entrance())
        val unitOfB = unit(b)
        assertThatThrownBy { as_(a) { intents.initiate(a, unitOfB, 100, UUID.randomUUID().toString(), payer) } }.isInstanceOf(IntentRefused::class.java)
        // the backstop: scoped to A, a row of B is refused by row-level security
        val done = as_(b) { intents.initiate(b, unitOfB, 100, UUID.randomUUID().toString(), payer).intent }
        assertThatThrownBy {
            as_(a) {
                jdbc.update(
                    """INSERT INTO rail.payment_intent (id, entrance_id, unit_id, amount_minor, currency, fund_account_id, destination_iban_last4,
                         provider, initiated_at, basis, basis_hash, law_version, engine_version, initiated_by_issuer, initiated_by_subject, idempotency_key)
                       SELECT gen_random_uuid(), entrance_id, unit_id, amount_minor, currency, fund_account_id, destination_iban_last4,
                         provider, initiated_at, basis, basis_hash, law_version, engine_version, initiated_by_issuer, initiated_by_subject, gen_random_uuid()::text FROM rail.payment_intent WHERE id = ?""",
                    done.intentId,
                ).also { check(it == 1) { "row-level security hid the row, so nothing was copied" } }
            }
        }.isNotNull()
        assertThat(as_(a) { jdbc.queryForObject("SELECT count(*) FROM rail.payment_intent WHERE id = ?", Long::class.java, done.intentId) }).isZero()
    }

    @Test
    fun `PM-SEC-004 an intent is kept as written - no update, no delete`() {
        val a = withFund(entrance())
        val done = as_(a) { intents.initiate(a, unit(a), 100, UUID.randomUUID().toString(), payer).intent }
        assertThatThrownBy { jdbc.update("UPDATE rail.payment_intent SET amount_minor = 1 WHERE id = ?", done.intentId) }.hasMessageContaining("none is changed")
        assertThatThrownBy { jdbc.update("DELETE FROM rail.payment_intent WHERE id = ?", done.intentId) }.hasMessageContaining("none is changed")
        assertThat(jdbc.queryForObject("SELECT has_table_privilege('domuvai_scoped', 'rail.payment_intent', 'UPDATE')", Boolean::class.java)).isFalse()
    }

    @Test
    fun `PM-FEE-016 the amount is stored as integer cents and a non-positive one is refused by the table too`() {
        val a = withFund(entrance())
        val u = unit(a)
        val done = as_(a) { intents.initiate(a, u, 100, UUID.randomUUID().toString(), payer).intent }
        assertThatThrownBy {
            as_(a) {
                jdbc.update(
                    """INSERT INTO rail.payment_intent (id, entrance_id, unit_id, amount_minor, currency, fund_account_id, destination_iban_last4,
                         provider, initiated_at, basis, basis_hash, law_version, engine_version, initiated_by_issuer, initiated_by_subject, idempotency_key)
                       SELECT gen_random_uuid(), entrance_id, unit_id, 0, currency, fund_account_id, destination_iban_last4,
                         provider, initiated_at, basis, basis_hash, law_version, engine_version, initiated_by_issuer, initiated_by_subject, gen_random_uuid()::text FROM rail.payment_intent WHERE id = ?""",
                    done.intentId,
                )
            }
        }.hasMessageContaining("payment_intent_amount_minor_check")
        listOf(0L, -1L).forEach { amount ->
            assertThatThrownBy { as_(a) { intents.initiate(a, u, amount, UUID.randomUUID().toString(), payer) } }.describedAs("$amount")
                .isInstanceOf(IntentRefused::class.java).hasMessageContaining("PM-FEE-016")
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM rail.payment_intent WHERE entrance_id = ? AND amount_minor <= 0", Long::class.java, a)).isZero()
        assertThat(jdbc.queryForObject("SELECT data_type FROM information_schema.columns WHERE table_schema = 'rail' AND column_name = 'amount_minor'", String::class.java))
            .isEqualTo("bigint")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema = 'rail' AND data_type IN ('real', 'double precision', 'numeric')", Long::class.java)).isZero()
    }

    @Test
    fun `PM-AI-008 the agent's role holds no credential on the rail`() {
        assertThat(jdbc.queryForObject("SELECT has_schema_privilege('domuvai_agent', 'rail', 'USAGE')", Boolean::class.java)).isFalse()
        listOf("INSERT", "UPDATE", "DELETE", "SELECT").forEach {
            assertThat(jdbc.queryForObject("SELECT has_table_privilege('domuvai_agent', 'rail.payment_intent', ?)", Boolean::class.java, it)).describedAs(it).isFalse()
        }
    }
}
