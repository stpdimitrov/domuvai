package zues.app.money

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDate
import java.util.UUID

/** The fund endpoints with the service mocked — no database. Proves the routes bind, each field reaches the service, and the errors map. */
@WebMvcTest(FundController::class)
class FundWebTest {

    @Autowired lateinit var mvc: MockMvc
    @MockitoBean lateinit var fund: FundService
    @MockitoBean lateinit var access: MoneyAccess
    @MockitoBean lateinit var whoAsks: zues.app.identity_org.WhoAsks

    private val entranceId = UUID.randomUUID()
    private val chair = UUID.randomUUID()

    @BeforeEach
    fun `the sign-in is the chair`() {
        whenever(access.keeper(eq(entranceId), anyOrNull())).thenReturn(chair)
        whenever(access.actor(anyOrNull())).thenReturn(aKeeper)
    }

    private fun postDisbursement(body: String = """{"amountMinor":20000,"purpose":"WORKS","decisionId":"GA-2026-7"}""") =
        post("/api/money/entrances/$entranceId/fund/disbursements").header("Idempotency-Key", "k-1")
            .contentType(MediaType.APPLICATION_JSON).content(body)

    @Test
    fun `GET the fund shows its balance, what is committed and what is available`() {
        whenever(fund.view(entranceId)).thenReturn(FundView(entranceId, "BG80BNBG96611020345678", "Иван Петров", 50_000, 20_000, 30_000, emptyList()))
        mvc.perform(get("/api/money/entrances/$entranceId/fund"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.balanceMinor").value(50_000))
            .andExpect(jsonPath("$.committedMinor").value(20_000))
            .andExpect(jsonPath("$.availableMinor").value(30_000))
    }

    @Test
    fun `POST a disbursement hands each field to the service and returns 201 with it committed`() {
        whenever(fund.commit(eq(entranceId), any(), any())).thenReturn(
            DisbursementView(UUID.randomUUID(), 20_000, "WORKS", "GA-2026-7", null, null, chair, "COMMITTED", LocalDate.parse("2026-09-29")),
        )
        mvc.perform(
            postDisbursement(
                """{"amountMinor":20000,"purpose":"PASSPORT_MEASURE",""" +
                    """"decisionId":"D","emergencyJustification":"E","passportMeasure":"M"}""",
            ),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.status").value("COMMITTED"))
            .andExpect(jsonPath("$.decisionId").value("GA-2026-7"))
        verify(fund).commit(entranceId, "k-1", CommitDisbursement(20_000, "PASSPORT_MEASURE", chair, "D", "E", "M"))
    }

    @Test
    fun `a shortfall, an unsignable account or a table check is a 409, a bad request a 400, no fund a 404`() {
        for ((error, expected) in listOf(
            FundShortfall("short") to 409, FundUnsignable("no registered holder") to 409, DataIntegrityViolationException("check") to 409,
            IllegalArgumentException("no decision") to 400, NoSuchElementException("no fund") to 404,
        )) {
            whenever(fund.commit(eq(entranceId), any(), any())).thenThrow(error)
            mvc.perform(postDisbursement()).andExpect(status().`is`(expected))
        }
        whenever(fund.commit(eq(entranceId), any(), any())).thenThrow(DataIntegrityViolationException("violates check constraint \"fund_disbursement_x\""))
        mvc.perform(postDisbursement())
            .andExpect(jsonPath("$.error").value("the disbursement conflicts with the fund's records"))   // the database's text stays inside
    }

    @Test
    fun `PM-GOV-018 a disbursement refused while a handover is open is a 409 naming the handover`() {
        whenever(fund.commit(eq(entranceId), any(), any())).thenThrow(HandoverOpen("a handover is open — mandate M (PM-GOV-018)"))
        mvc.perform(postDisbursement())
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("a handover is open — mandate M (PM-GOV-018)"))
    }

    private val disbursementId = UUID.randomUUID()

    private fun act(verb: String, body: String) = post("/api/money/entrances/$entranceId/fund/disbursements/$disbursementId/$verb")
        .header("Idempotency-Key", "k-2").contentType(MediaType.APPLICATION_JSON).content(body)

    @Test
    fun `POST pay and cancel hand each field to the service and return the disbursement`() {
        val paid = DisbursementView(
            disbursementId, 20_000, "WORKS", "GA-2026-7", null, null, chair, "PAID", LocalDate.parse("2026-09-01"), paidOn = LocalDate.parse("2026-09-15"),
        )
        whenever(fund.pay(eq(entranceId), eq(disbursementId), any(), any(), any())).thenReturn(paid)
        whenever(fund.cancel(eq(entranceId), eq(disbursementId), any(), any())).thenReturn(
            paid.copy(status = "CANCELLED", paidOn = null, cancelledOn = LocalDate.parse("2026-09-29"), cancelledBy = chair, cancelReason = "revoked"),
        )
        mvc.perform(act("pay", """{"paidOn":"2026-09-15"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("PAID"))
            .andExpect(jsonPath("$.paidOn").value("2026-09-15"))
        verify(fund).pay(entranceId, disbursementId, "k-2", PayDisbursement(LocalDate.parse("2026-09-15"), chair), aKeeper)
        mvc.perform(act("cancel", """{"reason":"the GA revoked decision GA-2026-7"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("CANCELLED"))
            .andExpect(jsonPath("$.cancelReason").value("revoked"))
        verify(fund).cancel(entranceId, disbursementId, "k-2", CancelDisbursement(chair, "the GA revoked decision GA-2026-7"))
    }

    @Test
    fun `PM-FUND-007 the signatory is the sign-in's party — a body naming anyone is not heard — and a keeper not holding the account is a 403 naming the rule`() {
        val other = UUID.randomUUID()
        whenever(fund.commit(eq(entranceId), any(), any())).thenThrow(NotTheHolder("only the holder"))
        mvc.perform(postDisbursement("""{"amountMinor":100,"purpose":"WORKS","authorisedBy":"$other","decisionId":"GA-1"}"""))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-FUND-007"))
        verify(fund).commit(entranceId, "k-1", CommitDisbursement(100, "WORKS", chair, "GA-1"))
        whenever(fund.pay(eq(entranceId), eq(disbursementId), any(), any(), any())).thenThrow(NotTheHolder("only the holder"))
        mvc.perform(act("pay", """{"paidOn":"2026-09-15","paidBy":"$other"}""")).andExpect(status().isForbidden)
        verify(fund).pay(entranceId, disbursementId, "k-2", PayDisbursement(LocalDate.parse("2026-09-15"), chair), aKeeper)
        whenever(fund.cancel(eq(entranceId), eq(disbursementId), any(), any())).thenThrow(NotTheHolder("only the holder"))
        mvc.perform(act("cancel", """{"cancelledBy":"$other","reason":"revoked"}""")).andExpect(status().isForbidden)
        verify(fund).cancel(entranceId, disbursementId, "k-2", CancelDisbursement(chair, "revoked"))
    }

    @Test
    fun `PM-SEC-002 the fund is read without who signed unless the reader may see the parties`() {
        val spent = DisbursementView(disbursementId, 20_000, "WORKS", "GA-2026-7", null, null, chair, "PAID", LocalDate.parse("2026-09-01"), LocalDate.parse("2026-09-15"), chair)
        whenever(fund.view(entranceId)).thenReturn(FundView(entranceId, "BG80BNBG96611020345678", "Иван Петров", 50_000, 0, 50_000, listOf(spent)))
        mvc.perform(get("/api/money/entrances/$entranceId/fund"))
            .andExpect(jsonPath("$.disbursements[0].amountMinor").value(20_000))
            .andExpect(jsonPath("$.disbursements[0].authorisedBy").doesNotExist())
            .andExpect(jsonPath("$.disbursements[0].paidBy").doesNotExist())
        whenever(access.seesFundParties(eq(entranceId), anyOrNull())).thenReturn(true)
        mvc.perform(get("/api/money/entrances/$entranceId/fund"))
            .andExpect(jsonPath("$.disbursements[0].authorisedBy").value(chair.toString()))
            .andExpect(jsonPath("$.disbursements[0].paidBy").value(chair.toString()))
    }

    @Test
    fun `a closed disbursement is a 409, an unknown one a 404, a bad date a 400`() {
        for ((error, expected) in listOf(
            DisbursementClosed("already paid") to 409, NoSuchElementException("no such disbursement") to 404,
            IllegalArgumentException("after today") to 400,
        )) {
            whenever(fund.pay(eq(entranceId), eq(disbursementId), any(), any(), any())).thenThrow(error)
            mvc.perform(act("pay", """{"paidOn":"2026-09-15"}""")).andExpect(status().`is`(expected))
            whenever(fund.cancel(eq(entranceId), eq(disbursementId), any(), any())).thenThrow(error)
            mvc.perform(act("cancel", """{"reason":"revoked"}""")).andExpect(status().`is`(expected))
        }
        mvc.perform(act("pay", """{"paidOn":"15.09.2026"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value("paidOn must be an ISO date (YYYY-MM-DD)"))
    }

    @Test
    fun `a fund write without an Idempotency-Key is a 400, and a key reused for a different request a 409`() {     // DEVBRIEF §8 (#58)
        val base = "/api/money/entrances/$entranceId/fund/disbursements"
        val bodies = mapOf(
            base to """{"amountMinor":20000,"purpose":"WORKS","decisionId":"GA-2026-7"}""",
            "$base/$disbursementId/pay" to """{"paidOn":"2026-09-15"}""",
            "$base/$disbursementId/cancel" to """{"reason":"revoked"}""",
        )
        for ((path, body) in bodies) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest)
        }
        org.mockito.Mockito.verifyNoInteractions(fund)
        val error = IdempotencyKeyReused("reused")
        whenever(fund.commit(eq(entranceId), any(), any())).thenThrow(error)
        whenever(fund.pay(eq(entranceId), eq(disbursementId), any(), any(), any())).thenThrow(error)
        whenever(fund.cancel(eq(entranceId), eq(disbursementId), any(), any())).thenThrow(error)
        for ((path, body) in bodies) {
            mvc.perform(post(path).header("Idempotency-Key", "k-1").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.error").value("Idempotency-Key was already used for a different request"))
        }
    }

    @Test
    fun `a malformed id is a 400 naming the value, not the framework's classes`() {
        mvc.perform(get("/api/money/entrances/x/fund"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value("Invalid UUID string: x"))
    }
}
