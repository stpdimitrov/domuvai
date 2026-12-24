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
import zues.app.registry.AssignTitle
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
 * Access requests against real PostgreSQL (MNT-07): the manager asks a unit's owner for access for a work order, records a
 * refusal with its reason and escalates it; an unanswered request past its due day is escalated too; the controller reads,
 * anyone else is refused; nothing changed; another entrance's scope reads none of it. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class AccessRequestsIT {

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
    @Autowired lateinit var documents: Documents
    @MockitoBean lateinit var decisions: GaDecisions

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private inner class Entrance(val id: UUID, val manager: String, val controller: String, val owner: String, val ownerParty: UUID, val flat: UUID, val empty: UUID, val order: String)

    private fun entrance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
        fun office(body: String, name: String): String {
            val party = ownership.registerParty(RegisterParty(entrance, name))
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
            return "login-${UUID.randomUUID()}".also { logins.tie(realm, it, party) }
        }
        val (flat, empty) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "60.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "40.0000")))
        val ownerParty = ownership.registerParty(RegisterParty(entrance, "Иван Петров"))
        ownership.assignTitle(entrance, flat, AssignTitle(ownerParty, "OWN", validFrom = "2020-01-01"))
        val owner = "login-${UUID.randomUUID()}".also { logins.tie(realm, it, ownerParty) }
        val manager = office("BM", "Мария Иванова")
        val order = mvc.perform(post("/api/maintenance/entrances/$entrance/work-orders").with(signed(manager)).contentType(MediaType.APPLICATION_JSON).content("""{"description":"Подмяна на щрангове","workClass":"LUXURY"}"""))
            .andExpect(status().isOk).andReturn().response.contentAsString.substringAfter("\"workOrderId\":\"").substringBefore('"')
        return Entrance(entrance, manager, office("CTL", "Петър Колев"), owner, ownerParty, flat, empty, order)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun json(login: String, path: String, body: String) =
        mvc.perform(post(path).with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun ask(e: Entrance, unit: UUID, noticed: LocalDate, due: LocalDate?) = json(
        e.manager, "/api/maintenance/entrances/${e.id}/access-requests",
        """{"workOrderId":"${e.order}","unitId":"$unit","purpose":"INSTALLATION","noticeGivenOn":"$noticed"${due?.let { ",\"answerDueOn\":\"$it\"" } ?: ""},"accessOn":"${today.plusDays(10)}"}""",
    )

    private fun id(body: String) = body.substringAfter("\"requestId\":\"").substringBefore('"')

    @Test
    fun `PM-MNT-004 access request workflow with notice period, refusal reason and escalation`() {
        val e = entrance()
        val base = "/api/maintenance/entrances/${e.id}/access-requests"
        // no notice period is held: without the stated due day the request is refused; a unit with no owner has none to ask
        ask(e, e.flat, today.minusDays(3), null).andExpect(status().isBadRequest)
        ask(e, e.empty, today.minusDays(3), today.plusDays(4)).andExpect(status().isBadRequest)
        json(e.controller, base, """{"workOrderId":"${e.order}","unitId":"${e.flat}","purpose":"SURVEY","noticeGivenOn":"$today","answerDueOn":"$today","accessOn":"$today"}""").andExpect(status().isForbidden)
        val refused = id(
            ask(e, e.flat, today.minusDays(3), today.plusDays(4)).andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("AWAITING_ANSWER")).andExpect(jsonPath("$.owners[0]").value(e.ownerParty.toString()))
                .andExpect(jsonPath("$.noticePeriodDays").doesNotExist()).andReturn().response.contentAsString,
        )
        json(e.manager, "$base/$refused/escalation", """{"note":"към общото събрание"}""").andExpect(status().isBadRequest)
        json(e.manager, "$base/$refused/answer", """{"answer":"REFUSED","answeredOn":"$today"}""").andExpect(status().isBadRequest)
        json(e.manager, "$base/$refused/answer", """{"answer":"REFUSED","refusalReason":"няма да съм в страната","answeredOn":"$today"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("REFUSED")).andExpect(jsonPath("$.answer.refusalReason").value("няма да съм в страната"))
        json(e.manager, "$base/$refused/answer", """{"answer":"GRANTED","answeredOn":"$today"}""").andExpect(status().isBadRequest)
        json(e.manager, "$base/$refused/escalation", """{"note":"към общото събрание"}""").andExpect(status().isOk).andExpect(jsonPath("$.status").value("ESCALATED"))
        json(e.manager, "$base/$refused/escalation", """{"note":"отново"}""").andExpect(status().isBadRequest)
        // unanswered past its due day: for escalation
        val silent = id(ask(e, e.flat, today.minusDays(9), today.minusDays(2)).andExpect(status().isOk).andExpect(jsonPath("$.status").value("UNANSWERED")).andReturn().response.contentAsString)
        json(e.manager, "$base/$silent/escalation", """{"note":"покана по чл. 6"}""").andExpect(status().isOk).andExpect(jsonPath("$.escalation.escalatedOn").value(today.toString()))
        mvc.perform(get(base).with(signed(e.controller))).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))
        mvc.perform(get(base).with(signed(e.owner))).andExpect(status().isForbidden)
        EntranceScope.within(EntranceScope.System("test: requests are kept")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.access_answer SET answer = 'GRANTED' WHERE request_id = ?::uuid", refused) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.access_request WHERE id = ?::uuid", silent) }.hasMessageContaining("append-only")
        }
        val other = entrance()
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, e.id) }!!
        }
        for (table in listOf("access_request", "access_answer", "access_escalation")) {
            assertThat(seen(EntranceScope.of(e.id), table)).isPositive()
            assertThat(seen(EntranceScope.of(other.id), table)).isZero()
            assertThat(seen(EntranceScope.None, table)).isZero()
        }
    }

    @Test
    fun `PM-MNT-004 a refusal of works the assembly approved goes to the mayor - a record signed by two owners, then the request, the order due a month on`() {
        val e = entrance()
        val base = "/api/maintenance/entrances/${e.id}/access-requests"
        val (first, second) = listOf("Анна Тодорова", "Георги Николов").map { ownership.registerParty(RegisterParty(e.id, it)) }
        for (party in listOf(first, second)) ownership.assignTitle(e.id, e.empty, AssignTitle(party, "OWN", validFrom = "2020-01-01"))
        fun document(text: String) = documents.store(StoreDocument(e.id, "entrance:${e.id}", "CERTIFICATE", "application/pdf", text.toByteArray(), e.ownerParty)).id
        val (record, order) = document("протокол за отказ") to document("заповед на кмета")
        fun refusal(): String {
            val id = id(ask(e, e.flat, today.minusDays(3), today.plusDays(4)).andExpect(status().isOk).andReturn().response.contentAsString)
            json(e.manager, "$base/$id/answer", """{"answer":"REFUSED","refusalReason":"не","answeredOn":"$today"}""").andExpect(status().isOk)
            return id
        }
        fun mayor(id: String, signers: List<UUID>) = json(
            e.manager, "$base/$id/mayor-request",
            """{"refusalRecordDocumentId":"$record","refusalRecordedOn":"$today","signingOwners":[${signers.joinToString { "\"$it\"" }}],"requestedOn":"$today"}""",
        )
        // the order of the first request's works is not approved: nothing goes to the mayor
        val unapproved = refusal()
        mayor(unapproved, listOf(first, second)).andExpect(status().isBadRequest)
        whenever(decisions.passed(e.id, "GA-yes")).thenReturn(true)
        whenever(decisions.itemType(e.id, "GA-yes")).thenReturn("GENERAL")
        val works = json(e.manager, "/api/maintenance/entrances/${e.id}/work-orders", """{"description":"Ремонт на покрива","workClass":"NECESSARY"}""")
            .andReturn().response.contentAsString.substringAfter("\"workOrderId\":\"").substringBefore('"')
        json(e.manager, "/api/maintenance/entrances/${e.id}/work-orders/$works/assembly-decision", """{"decisionId":"GA-yes"}""").andExpect(jsonPath("$.status").value("APPROVED"))
        val asked = id(
            json(e.manager, base, """{"workOrderId":"$works","unitId":"${e.flat}","purpose":"CONSTRUCTION","noticeGivenOn":"$today","answerDueOn":"$today","accessOn":"${today.plusDays(5)}"}""")
                .andExpect(status().isOk).andReturn().response.contentAsString,
        )
        mayor(asked, listOf(first, second)).andExpect(status().isBadRequest)   // not refused yet
        json(e.manager, "$base/$asked/answer", """{"answer":"REFUSED","refusalReason":"не","answeredOn":"$today"}""").andExpect(status().isOk)
        // two owners other than the unit's sign: one is too few, the refusing owner is not one of them
        mayor(asked, listOf(first)).andExpect(status().isBadRequest)
        mayor(asked, listOf(first, e.ownerParty)).andExpect(status().isBadRequest)
        mayor(asked, listOf(first, second)).andExpect(status().isOk).andExpect(jsonPath("$.status").value("MAYOR_ORDER_DUE"))
            .andExpect(jsonPath("$.mayorRequest.orderDueOn").value(mayorOrderDue(today).toString()))
        mayor(asked, listOf(first, second)).andExpect(status().isBadRequest)   // once
        json(e.manager, "$base/$asked/mayor-order", """{"orderedOn":"$today"}""").andExpect(status().isBadRequest)
        json(e.manager, "$base/$asked/mayor-order", """{"orderedOn":"$today","documentId":"$order"}""").andExpect(status().isOk).andExpect(jsonPath("$.status").value("MAYOR_ORDERED"))
        json(e.manager, "$base/$unapproved/mayor-order", """{"orderedOn":"$today","documentId":"$order"}""").andExpect(status().isBadRequest)
        // a request past its due month, recorded so: overdue
        val late = refusal()
        EntranceScope.within(EntranceScope.System("test: a request to the mayor two months ago")) {
            jdbc.update(
                "INSERT INTO maintenance.access_mayor_request (request_id, entrance_id, refusal_record_document_id, refusal_recorded_on, signing_owners, requested_on, order_due_on, recorded_at) VALUES (?::uuid, ?, ?, ?, ARRAY[?, ?]::uuid[], ?, ?, now())",
                late, e.id, record, today.minusDays(40), first, second, today.minusDays(40), today.minusDays(10),
            )
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.access_mayor_order WHERE request_id = ?::uuid", asked) }.hasMessageContaining("append-only")
        }
        mvc.perform(get(base).with(signed(e.controller))).andExpect(status().isOk)
            .andExpect(jsonPath("$[?(@.requestId == '$late')].status").value("MAYOR_ORDER_OVERDUE"))
            .andExpect(jsonPath("$[?(@.requestId == '$late')].mayorRequest.signingOwners[1]").value(second.toString()))
        val other = entrance()
        for (table in listOf("access_mayor_request", "access_mayor_order")) {
            val seen = EntranceScope.within(EntranceScope.of(other.id)) { transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, e.id) }!! }
            assertThat(seen).isZero()
        }
    }
}
