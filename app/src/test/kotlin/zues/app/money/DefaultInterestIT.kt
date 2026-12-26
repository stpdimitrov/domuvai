package zues.app.money

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID
import zues.app.SharedPostgres

/**
 * The default-interest read in the running app, against real PostgreSQL, on the law's own rows: no statutory rate is
 * held before 2026 or for 2027's first half, so those reads are a 409 naming PM-DEBT-006 — never a zero; a day of 2026
 * bears the recommended answer's rate (TODO(legal): PM-DEBT-006). Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DefaultInterestIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `PM-DEBT-006 the running read is a 409 on a day with no rate held, and a figure on a day of 2026`() {
        val unitId = UUID.randomUUID()
        for (day in listOf("2025-12-31", "2027-07-01")) {
            mvc.perform(get("/api/money/units/$unitId/default-interest").param("on", day))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.rule").value("PM-DEBT-006"))
        }
        for (day in listOf("2026-01-01", "2026-07-01")) {
            mvc.perform(get("/api/money/units/$unitId/default-interest").param("on", day))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.totalMinor").value(0))          // nothing owed: no interest, a figure all the same
                .andExpect(jsonPath("$.on").value(day))
        }
    }
}
