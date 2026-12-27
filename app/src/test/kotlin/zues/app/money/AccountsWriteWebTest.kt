package zues.app.money

import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import zues.app.identity_org.WhoAsks
import zues.app.policy.Asking
import java.util.UUID

/**
 * Every write to an entrance's accounts asks [MoneyAccess] about the entrance in the path — for the global preview, the
 * entrance its body names — for the person the sign-in names, before anything is read or written, the idempotency
 * look-up included; a refusal is a 403 naming the rule. Who is allowed is the policy's, proved in [MoneyAccessTest] and
 * end to end in `MoneyAccessIT`.
 */
@WebMvcTest(
    ChargeRunController::class, StoredChargeRunController::class, ChargeRunStoreController::class, PaymentController::class,
    FundAccountController::class, FundController::class, FundHandoverController::class, TariffVersionController::class,
    RemissionController::class, DunningController::class, ChargeNoteController::class,
    EnforcementPacketController::class,
)
class AccountsWriteWebTest {

    @Autowired lateinit var mvc: MockMvc

    @MockitoBean lateinit var charges: ChargeRunService
    @MockitoBean lateinit var store: ChargeRunStore
    @MockitoBean lateinit var payments: PaymentService
    @MockitoBean lateinit var remissions: RemissionService
    @MockitoBean lateinit var chargeNotes: ChargeNoteService
    @MockitoBean lateinit var dunning: DunningService
    @MockitoBean lateinit var packets: EnforcementPacketService
    @MockitoBean lateinit var accounts: FundAccountService
    @MockitoBean lateinit var fund: FundService
    @MockitoBean lateinit var handovers: FundHandoverService
    @MockitoBean lateinit var signing: HandoverSignatureService
    @MockitoBean lateinit var paper: HandoverPaperActService
    @MockitoBean lateinit var tariffs: TariffVersions
    @MockitoBean lateinit var access: MoneyAccess
    @MockitoBean lateinit var whoAsks: WhoAsks

    private val entrance = UUID.randomUUID()
    private val asking = Asking(null, UUID.randomUUID())
    private val disbursement = UUID.randomUUID()
    private val party = UUID.randomUUID()
    private val run = """{"period":"2026-05","legalDate":"2026-05-01"}"""
    private val writes = mapOf(                                      // each with a body that binds: a malformed one is a 400 before anything is asked
        "/api/money/entrances/$entrance/charge-runs/preview" to run,
        "/api/money/entrances/$entrance/charge-runs" to run,
        "/api/money/entrances/$entrance/payments" to """{"unitId":"${UUID.randomUUID()}","amountMinor":1000,"valueDate":"2026-05-20","receivedInto":"CASH"}""",
        "/api/money/entrances/$entrance/fund-accounts" to """{"iban":"BG80BNBG96611020345678","purpose":"REPAIR_RENEWAL","holderName":"Мария Иванова","holderKind":"MANAGER"}""",
        "/api/money/entrances/$entrance/fund/disbursements" to """{"amountMinor":100,"purpose":"WORKS","decisionId":"GA-1"}""",
        "/api/money/entrances/$entrance/fund/disbursements/$disbursement/pay" to """{"paidOn":"2026-05-01"}""",
        "/api/money/entrances/$entrance/fund/disbursements/$disbursement/cancel" to """{"reason":"withdrawn"}""",
        "/api/money/entrances/$entrance/tariff-versions" to """{"decisionId":"GA-1","validFrom":"2027-01"}""",
        "/api/money/entrances/$entrance/remissions" to """{"unitId":"${UUID.randomUUID()}","amountMinor":1000,"valueDate":"2026-05-20","decisionId":"GA-1"}""",
        "/api/money/entrances/$entrance/charge-notes" to """{"chargeLineId":"${UUID.randomUUID()}","kind":"CREDIT","amountMinor":100,"valueDate":"2026-05-20","reason":"грешка"}""",
        "/api/money/entrances/$entrance/dunning-steps" to """{"unitId":"${UUID.randomUUID()}","step":"REMINDER","stepDate":"2026-05-20","documentId":"${UUID.randomUUID()}"}""",
        "/api/money/entrances/$entrance/fund/handover-statements" to """{"handoverOn":"2026-05-01","outgoingPartyId":"$party","incomingPartyId":"${UUID.randomUUID()}","bankBalanceMinor":0}""",
    )

    private val SIGNED = 7                                           // a sign-off, a payout, a cancellation, a handover, a remission, a charge note and a dunning step also ask who acts

