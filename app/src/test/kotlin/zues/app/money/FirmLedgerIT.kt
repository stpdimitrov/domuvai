package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.RequestPostProcessor
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

private const val FIRM_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * The firm's own ledger on a real Postgres (Rule: PM-PMC-009): two ledgers — the firm's journal, never an entrance's —
 * and two document series — the firm's gapless invoice numbers, its own. The firm's rows are never an entrance's to
 * read (PM-PMC-007). Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$FIRM_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-firm", "domuvai.deployment.mode=PROFESSIONAL"])
@AutoConfigureMockMvc
class FirmLedgerIT {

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

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var clock: Clock

    private fun admin() = jwt().jwt { it.subject("operator-firm").issuer(FIRM_REALM_IT) }
    private fun stranger() = jwt().jwt { it.subject("not-an-operator").issuer(FIRM_REALM_IT) }
    private fun <T> system(work: () -> T): T = EntranceScope.within(EntranceScope.System("test: the record"), work)

    /** An entrance, and the firm whose mandate there runs from a year ago to a year ahead. */
    private fun managed(firm: UUID? = null): Pair<UUID, UUID> = system {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Портфейл 2')", it) }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
        val theFirm = firm ?: UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, 'Управител ООД')", it, entrance) }
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, delegation_decision_id) VALUES (?, ?, 'PMC', ?, ?, ?, 'Протокол № 1', 'decision')",
            UUID.randomUUID(), entrance, theFirm, today.minusYears(1), today.plusYears(1),
        )
        entrance to theFirm
    }

    private fun issue(firm: UUID, entrance: UUID, amount: Long, key: String = UUID.randomUUID().toString(), as_: RequestPostProcessor = admin()) = mvc.perform(
        post("/api/money/firms/$firm/invoices").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
            .content("""{"entranceId":"$entrance","billedTo":"CONDOMINIUM","period":"2026-11","description":"Управление за ноември","amountMinor":$amount}""").with(as_),
    )

    private fun count(sql: String, vararg args: Any) = system { jdbc.queryForObject(sql, Long::class.java, *args)!! }

    @Test
    fun `PM-PMC-009 two ledgers, two document series - the firm's invoices number gaplessly in its own series and post only to its own journal`() {
        val (a, firm) = managed()
        val (b, _) = managed(firm)
        val entrancePostings = count("SELECT count(*) FROM money.posting WHERE entrance_id IN (?, ?)", a, b)

        issue(firm, a, 12_000).andExpect(status().isCreated).andExpect(jsonPath("$.number").value(1)).andExpect(jsonPath("$.vat").doesNotExist())
        val key = UUID.randomUUID().toString()
        issue(firm, b, 8_000, key).andExpect(status().isCreated).andExpect(jsonPath("$.number").value(2))
        issue(firm, b, 8_000, key).andExpect(status().isCreated).andExpect(jsonPath("$.number").value(2))   // a retry takes no new number
        issue(firm, b, 9_000, key).andExpect(status().isConflict)

        mvc.perform(get("/api/money/firms/$firm/invoices").with(admin())).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].number").value(1)).andExpect(jsonPath("$[1].number").value(2))

        // The firm's ledger: one balanced journal per invoice, debit its receivable, credit its revenue — and not a leg in an entrance's journal
        assertThat(count("SELECT count(*) FROM money.posting WHERE entrance_id IN (?, ?)", a, b)).isEqualTo(entrancePostings)
        assertThat(count("SELECT COALESCE(sum(amount_minor), 0) FROM money.firm_posting WHERE firm_party_id = ?", firm)).isZero()
        assertThat(count("SELECT COALESCE(sum(amount_minor), 0) FROM money.firm_posting WHERE firm_party_id = ? AND account = 'FIRM_MANAGEMENT_FEE_REVENUE'", firm)).isEqualTo(-20_000)
        val stored = system { jdbc.queryForMap("SELECT basis_hash, law_version, engine_version, by_subject FROM money.firm_invoice WHERE firm_party_id = ? AND seq = 1", firm) }
        assertThat(stored["basis_hash"] as String).matches("[0-9a-f]{64}")
        assertThat(stored["by_subject"]).isEqualTo("operator-firm")

        // A gap, a renumbering or a removal is refused by the table itself
        assertThatThrownBy {
            system { jdbc.update("INSERT INTO money.firm_invoice SELECT (jsonb_populate_record(NULL::money.firm_invoice, to_jsonb(i) || jsonb_build_object('id', gen_random_uuid(), 'seq', 4, 'idempotency_key', 'gap'))).* FROM money.firm_invoice i WHERE firm_party_id = ? AND seq = 1", firm) }
        }.hasMessageContaining("gapless")
        assertThat(system { jdbc.update("UPDATE money.firm_invoice SET seq = 9 WHERE firm_party_id = ?", firm) }).isZero()
        assertThat(system { jdbc.update("DELETE FROM money.firm_invoice WHERE firm_party_id = ?", firm) }).isZero()
    }

    @Test
    fun `PM-PMC-009 the firm invoices only an entrance it manages, and only the administrator keeps its ledger`() {
        val (_, firm) = managed()
        val (other, _) = managed()
        issue(firm, other, 5_000).andExpect(status().isConflict)
        issue(firm, other, 5_000, as_ = stranger()).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-PMC-009"))
        mvc.perform(get("/api/money/firms/$firm/invoices").with(stranger())).andExpect(status().isForbidden)
        assertThat(count("SELECT count(*) FROM money.firm_invoice WHERE firm_party_id = ?", firm)).isZero()
    }

    @Test
    fun `PM-PMC-007 the firm's ledger is never an entrance's - an entrance scope reads none of it, even the entrance it bills`() {
        val (a, firm) = managed()
        issue(firm, a, 3_000).andExpect(status().isCreated)
        for (table in listOf("money.firm_invoice", "money.firm_posting")) {
            assertThatThrownBy { EntranceScope.within(EntranceScope.of(a)) { jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java) } }
                .describedAs(table).rootCause().hasMessageContaining("permission denied")
            val forced = jdbc.queryForObject("SELECT relrowsecurity AND relforcerowsecurity FROM pg_class WHERE oid = ?::regclass", Boolean::class.java, table)
            assertThat(forced).describedAs(table).isTrue()
        }
        // Even granted, the forced policy admits only a SYSTEM scope: a grant appearing later still shows an entrance nothing
        system { jdbc.execute("GRANT SELECT ON money.firm_invoice TO domuvai_scoped") }
        try {
            assertThat(EntranceScope.within(EntranceScope.of(a)) { jdbc.queryForObject("SELECT count(*) FROM money.firm_invoice", Long::class.java) }).isZero()
        } finally {
            system { jdbc.execute("REVOKE SELECT ON money.firm_invoice FROM domuvai_scoped") }
        }
    }
}
