package zues.app.money

import org.junit.jupiter.api.Test
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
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

@WebMvcTest(DefaultInterestController::class)
class DefaultInterestWebTest {

    @Autowired lateinit var mvc: MockMvc

    @MockitoBean lateinit var interest: DefaultInterestService
    @MockitoBean lateinit var access: MoneyAccess
    @MockitoBean lateinit var whoAsks: zues.app.identity_org.WhoAsks

    private val unitId = UUID.randomUUID()

    @Test
    fun `PM-DEBT-006 GET a unit's default interest serves each charge, the total and the basis pins`() {
        val day = LocalDate.parse("2026-01-31")
        whenever(interest.forUnit(unitId, day)).thenReturn(
            UnitDefaultInterest(
                unitId, day, 1_360,
                listOf(ChargeInterest(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-15"), 60_000, 1_360, emptyList())),
                "{}", "abc", "1.3", "0.10.0",
            ),
        )
        mvc.perform(get("/api/money/units/$unitId/default-interest").param("on", "2026-01-31"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.totalMinor").value(1360))
            .andExpect(jsonPath("$.charges[0].unpaidMinor").value(60000))
            .andExpect(jsonPath("$.basisHash").value("abc"))
            .andExpect(jsonPath("$.lawVersion").value("1.3"))
            .andExpect(jsonPath("$.engineVersion").value("0.10.0"))
    }

    @Test
    fun `PM-DEBT-006 while the rate is awaiting its value the read is a 409 naming the rule`() {
        whenever(interest.forUnit(eq(unitId), isNull())).thenThrow(DefaultInterestAwaitingValue(LocalDate.parse("2026-01-31")))
        mvc.perform(get("/api/money/units/$unitId/default-interest"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.rule").value("PM-DEBT-006"))
    }

    @Test
    fun `PM-SEC-002 a refused reader is a 403 and nothing is computed`() {
        val asking = Asking(null, null)
        whenever(whoAsks.of(null)).thenReturn(asking)
        doThrow(MoneyReadForbidden("PM-SEC-002")).whenever(access).unitCharges(unitId, asking)
        mvc.perform(get("/api/money/units/$unitId/default-interest")).andExpect(status().isForbidden)
            .andExpect(jsonPath("$.rule").value("PM-SEC-002"))
        verifyNoInteractions(interest)
    }

    @Test
    fun `a malformed on is a 400`() {
        mvc.perform(get("/api/money/units/$unitId/default-interest").param("on", "nonsense")).andExpect(status().isBadRequest)
    }
}
