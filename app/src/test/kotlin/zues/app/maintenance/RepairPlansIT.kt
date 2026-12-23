package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import zues.app.money.BudgetLine
import zues.app.money.Budgets
import zues.app.money.RecordBudget
import zues.app.identity_org.Logins
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The repair plan against real PostgreSQL (MNT-05): adopted and amended by the manager under passed assembly decisions,
 * each version with its basis; read by the controller beside the year's adopted budget; refused to anyone else; nothing
 * changed; another entrance's scope reads none of it. The assembly's port is stubbed. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class RepairPlansIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,intake,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var transactions: TransactionTemplate
    @Autowired lateinit var budgets: Budgets
    @MockitoBean lateinit var decisions: GaDecisions

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private inner class Entrance(val id: UUID, val manager: String, val controller: String, val stranger: String)

    private fun entrance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
        fun office(body: String, name: String): Pair<UUID, String> {
            val party = ownership.registerParty(RegisterParty(entrance, name))
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
            return party to "login-${UUID.randomUUID()}".also { logins.tie(realm, it, party) }
        }
        val manager = office("BM", "Мария Иванова").second
        val stranger = "login-${UUID.randomUUID()}".also { logins.tie(realm, it, ownership.registerParty(RegisterParty(entrance, "Иван Петров"))) }
        return Entrance(entrance, manager, office("CTL", "Петър Колев").second, stranger)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun adopt(e: Entrance, login: String, decisionId: String, adoptedOn: LocalDate = today.minusDays(30), estimate: Long = 2_000_000) = mvc.perform(
        post("/api/maintenance/entrances/${e.id}/repair-plans").with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(
            """{"decisionId":"$decisionId","adoptedOn":"$adoptedOn","fromYear":${today.year},"toYear":${today.year + 2},
               "items":[{"commonPart":"Покрив","works":"REPAIR","worksClass":"NECESSARY","plannedYear":${today.year},"estimateMinor":$estimate},
                        {"commonPart":"Фасада","works":"RECONSTRUCTION","worksClass":"USEFUL","plannedYear":${today.year + 2},"estimateMinor":500000}]}""",
        ),
    )

    @Test
    fun `PM-MNT-015 the GA adopts a multi-year repair plan and amends it, read beside the budget and the fund`() {
        val e = entrance()
        mvc.perform(get("/api/maintenance/entrances/${e.id}/repair-plans").with(signed(e.controller)))
            .andExpect(status().isOk).andExpect(jsonPath("$.inForce").doesNotExist()).andExpect(jsonPath("$.versions.length()").value(0))
        whenever(decisions.passed(e.id, "GA-against")).thenReturn(false)
        adopt(e, e.manager, "GA-against").andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-MNT-015"))
        for (d in listOf("GA-plan", "GA-amend", "GA-budget")) whenever(decisions.passed(e.id, d)).thenReturn(true)
        adopt(e, e.controller, "GA-plan").andExpect(status().isForbidden)
        adopt(e, e.manager, "GA-plan", adoptedOn = today.plusDays(1)).andExpect(status().isBadRequest)
        adopt(e, e.manager, "GA-plan").andExpect(status().isOk).andExpect(jsonPath("$.version").value(1))
        adopt(e, e.manager, "GA-plan").andExpect(status().isConflict)                                  // one decision, one version
        adopt(e, e.manager, "GA-amend", adoptedOn = today.minusDays(31)).andExpect(status().isConflict) // not before what it amends
        adopt(e, e.manager, "GA-amend", adoptedOn = today, estimate = 2_400_000).andExpect(status().isOk).andExpect(jsonPath("$.version").value(2))
        budgets.record(e.id, RecordBudget("GA-budget", today.year, listOf(BudgetLine("MANAGEMENT", 0, 0), BudgetLine("MAINTENANCE", 0, 0), BudgetLine("REPAIR_FUND", 1_200_000, 2_400_000))))
        mvc.perform(get("/api/maintenance/entrances/${e.id}/repair-plans").with(signed(e.controller)))
            .andExpect(status().isOk).andExpect(jsonPath("$.inForce").value(2)).andExpect(jsonPath("$.versions.length()").value(2))
            .andExpect(jsonPath("$.versions[0].items[0].estimateMinor").value(2000000))                 // the plan as first adopted is kept
            .andExpect(jsonPath("$.versions[1].items[1].works").value("RECONSTRUCTION")).andExpect(jsonPath("$.versions[1].items[1].worksClass").value("USEFUL"))
            .andExpect(jsonPath("$.years.length()").value(3))
            .andExpect(jsonPath("$.years[0].planMinor").value(2400000)).andExpect(jsonPath("$.years[0].budgetDecisionId").value("GA-budget"))
            .andExpect(jsonPath("$.years[1].budgetLines").doesNotExist()).andExpect(jsonPath("$.years[0].fundContributionsMinor").doesNotExist())  // no fund account: no projection
        mvc.perform(get("/api/maintenance/entrances/${e.id}/repair-plans").with(signed(e.stranger))).andExpect(status().isForbidden)
        val rows = EntranceScope.within(EntranceScope.System("test: the plan")) {
            jdbc.queryForList("SELECT id, basis, basis_hash, law_version, engine_version FROM maintenance.repair_plan WHERE entrance_id = ? ORDER BY version", e.id)
        }
        assertThat(rows).hasSize(2)
        for (r in rows) {
            assertThat(r["basis"] as String).contains("GA-", "NECESSARY")
            assertThat(r["basis_hash"]).isEqualTo(MessageDigest.getInstance("SHA-256").digest((r["basis"] as String).toByteArray()).joinToString("") { "%02x".format(it) })
            assertThat(r["law_version"]).isEqualTo(CATALOGUE_VERSION)
            assertThat(r["engine_version"]).isEqualTo(ENGINE_VERSION)
        }
        EntranceScope.within(EntranceScope.System("test: a plan is kept")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.repair_plan SET to_year = to_year + 1 WHERE id = ?", rows[0]["id"]) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.repair_plan_item WHERE plan_id = ?", rows[0]["id"]) }.hasMessageContaining("append-only")
        }
        val other = entrance()
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, e.id) }!!
        }
        for (table in listOf("repair_plan", "repair_plan_item")) {
            assertThat(seen(EntranceScope.of(e.id), table)).isPositive()
            assertThat(seen(EntranceScope.of(other.id), table)).isZero()
            assertThat(seen(EntranceScope.None, table)).isZero()
        }
    }
}
