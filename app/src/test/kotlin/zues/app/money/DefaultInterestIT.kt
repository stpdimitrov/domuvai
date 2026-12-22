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
 * The default-interest read in the running app, against real PostgreSQL: the law holds no statutory rate yet, so the
 * read is a 409 naming PM-DEBT-006 — never a zero (TODO(legal): PM-DEBT-006). Docker-gated — skips locally, runs in CI.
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
    fun `PM-DEBT-006 while the law holds no rate the running read is a 409, on an asked day and on the Sofia today`() {
        val unitId = UUID.randomUUID()
        mvc.perform(get("/api/money/units/$unitId/default-interest").param("on", "2026-12-13"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.rule").value("PM-DEBT-006"))
        mvc.perform(get("/api/money/units/$unitId/default-interest"))
            .andExpect(status().isConflict)
    }
}
