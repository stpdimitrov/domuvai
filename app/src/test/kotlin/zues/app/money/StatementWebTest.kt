package zues.app.money

import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.util.UUID

@WebMvcTest(StatementController::class)
@org.springframework.context.annotation.Import(StatementReading::class)
class StatementWebTest {

    @Autowired lateinit var mvc: MockMvc

    @MockitoBean lateinit var statements: StatementService
    @MockitoBean lateinit var access: MoneyAccess
    @MockitoBean lateinit var whoAsks: zues.app.identity_org.WhoAsks

    private val unitId = UUID.randomUUID()
    private val lineId = UUID.randomUUID()

    @org.junit.jupiter.api.BeforeEach
    fun asker() { whenever(whoAsks.of(org.mockito.kotlin.anyOrNull())).thenReturn(zues.app.policy.Asking(null, UUID.randomUUID())) }

    @Test
    fun `GET statement returns the balance and itemised lines`() {
        whenever(statements.forUnit(unitId)).thenReturn(
            UnitStatement(
                unitId, 18_000,
                listOf(StatementLine("2026-05", "MANAGEMENT", "BY_IDEAL_PARTS", BigDecimal("60.000000"), 6_000, "derived", chargeLineId = lineId, correctedMinor = 6_000, notes = emptyList())),
            ),
        )
        mvc.perform(get("/api/money/units/$unitId/statement"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.balanceMinor").value(18000))
            .andExpect(jsonPath("$.lines[0].component").value("MANAGEMENT"))
            .andExpect(jsonPath("$.lines[0].derivation").value("derived"))
            .andExpect(jsonPath("$.lines[0].chargeLineId").value(lineId.toString()))
    }

    @Test
    fun `PM-FEE-018 a unit with nothing posted answers an empty statement — balance 0, no lines`() {
        whenever(statements.forUnit(unitId)).thenReturn(UnitStatement(unitId, 0, emptyList()))
        mvc.perform(get("/api/money/units/$unitId/statement"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.balanceMinor").value(0))
            .andExpect(jsonPath("$.lines").isEmpty)
    }
}
