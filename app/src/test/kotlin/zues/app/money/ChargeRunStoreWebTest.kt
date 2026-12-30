package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@WebMvcTest(ChargeRunStoreController::class)
class ChargeRunStoreWebTest {

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper

    @MockitoBean lateinit var store: ChargeRunStore
    @MockitoBean lateinit var access: MoneyAccess
    @MockitoBean lateinit var whoAsks: zues.app.identity_org.WhoAsks

    @BeforeEach
    fun `the sign-in names a keeper`() {
        whenever(access.actor(anyOrNull())).thenReturn(aKeeper)
    }

    private val entranceId = UUID.randomUUID()
    private val body = StoredChargeRunRequest(period = "2026-05", legalDate = "2026-05-01")

    private fun postRun() = post("/api/money/entrances/$entranceId/charge-runs")
        .contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(body))

    @Test
    fun `POST issues a run and returns 201 with the line count`() {
        whenever(store.issue(any(), any(), eq(aKeeper)))
            .thenReturn(ChargeRunIssued(UUID.randomUUID(), entranceId, "2026-05", 10_000, 2))
        mvc.perform(postRun())
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.lineCount").value(2))
            .andExpect(jsonPath("$.totalMinor").value(10_000))
    }

    @Test
    fun `a second run for the same period is a 409`() {
        whenever(store.issue(any(), any(), any())).thenThrow(ChargeRunAlreadyIssued("already issued"))
        mvc.perform(postRun()).andExpect(status().isConflict)
    }

    @Test
    fun `an entrance with no units is a 404`() {
        whenever(store.issue(any(), any(), any())).thenThrow(NoSuchElementException("no units"))
        mvc.perform(postRun()).andExpect(status().isNotFound)
    }

    @Test
    fun `PM-FUND-002 a run below the floor in force is a 409 naming the rule`() {
        whenever(store.issue(any(), any(), any())).thenThrow(FundBelowFloor(mapOf("error" to "below the floor", "rule" to "PM-FUND-002")))
        mvc.perform(postRun()).andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-FUND-002"))
    }
}
