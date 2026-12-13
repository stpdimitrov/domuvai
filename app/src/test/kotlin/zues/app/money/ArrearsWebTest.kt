package zues.app.money

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import zues.app.policy.Asking
import java.time.LocalDate
import java.util.UUID

@WebMvcTest(ArrearsController::class)
class ArrearsWebTest {

    @Autowired lateinit var mvc: MockMvc

    @MockitoBean lateinit var arrears: ArrearsService
    @MockitoBean lateinit var byOwner: ArrearsByOwnerService
    @MockitoBean lateinit var access: MoneyAccess
    @MockitoBean lateinit var whoAsks: zues.app.identity_org.WhoAsks

    private val unitId = UUID.randomUUID()

    @Test
    fun `GET arrears returns the aged buckets`() {
        whenever(arrears.forUnit(eq(unitId), any())).thenReturn(
            UnitArrears(
                unitId, "2026-06-01", 3_000,
                listOf(
                    AgeingBucket("CURRENT", 0), AgeingBucket("0-30", 1_000),
                    AgeingBucket("31-60", 0), AgeingBucket("61-90", 0), AgeingBucket("90+", 2_000),
                ),
            ),
        )
        mvc.perform(get("/api/money/units/$unitId/arrears").param("asOf", "2026-06-01"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.totalMinor").value(3000))
            .andExpect(jsonPath("$.buckets[1].band").value("0-30"))
            .andExpect(jsonPath("$.buckets[4].amountMinor").value(2000))
    }

    @Test
    fun `a malformed asOf is a 400`() {
        mvc.perform(get("/api/money/units/$unitId/arrears").param("asOf", "nonsense"))
            .andExpect(status().isBadRequest)
        mvc.perform(get("/api/money/units/$unitId/open-debts").param("asOf", "nonsense"))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PM-DEBT-008 GET a unit's open debts serves each debt's date, due day and outstanding, and no more`() {
        whenever(arrears.openDebts(unitId, LocalDate.parse("2026-06-01"))).thenReturn(
            listOf(OpenDebt(LocalDate.parse("2026-04-01"), LocalDate.parse("2026-04-15"), 1_000), OpenDebt(LocalDate.parse("2026-05-01"), LocalDate.parse("2026-05-15"), 2_000)),
        )
        mvc.perform(get("/api/money/units/$unitId/open-debts").param("asOf", "2026-06-01"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].length()").value(3))
            .andExpect(jsonPath("$[0].debtDate").value("2026-04-01"))
            .andExpect(jsonPath("$[0].dueOn").value("2026-04-15"))
            .andExpect(jsonPath("$[0].outstandingMinor").value(1000))
            .andExpect(jsonPath("$[1].debtDate").value("2026-05-01"))
    }

    @Test
    fun `PM-SEC-002 a reader refused the unit's charges is told nothing of its open debts`() {
        val asking = Asking(null, null)
        whenever(whoAsks.of(null)).thenReturn(asking)
        doThrow(MoneyReadForbidden("PM-SEC-002")).whenever(access).unitCharges(unitId, asking)

        mvc.perform(get("/api/money/units/$unitId/open-debts").param("asOf", "2026-06-01"))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.rule").value("PM-SEC-002"))
        verifyNoInteractions(arrears)
    }

    @Test
    fun `PM-DEBT-012 a reader refused the unit's charges is told nothing of its arrears by owner, and a malformed day is a 400`() {
        val asking = Asking(null, null)
        whenever(whoAsks.of(null)).thenReturn(asking)
        doThrow(MoneyReadForbidden("PM-SEC-002")).whenever(access).unitCharges(unitId, asking)
        mvc.perform(get("/api/money/units/$unitId/arrears-by-owner").param("on", "2026-06-01"))
            .andExpect(status().isForbidden)
        verifyNoInteractions(byOwner)

        val other = UUID.randomUUID()
        mvc.perform(get("/api/money/units/$other/arrears-by-owner").param("on", "nonsense"))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET an entrance's arrears returns each owing unit and the total, with the oldest debt's due day`() {
        val entranceId = UUID.randomUUID()
        val bands = listOf(AgeingBucket("CURRENT", 0), AgeingBucket("0-30", 8_000), AgeingBucket("31-60", 0), AgeingBucket("61-90", 0), AgeingBucket("90+", 0))
        whenever(arrears.forEntrance(eq(entranceId), eq(LocalDate.parse("2026-09-30")))).thenReturn(
            EntranceArrears(entranceId, "2026-09-30", 8_000, listOf(UnitArrears(unitId, "2026-09-30", 8_000, bands, OldestDebt(LocalDate.parse("2026-09-15"), 15)))),
        )
        mvc.perform(get("/api/money/entrances/$entranceId/arrears").param("asOf", "2026-09-30"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.totalMinor").value(8000))
            .andExpect(jsonPath("$.units[0].unitId").value(unitId.toString()))
            .andExpect(jsonPath("$.units[0].oldestDebt.dueOn").value("2026-09-15"))
            .andExpect(jsonPath("$.units[0].oldestDebt.overdueDays").value(15))
        mvc.perform(get("/api/money/entrances/$entranceId/arrears").param("asOf", "30.09.2026"))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PM-SYS-002 a debt dated before any payment term is a server error naming the constant — not a 404, not a 400`() {
        val missing = NoSuchElementException("no constant PAYMENT_TERM_DAYS in force on 1990-01-01")
        whenever(arrears.forUnit(eq(unitId), any())).thenThrow(missing)
        whenever(arrears.forEntrance(any(), any())).thenThrow(missing)
        whenever(arrears.openDebts(eq(unitId), any())).thenThrow(missing)
        // No handler takes it, so it leaves the controller as it is — the servlet container answers that with a 500.
        for (path in listOf("/api/money/units/$unitId/arrears", "/api/money/units/$unitId/open-debts", "/api/money/entrances/${UUID.randomUUID()}/arrears")) {
            assertThatThrownBy { mvc.perform(get(path).param("asOf", "2026-06-01")) }.hasRootCause(missing)
        }
    }
}
