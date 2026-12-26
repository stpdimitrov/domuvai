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
import zues.app.evidence.Documents
import zues.app.evidence.StoreDocument
import zues.app.identity_org.Logins
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Tendering against real PostgreSQL (MNT-10): the manager sets the entrance's own threshold and number of quotes; an
 * approval above it is refused with too few quotes and recorded once with enough, by a passed assembly decision or the
 * board's minutes; the controller reads the comparison, anyone else is refused; nothing changed; another entrance's
 * scope reads none of it. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class TendersIT {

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
    @Autowired lateinit var documents: Documents
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var transactions: TransactionTemplate
    @MockitoBean lateinit var decisions: GaDecisions

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private inner class Entrance(val id: UUID, val manager: String, val controller: String, val stranger: String, val quote: UUID, val minutes: UUID)

    private fun entrance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 11", "Б", "GA")).entranceId
        fun office(body: String, name: String): Pair<UUID, String> {
            val party = ownership.registerParty(RegisterParty(entrance, name))
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
            return party to "login-${UUID.randomUUID()}".also { logins.tie(realm, it, party) }
        }
        registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val (managerParty, manager) = office("BM", "Мария Иванова")
        val stranger = "login-${UUID.randomUUID()}".also { logins.tie(realm, it, ownership.registerParty(RegisterParty(entrance, "Иван Петров"))) }
        val ref = "entrance:$entrance"
        val quote = documents.store(StoreDocument(entrance, ref, "CERTIFICATE", "application/pdf", "оферта".toByteArray(), managerParty)).id
        val minutes = documents.store(StoreDocument(entrance, ref, "CERTIFICATE", "application/pdf", "протокол на УС".toByteArray(), managerParty)).id
        return Entrance(entrance, manager, office("CTL", "Петър Колев").second, stranger, quote, minutes)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun json(login: String, path: String, body: String) = mvc.perform(post(path).with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun order(e: Entrance): String = json(e.manager, "/api/maintenance/entrances/${e.id}/work-orders", """{"description":"Ремонт на покрива","workClass":"NECESSARY"}""")
        .andExpect(status().isOk).andReturn().response.contentAsString.substringAfter("\"workOrderId\":\"").substringBefore('"')

    private fun quote(e: Entrance, order: String, contractor: String, amount: Long) =
        json(e.manager, "/api/maintenance/entrances/${e.id}/work-orders/$order/tender/quotes", """{"contractor":"$contractor","amountMinor":$amount,"documentId":"${e.quote}"}""")

    @Test
    fun `PM-MNT-013 approval above the threshold requires the configured number of quotes attached`() {
        val e = entrance()
        val base = "/api/maintenance/entrances/${e.id}"
        whenever(decisions.passed(e.id, "GA-roof")).thenReturn(true)
        // no setting in force: no minimum — one quote is approved
        val small = order(e)
        val only = quote(e, small, "Покриви ЕООД", 900_000).andExpect(status().isOk).andExpect(jsonPath("$.quotesShort").value(0))
            .andReturn().response.contentAsString.substringAfter("\"quoteId\":\"").substringBefore('"')
        json(e.manager, "$base/work-orders/$small/tender/approval", """{"body":"GENERAL_ASSEMBLY","decisionRef":"GA-roof","quoteId":"$only"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.approval.settingId").doesNotExist()).andExpect(jsonPath("$.approval.quotesAttached").value(1))
        json(e.manager, "$base/work-orders/$small/tender/approval", """{"body":"GENERAL_ASSEMBLY","decisionRef":"GA-roof","quoteId":"$only"}""").andExpect(status().isConflict)
        quote(e, small, "Късно ООД", 100).andExpect(status().isConflict)

        json(e.controller, "$base/tender-settings", """{"effectiveFrom":"$today","thresholdMinor":500000,"quotesRequired":3}""").andExpect(status().isForbidden)
        json(e.manager, "$base/tender-settings", """{"effectiveFrom":"$today","thresholdMinor":-1,"quotesRequired":3}""").andExpect(status().isBadRequest)
        json(e.manager, "$base/tender-settings", """{"effectiveFrom":"$today","thresholdMinor":500000,"quotesRequired":3}""").andExpect(status().isOk)
        json(e.manager, "$base/tender-settings", """{"effectiveFrom":"${today.plusDays(1)}","thresholdMinor":1,"quotesRequired":9}""").andExpect(status().isOk)

        val roof = order(e)
        quote(e, roof, "", 1).andExpect(status().isBadRequest)
        quote(e, roof, "Покриви ЕООД", 0).andExpect(status().isBadRequest)
        json(e.manager, "$base/work-orders/$roof/tender/quotes", """{"contractor":"Х","amountMinor":5,"documentId":"${UUID.randomUUID()}"}""").andExpect(status().isNotFound)
        quote(e, roof, "Покриви ЕООД", 900_000).andExpect(status().isOk)
        val cheap = quote(e, roof, "Строител АД", 700_000).andExpect(status().isOk)
            .andExpect(jsonPath("$.quotes[0].contractor").value("Строител АД")).andExpect(jsonPath("$.quotesShort").value(1))
            .andExpect(jsonPath("$.setting.quotesRequired").value(3))
            .andReturn().response.contentAsString.substringAfter("\"lowestQuoteId\":\"").substringBefore('"')
        val approve = "$base/work-orders/$roof/tender/approval"
        json(e.manager, approve, """{"body":"GENERAL_ASSEMBLY","decisionRef":"GA-roof","quoteId":"$cheap"}""").andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-MNT-013"))
        quote(e, roof, "Ремонти ООД", 800_000).andExpect(status().isOk).andExpect(jsonPath("$.quotesShort").value(0))
        json(e.manager, approve, """{"body":"GENERAL_ASSEMBLY","decisionRef":"GA-other","quoteId":"$cheap"}""").andExpect(status().isBadRequest)
        json(e.manager, approve, """{"body":"BOARD","decisionRef":"УС 4/2026","decisionDocumentId":"${e.minutes}","quoteId":"$cheap"}""").andExpect(status().isBadRequest)   // necessary works: the assembly's
        json(e.controller, approve, """{"body":"GENERAL_ASSEMBLY","decisionRef":"GA-roof","quoteId":"$cheap"}""").andExpect(status().isForbidden)
        json(e.manager, approve, """{"body":"GENERAL_ASSEMBLY","decisionRef":"GA-roof","quoteId":"$cheap"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.approval.body").value("GENERAL_ASSEMBLY")).andExpect(jsonPath("$.approval.quotesAttached").value(3))
            .andExpect(jsonPath("$.approval.basisHash").value(org.hamcrest.Matchers.matchesPattern("[0-9a-f]{64}")))
        val leak = json(e.manager, "$base/work-orders", """{"description":"Спукана тръба","workClass":"URGENT"}""").andExpect(status().isOk)
            .andReturn().response.contentAsString.substringAfter("\"workOrderId\":\"").substringBefore('"')
        val pipe = quote(e, leak, "ВиК ЕООД", 40_000).andExpect(status().isOk).andReturn().response.contentAsString.substringAfter("\"quoteId\":\"").substringBefore('"')
        json(e.manager, "$base/work-orders/$leak/tender/approval", """{"body":"BOARD","decisionRef":"УС 4/2026","quoteId":"$pipe"}""").andExpect(status().isBadRequest)
        json(e.manager, "$base/work-orders/$leak/tender/approval", """{"body":"BOARD","decisionRef":"УС 4/2026","decisionDocumentId":"${e.minutes}","quoteId":"$pipe"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.approval.body").value("BOARD")).andExpect(jsonPath("$.approval.decisionDocumentId").value(e.minutes.toString()))
        mvc.perform(get("$base/work-orders/$roof/tender").with(signed(e.controller))).andExpect(status().isOk).andExpect(jsonPath("$.quotes.length()").value(3))
            .andExpect(jsonPath("$.approval.quoteId").value(cheap))
        mvc.perform(get("$base/work-orders/$roof/tender").with(signed(e.stranger))).andExpect(status().isForbidden)
        mvc.perform(get("$base/tender-settings").with(signed(e.controller))).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))

        EntranceScope.within(EntranceScope.System("test: tenders are kept")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.work_quote SET amount_minor = 1 WHERE work_order_id = ?::uuid", roof) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.tender_approval WHERE work_order_id = ?::uuid", roof) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("UPDATE maintenance.tender_setting SET quotes_required = 1 WHERE entrance_id = ?", e.id) }.hasMessageContaining("append-only")
        }
        val other = entrance()
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, e.id) }!!
        }
        for (table in listOf("tender_setting", "work_quote", "tender_approval")) {
            assertThat(seen(EntranceScope.of(e.id), table)).isPositive()
            assertThat(seen(EntranceScope.of(other.id), table)).isZero()
            assertThat(seen(EntranceScope.None, table)).isZero()
        }
    }
}
