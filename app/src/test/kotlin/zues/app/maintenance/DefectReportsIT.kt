package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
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
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.evidence.Documents
import zues.app.evidence.PhotoMetadata
import zues.app.evidence.StoreDocument
import zues.app.identity_org.Logins
import zues.app.registry.AssignTitle
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Defect reports against real PostgreSQL (MNT-11): an owner reports with a photo and a location and sees only their
 * own; the manager sets the entrance's SLA per class, triages — the report is then due and, at 0 days, overdue the
 * day after — raises a work order from it and resolves it; nothing is changed; another entrance's scope reads none.
 * Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DefectReportsIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,intake,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var documents: Documents
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var transactions: TransactionTemplate

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private class Entrance(val id: UUID, val unit: UUID, val owner: String, val neighbour: String, val manager: String, val controller: String, val stranger: String, val photo: UUID, val pdf: UUID)

    private fun entrance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 13", "В", "GA")).entranceId
        val (flat1, flat2) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "50.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "50.0000")))
        fun login(name: String): Pair<UUID, String> {
            val party = ownership.registerParty(RegisterParty(entrance, name))
            return party to "login-${UUID.randomUUID()}".also { logins.tie(realm, it, party) }
        }
        fun owner(name: String, unit: UUID) = login(name).also { ownership.assignTitle(entrance, unit, AssignTitle(it.first, "OWN", validFrom = "2020-01-01")) }.second
        fun office(body: String, name: String) = login(name).also {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, body, it.first, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
        }
        val owner = login("Иван Петров").also { ownership.assignTitle(entrance, flat1, AssignTitle(it.first, "OWN", validFrom = "2020-01-01")) }
        val ref = "entrance:$entrance"
        val photo = documents.store(StoreDocument(entrance, ref, "CERTIFICATE", "image/jpeg", "теч".toByteArray(), owner.first, photoMetadata = PhotoMetadata(Instant.now(), null))).id
        val pdf = documents.store(StoreDocument(entrance, ref, "CERTIFICATE", "application/pdf", "не снимка".toByteArray(), owner.first)).id
        return Entrance(entrance, flat1, owner.second, owner("Георги Стоянов", flat2), office("BM", "Мария Иванова").second, office("CTL", "Петър Колев").second, login("Анна Тодорова").second, photo, pdf)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }
    private fun json(login: String, path: String, body: String) = mvc.perform(post(path).with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(body))

    @Test
    fun `PM-MNT-014 residents report defects with photo and location and see their status under the SLA of its urgency class`() {
        val e = entrance()
        val base = "/api/maintenance/entrances/${e.id}"
        json(e.owner, "$base/defect-reports", """{"description":"Теч","photoDocumentIds":["${e.photo}"]}""").andExpect(status().isBadRequest)   // no location
        json(e.owner, "$base/defect-reports", """{"unitId":"${e.unit}","commonPart":"Покрив","description":"Теч","photoDocumentIds":["${e.photo}"]}""").andExpect(status().isBadRequest)
        json(e.owner, "$base/defect-reports", """{"commonPart":"Покрив","description":"Теч","photoDocumentIds":[]}""").andExpect(status().isBadRequest)   // no photo
        json(e.owner, "$base/defect-reports", """{"commonPart":"Покрив","description":"Теч","photoDocumentIds":["${e.pdf}"]}""").andExpect(status().isBadRequest)
        json(e.owner, "$base/defect-reports", """{"unitId":"${UUID.randomUUID()}","description":"Теч","photoDocumentIds":["${e.photo}"]}""").andExpect(status().isNotFound)
        json(e.stranger, "$base/defect-reports", """{"commonPart":"Покрив","description":"Теч","photoDocumentIds":["${e.photo}"]}""").andExpect(status().isForbidden)
        val id = json(e.owner, "$base/defect-reports", """{"commonPart":"Покрив над входа","description":"Теч от покрива","photoDocumentIds":["${e.photo}"]}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("REPORTED")).andExpect(jsonPath("$.dueOn").doesNotExist())
            .andReturn().response.contentAsString.substringAfter("\"defectReportId\":\"").substringBefore('"')
        json(e.neighbour, "$base/defect-reports", """{"unitId":"${e.unit}","description":"Пукнатина","photoDocumentIds":["${e.photo}"]}""").andExpect(status().isOk)

        mvc.perform(get("$base/defect-reports/mine").with(signed(e.owner))).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].defectReportId").value(id))
        mvc.perform(get("$base/defect-reports").with(signed(e.owner))).andExpect(status().isForbidden)
        mvc.perform(get("$base/defect-reports").with(signed(e.controller))).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))

        json(e.owner, "$base/defect-sla-settings", """{"urgency":"EMERGENCY","effectiveFrom":"$today","days":0}""").andExpect(status().isForbidden)
        json(e.manager, "$base/defect-sla-settings", """{"urgency":"EMERGENCY","effectiveFrom":"$today","days":-1}""").andExpect(status().isBadRequest)
        json(e.manager, "$base/defect-sla-settings", """{"urgency":"EMERGENCY","effectiveFrom":"$today","days":0}""").andExpect(status().isOk)
        json(e.manager, "$base/defect-sla-settings", """{"urgency":"ROUTINE","effectiveFrom":"$today","days":30}""").andExpect(status().isOk)
        json(e.owner, "$base/defect-reports/$id/triage", """{"urgency":"ROUTINE"}""").andExpect(status().isForbidden)
        json(e.manager, "$base/defect-reports/$id/triage", """{"urgency":"ROUTINE"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("TRIAGED")).andExpect(jsonPath("$.dueOn").value(today.plusDays(30).toString())).andExpect(jsonPath("$.overdue").value(false))
        json(e.manager, "$base/defect-reports/$id/triage", """{"urgency":"EMERGENCY"}""").andExpect(status().isOk).andExpect(jsonPath("$.dueOn").value(today.toString()))
        json(e.manager, "$base/defect-reports/$id/work-order", """{}""").andExpect(status().isBadRequest)
        val order = json(e.manager, "$base/defect-reports/$id/work-order", """{"workClass":"URGENT"}""").andExpect(status().isOk).andExpect(jsonPath("$.status").value("CONVERTED"))
            .andReturn().response.contentAsString.substringAfter("\"workOrderId\":\"").substringBefore('"')
        json(e.manager, "$base/defect-reports/$id/work-order", """{"workClass":"URGENT"}""").andExpect(status().isConflict)
        mvc.perform(get("$base/work-orders").with(signed(e.manager))).andExpect(jsonPath("$[0].workOrderId").value(order)).andExpect(jsonPath("$[0].description").value("Теч от покрива"))
        mvc.perform(post("$base/defect-reports/$id/resolution").with(signed(e.manager))).andExpect(status().isOk).andExpect(jsonPath("$.status").value("RESOLVED"))
        mvc.perform(post("$base/defect-reports/$id/resolution").with(signed(e.manager))).andExpect(status().isConflict)
        mvc.perform(get("$base/defect-reports/mine").with(signed(e.owner))).andExpect(jsonPath("$[0].status").value("RESOLVED"))
            .andExpect(jsonPath("$[0].urgency").value("EMERGENCY")).andExpect(jsonPath("$[0].workOrderId").value(order)).andExpect(jsonPath("$[0].overdue").value(false))

        EntranceScope.within(EntranceScope.System("test: defect reports are kept")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.defect_report SET description = 'x' WHERE id = ?::uuid", id) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.defect_report_entry WHERE defect_report_id = ?::uuid", id) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("UPDATE maintenance.defect_sla_setting SET days = 9 WHERE entrance_id = ?", e.id) }.hasMessageContaining("append-only")
        }
        val other = entrance()
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, e.id) }!!
        }
        for (table in listOf("defect_report", "defect_report_entry", "defect_sla_setting")) {
            assertThat(seen(EntranceScope.of(e.id), table)).isPositive()
            assertThat(seen(EntranceScope.of(other.id), table)).isZero()
            assertThat(seen(EntranceScope.None, table)).isZero()
        }
    }
}
