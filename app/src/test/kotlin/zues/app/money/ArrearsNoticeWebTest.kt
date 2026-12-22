package zues.app.money

import org.junit.jupiter.api.Test
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import zues.app.identity_org.WhoAsks
import zues.app.policy.Asking
import java.time.LocalDate
import java.util.UUID

@WebMvcTest(ArrearsNoticeController::class)
class ArrearsNoticeWebTest {

    @Autowired lateinit var mvc: MockMvc

    @MockitoBean lateinit var notices: ArrearsNoticeService
    @MockitoBean lateinit var access: MoneyAccess
    @MockitoBean lateinit var whoAsks: WhoAsks

    private val entrance = UUID.randomUUID()

    @Test
    fun `PM-DEBT-011 GET the arrears notice serves designations and no more`() {
        whenever(notices.notice(entrance, LocalDate.parse("2026-12-01"))).thenReturn(ArrearsNotice(entrance, "2026-12-01", 3, true, listOf("Ап. 3")))
        mvc.perform(get("/api/money/entrances/$entrance/arrears-notice").param("on", "2026-12-01"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(6))
            .andExpect(jsonPath("$.units[0]").value("Ап. 3"))
            .andExpect(jsonPath("$.rule").value("PM-DEBT-011"))
        mvc.perform(get("/api/money/entrances/$entrance/arrears-notice").param("on", "01.12.2026")).andExpect(status().isBadRequest)
    }

    @Test
    fun `PM-SEC-002 a reader refused the entrance's arrears is told nothing of its notice`() {
        val asking = Asking(null, null)
        whenever(whoAsks.of(null)).thenReturn(asking)
        doThrow(MoneyReadForbidden("PM-SEC-002")).whenever(access).entranceArrears(entrance, asking)
        mvc.perform(get("/api/money/entrances/$entrance/arrears-notice")).andExpect(status().isForbidden)
        verifyNoInteractions(notices)
    }
}
