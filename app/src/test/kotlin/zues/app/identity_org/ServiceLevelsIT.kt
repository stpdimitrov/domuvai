package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.policy.Asking
import java.util.UUID

private const val SLA_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * The firm's service tier and the breach report over a real Postgres (PM-PMC-012): the administrator records the tier
 * its mandate names; the entrance's manager reads its defect reports and work orders against it, through maintenance's
 * answer to the port — a breach and a target due within the day are both on it. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$SLA_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-sla", "domuvai.deployment.mode=PROFESSIONAL"])
@AutoConfigureMockMvc
class ServiceLevelsIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var levels: ServiceLevels

    private fun admin() = jwt().jwt { it.subject("operator-sla").issuer(SLA_REALM_IT) }

    @Test
    fun `PM-PMC-012 the tier a firm's mandate names reports a breached defect and an order due within the day to the entrance's manager`() {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Услуга 1')", it) }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
        fun party(name: String) = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, entrance, name) }
        val firm = party("Управител ООД")
        val manager = party("Иван Петров")
        jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (gen_random_uuid(), ?, 'BM', ?, '2026-01-01', '2030-12-31', 'Протокол № 1')", entrance, manager)
        val mandate = UUID.randomUUID().also {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, delegation_decision_id) VALUES (?, ?, 'PMC', ?, '2026-01-01', '2030-12-31', 'Протокол № 1', 'decision')",
                it, entrance, firm,
            )
        }
        val tier = """{"inForceFrom":"2026-01-01","tier":"Стандарт","levels":[
            {"service":"Авария","kind":"DEFECT_REPORT","itemClass":null,"target":"RESPONSE","amount":4,"unit":"HOURS"},
            {"service":"Ремонт","kind":"WORK_ORDER","itemClass":"URGENT","target":"RESOLUTION","amount":36,"unit":"HOURS"}]}"""
        fun record(as_: org.springframework.test.web.servlet.request.RequestPostProcessor) =
            mvc.perform(post("/api/identity/entrances/$entrance/mandates/$mandate/service-tiers").contentType(MediaType.APPLICATION_JSON).content(tier).with(as_))
        record(jwt().jwt { it.subject("someone").issuer(SLA_REALM_IT) }).andExpect(status().isForbidden)
        record(admin()).andExpect(status().isOk).andExpect(jsonPath("$.tier").value("Стандарт"))
        record(admin()).andExpect(status().isConflict)                                                      // a change is a new tier from a later day
        mvc.perform(
            post("/api/identity/entrances/$entrance/mandates/$mandate/service-tiers").contentType(MediaType.APPLICATION_JSON).with(admin())
                .content("""{"inForceFrom":"2026-02-01","tier":"Т","levels":[{"service":"С","kind":"WORK_ORDER","itemClass":"SOMETIME","target":"RESPONSE","amount":1,"unit":"DAYS"}]}"""),
        ).andExpect(status().isBadRequest)                                                                  // no such class of works
        mvc.perform(get("/api/identity/entrances/$entrance/mandates/service-tiers").with(admin())).andExpect(status().isOk).andExpect(jsonPath("$[0].levels.length()").value(2))
        mvc.perform(get("/api/identity/entrances/$entrance/service-breaches").with(admin())).andExpect(status().isForbidden)   // the administrator reads no work order

        val defect = UUID.randomUUID()
        val order = UUID.randomUUID()
        EntranceScope.within(EntranceScope.System("test: maintenance's rows")) {
            jdbc.update(
                "INSERT INTO maintenance.defect_report (id, entrance_id, reported_by, common_part, description, photo_document_ids, reported_on, recorded_at) VALUES (?, ?, ?, 'Покрив', 'Тече', ARRAY[gen_random_uuid()], current_date, now() - interval '5 hours')",
                defect, entrance, manager,
            )
            jdbc.update("INSERT INTO maintenance.work_order (id, entrance_id, description, work_class, raised_on, recorded_at) VALUES (?, ?, 'Тръба', 'URGENT', current_date, now() - interval '20 hours')", order, entrance)
            jdbc.update("INSERT INTO maintenance.work_order_entry (work_order_id, entrance_id, seq, status, rule_id, recorded_at) VALUES (?, ?, 1, 'RAISED', 'PM-MNT-001', now() - interval '20 hours')", order, entrance)
        }
        val report = EntranceScope.within(EntranceScope.of(entrance)) { (levels.breaches(Asking(null, manager), entrance) as MandateAnswer.Done).value }
        assertThat(report.mandateId).isEqualTo(mandate)
        assertThat(report.breaches.map { Triple(it.kind, it.itemId, it.state) }).containsExactly(
            Triple(ServiceItemKind.DEFECT_REPORT, defect, BreachState.BREACHED), Triple(ServiceItemKind.WORK_ORDER, order, BreachState.DUE_SOON),
        )

        EntranceScope.within(EntranceScope.System("test: tampering")) {
            assertThatThrownBy { jdbc.update("UPDATE identity_org.service_level SET amount = 400 WHERE entrance_id = ?", entrance) }.isInstanceOf(DataAccessException::class.java)
            assertThatThrownBy { jdbc.update("DELETE FROM identity_org.service_level WHERE entrance_id = ?", entrance) }.isInstanceOf(DataAccessException::class.java)
        }
    }
}
