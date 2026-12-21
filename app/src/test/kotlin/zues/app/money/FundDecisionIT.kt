package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.util.UUID

/**
 * The sign-off through the real port, over real rows: the decision a disbursement cites is one `assembly` stores for the
 * entrance (PM-FUND-007), and an emergency cites none (PM-FUND-008). GaDecisionsTest has the outcomes; the fund's rows
 * are FundPersistenceIT's.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class FundDecisionIT {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var disbursements: FundDisbursementRepository

    /** Each write under a fresh `Idempotency-Key`, which the keyed ones (a paper decision among them) require (PM-SYS-014); the others ignore it. */
    private fun send(path: String, body: String) = mvc.perform(post(path).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun created(path: String, body: String, field: String): String {
        val response = send(path, body).andExpect(status().isCreated).andReturn().response.contentAsString
        val node = json.readTree(response).get(field)
        return (if (node.isArray) node.get(0) else node).asText()
    }

    /** An entrance with one flat, and money in a repair fund account held by its chair. */
    private fun entranceWithFund(): UUID {
        val entrance = created("/api/registry/entrances", """{"address":"ул. Оборище 12","label":"А","managementForm":"GA"}""", "entranceId")
        val unit = created(
            "/api/registry/entrances/$entrance/units",
            """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}""", "unitIds",
        )
        val chair = created("/api/registry/parties", """{"entranceId":"$entrance","fullName":"Иван Петров"}""", "partyId")
        val iban = "BG80BNBG${"%014d".format(System.nanoTime() % 100_000_000_000_000)}"
        created(
            "/api/money/entrances/$entrance/fund-accounts",
            """{"iban":"$iban","purpose":"REPAIR_RENEWAL","holderName":"Иван Петров","holderKind":"ASSOCIATION","holderPartyId":"$chair"}""", "fundAccountId",
        )
        mvc.perform(
            post("/api/money/entrances/$entrance/payments").header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("""{"unitId":"$unit","amountMinor":50000,"valueDate":"2026-09-01","receivedInto":"REPAIR_RENEWAL"}"""),
        ).andExpect(status().isCreated)
        return UUID.fromString(entrance)
    }

    /** A paper decision of [entrance]; by default it lets works be paid for, with no ceiling (PM-FUND-006). */
    private fun paperDecision(entrance: UUID, spending: String? = """{"purpose":"WORKS"}""") = created(
        "/api/assembly/entrances/$entrance/paper-decisions",
        """{"decisionText":"Ремонт на покрива","protocolDate":"2026-03-12","protocolRef":"Протокол 1","archiveLocation":"Папка","custodian":"Мария Иванова"""" +
            (spending?.let { ""","spending":$it""" } ?: "") + "}",
        "id",
    )

    private fun disburse(entrance: UUID, body: String, key: String = UUID.randomUUID().toString()) = mvc.perform(
        post("/api/money/entrances/$entrance/fund/disbursements").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body),
    )

    private fun onDecision(id: String) = """{"amountMinor":20000,"purpose":"WORKS","decisionId":"$id"}"""

    @Test
    fun `PM-FUND-007 a disbursement is signed off on a paper decision of its entrance`() {
        val entrance = entranceWithFund()
        val decision = paperDecision(entrance)
        disburse(entrance, onDecision(decision)).andExpect(status().isCreated)
        assertThat(disbursements.findByEntranceId(entrance).single().decisionId).isEqualTo(decision)
    }

    @Test
    fun `PM-FUND-007 a made-up id, an unknown one and another entrance's decision are refused by name and nothing is recorded`() {
        val entrance = entranceWithFund()
        val elsewhere = paperDecision(entranceWithFund())
        for (cited in listOf("GA-2026-03-12-3", UUID.randomUUID().toString(), elsewhere)) {
            val refused = disburse(entrance, onDecision(cited)).andExpect(status().isBadRequest).andReturn().response.contentAsString
            assertThat(refused).contains(cited).contains("PM-FUND-007")
        }
        assertThat(disbursements.findByEntranceId(entrance)).isEmpty()
    }

    @Test
    fun `PM-FUND-007 a refusal keeps no Idempotency-Key, so the key serves the corrected request`() {
        val entrance = entranceWithFund()
        disburse(entrance, onDecision("GA-2026-03-12-3"), key = "k-1").andExpect(status().isBadRequest)
        disburse(entrance, onDecision(paperDecision(entrance)), key = "k-1").andExpect(status().isCreated)
    }

    @Test
    fun `PM-FUND-006 a decision with no spending mark, or another purpose, is refused and nothing is recorded`() {
        val entrance = entranceWithFund()
        for (decision in listOf(paperDecision(entrance, spending = null), paperDecision(entrance, """{"purpose":"GA_PURPOSE"}"""))) {
            val refused = disburse(entrance, onDecision(decision)).andExpect(status().isBadRequest).andReturn().response.contentAsString
            assertThat(refused).contains(decision).contains("PM-FUND-006")
        }
        assertThat(disbursements.findByEntranceId(entrance)).isEmpty()
    }

    @Test
    fun `PM-FUND-007 several disbursements on one decision stay within its ceiling, a cancelled one freeing its share`() {
        val entrance = entranceWithFund()
        val decision = paperDecision(entrance, """{"purpose":"WORKS","ceilingMinor":30000}""")
        val first = json.readTree(disburse(entrance, onDecision(decision)).andExpect(status().isCreated).andReturn().response.contentAsString)["id"].asText()
        disburse(entrance, onDecision(decision)).andExpect(status().isConflict)                    // 20000 + 20000 > 30000
        mvc.perform(
            post("/api/money/entrances/$entrance/fund/disbursements/$first/cancel").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("""{"reason":"офертата отпадна"}"""),
        ).andExpect(status().isOk)
        disburse(entrance, onDecision(decision)).andExpect(status().isCreated)
        assertThat(disbursements.findByEntranceId(entrance).map { it.status }).containsExactlyInAnyOrder("CANCELLED", "COMMITTED")
    }

    @Test
    fun `PM-FUND-008 an emergency is signed off on no decision at all`() {
        val entrance = entranceWithFund()
        disburse(entrance, """{"amountMinor":20000,"purpose":"WORKS","emergencyJustification":"a burst riser floods the stairwell"}""")
            .andExpect(status().isCreated)
        assertThat(disbursements.findByEntranceId(entrance).single().decisionId).isNull()
    }

    private fun urgent(id: String, amount: Int = 20000) =
        """{"amountMinor":$amount,"purpose":"WORKS","decisionId":"$id","urgentReason":"a burst riser floods the stairwell"}"""

    @Test
    fun `PM-VOTE-009 a paper decision's standing authorisation unlocks urgent spend up to its cap, with no spending mark`() {
        val entrance = entranceWithFund()
        val decision = paperDecision(entrance, spending = null)
        val authorised = created(
            "/api/assembly/entrances/$entrance/paper-decisions",
            """{"decisionText":"Спешни ремонти","protocolDate":"2026-03-12","protocolRef":"Протокол 2","archiveLocation":"Папка","custodian":"Мария Иванова",""" +
                """"standingAuthorisation":{"capMinor":30000}}""",
            "id",
        )
        disburse(entrance, urgent(decision)).andExpect(status().isBadRequest)                     // no standing authorisation
        val signed = disburse(entrance, urgent(authorised)).andExpect(status().isCreated).andReturn().response.contentAsString
        assertThat(json.readTree(signed)["basisRule"].asText()).isEqualTo("PM-VOTE-009")
        disburse(entrance, urgent(authorised)).andExpect(status().isConflict)                    // 20000 + 20000 > 30000
        assertThat(disbursements.findByEntranceId(entrance).single().urgentReason).isEqualTo("a burst riser floods the stairwell")
    }

    @Test
    fun `PM-VOTE-009 an expired standing authorisation is refused and nothing is recorded`() {
        val entrance = entranceWithFund()
        val expired = created(
            "/api/assembly/entrances/$entrance/paper-decisions",
            """{"decisionText":"Спешни ремонти","protocolDate":"2026-03-12","protocolRef":"Протокол 2","archiveLocation":"Папка","custodian":"Мария Иванова",""" +
                """"standingAuthorisation":{"capMinor":30000,"validUntil":"2026-04-30"}}""",
            "id",
        )
        disburse(entrance, urgent(expired)).andExpect(status().isConflict)
        assertThat(disbursements.findByEntranceId(entrance)).isEmpty()
    }
}