    private fun write(path: String, body: String = "{}") =
        post(path).header("Idempotency-Key", "k-1").contentType(MediaType.APPLICATION_JSON).content(body)

    @Test
    fun `PM-SEC-001 each write asks about the entrance in the path, and a refusal is a 403 naming the rule — nothing read or written`() {
        whenever(whoAsks.of(null)).thenReturn(asking)
        doThrow(MoneyWriteForbidden("PM-SEC-001")).whenever(access).keep(eq(entrance), eq(asking))
        doThrow(MoneyWriteForbidden("PM-SEC-001")).whenever(access).keeper(eq(entrance), eq(asking))
        for ((path, body) in writes) {
            mvc.perform(write(path, body)).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        }
        verify(access, times(writes.size - SIGNED)).keep(entrance, asking)
        verify(access, times(SIGNED)).keeper(entrance, asking)
        verifyNoInteractions(charges, store, payments, remissions, chargeNotes, dunning, accounts, fund, handovers, tariffs)
    }

    @Test
    fun `PM-FEE-012 only the unique key on a month is a 409 — another integrity violation is not reported as one`() {
        whenever(whoAsks.of(null)).thenReturn(asking)
        val path = "/api/money/entrances/$entrance/tariff-versions"
        val body = """{"decisionId":"GA-1","validFrom":"2027-01"}"""
        whenever(tariffs.record(eq(entrance), any())).doThrow(org.springframework.dao.DuplicateKeyException("unique (entrance_id, valid_from)"))
        mvc.perform(write(path, body)).andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("a tariff version of this entrance already begins that month"))
        whenever(tariffs.record(eq(entrance), any())).doThrow(org.springframework.dao.DataIntegrityViolationException("a check"))
        org.assertj.core.api.Assertions.assertThatThrownBy { mvc.perform(write(path, body)) }
            .hasCauseInstanceOf(org.springframework.dao.DataIntegrityViolationException::class.java)
    }

    @Test
    fun `PM-SEC-001 the tariff versions are read by who keeps the accounts, and a refusal is a 403 naming the rule`() {
        whenever(whoAsks.of(null)).thenReturn(asking)
        doThrow(MoneyWriteForbidden("PM-SEC-001")).whenever(access).keep(eq(entrance), eq(asking))
        mvc.perform(get("/api/money/entrances/$entrance/tariff-versions")).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        verify(access).keep(entrance, asking)
        verifyNoInteractions(tariffs)
    }

    @Test
    fun `PM-SEC-001 the global preview asks about the entrance its body names, and a refusal is a 403`() {
        whenever(whoAsks.of(null)).thenReturn(asking)
        doThrow(MoneyWriteForbidden("PM-SEC-001")).whenever(access).keep(eq(entrance.toString()), eq(asking))
        val body = """{"entranceId":"$entrance","period":"2026-05","legalDate":"2026-05-01","lines":[],"units":[]}"""
        mvc.perform(write("/api/money/charge-runs/preview", body)).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        verify(access).keep(entrance.toString(), asking)
        verify(access, times(0)).keep(any<UUID>(), any())
    }

    // Rule: PM-PMC-017
    @Test
    fun `PM-PMC-017 who may keep the accounts but not claim is refused the чл 410 packet and its dunning step — nothing written`() {
        whenever(whoAsks.of(null)).thenReturn(asking)
        doThrow(MoneyWriteForbidden("PM-PMC-017")).whenever(access).claimant(eq(entrance), eq(asking))   // keeper passes: the books are theirs
        whenever(access.keeper(entrance, asking)).thenReturn(party)
        val claims = mapOf(
            "/api/money/entrances/$entrance/units/${UUID.randomUUID()}/enforcement-packets" to """{"decisionId":"GA-1"}""",
            "/api/money/entrances/$entrance/dunning-steps" to """{"unitId":"${UUID.randomUUID()}","step":"ART_410","stepDate":"2026-05-20","documentId":"${UUID.randomUUID()}"}""",
        )
        for ((path, body) in claims) mvc.perform(write(path, body)).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-PMC-017"))
        verifyNoInteractions(packets, dunning)

        // every other dunning step is bookkeeping: the same caller records it
        mvc.perform(write("/api/money/entrances/$entrance/dunning-steps", """{"unitId":"${UUID.randomUUID()}","step":"REMINDER","stepDate":"2026-05-20","documentId":"${UUID.randomUUID()}"}"""))
        verify(dunning).record(eq(entrance), eq("k-1"), any(), eq(party))
    }
}
