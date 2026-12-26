package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.LocalDate
import java.util.UUID
import zues.app.SharedPostgres

/** Tariff versions through the real `GaDecisions` port, over real rows (PM-FEE-012). [TariffVersionTest] has the rest. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class TariffVersionIT {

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
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate

    private fun send(path: String, body: String) = mvc.perform(post(path).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun entrance(): UUID {
        val made = send("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""")
            .andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(json.readTree(made).get("entranceId").asText())
    }

    /** A paper decision stating [item] — by default the running-cost split, carried by the parts it states (PM-FEE-003). */
    private fun paperDecision(entrance: UUID, item: String? = """{"itemType":"RUNNING_COST_SPLIT","forParts":"60"}"""): String {
        val recorded = send(
            "/api/assembly/entrances/$entrance/paper-decisions",
            """{${item?.let { "\"item\":$it," }.orEmpty()}"decisionText":"Вноска за поддръжка","protocolDate":"2026-12-10","protocolRef":"Протокол 1","archiveLocation":"Папка","custodian":"Мария Иванова"}""",
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return json.readTree(recorded).get("id").asText()
    }

    private fun record(entrance: UUID, decisionId: String, from: String, key: String = "BY_IDEAL_PARTS", keyDecisionId: String? = null) = send(
        "/api/money/entrances/$entrance/tariff-versions",
        """{"decisionId":"$decisionId",${keyDecisionId?.let { "\"keyDecisionId\":\"$it\"," }.orEmpty()}"validFrom":"$from","lines":[{"stream":"MAINTENANCE","key":"$key","totalMinor":10000}]}""",
    )

    @Test
    fun `PM-FEE-003 a key other than per person rests on a running-cost split decision that states the parts that carried it`() {
        val entrance = entrance()
        val untyped = paperDecision(entrance, item = null)
        val typedOnly = paperDecision(entrance, item = """{"itemType":"RUNNING_COST_SPLIT"}""")
        for ((cited, from) in listOf(untyped to "2027-01", typedOnly to "2027-02")) {
            val refused = record(entrance, cited, from).andExpect(status().isConflict).andReturn().response.contentAsString
            assertThat(refused).contains("PM-FEE-003").contains(cited)
        }
        record(entrance, untyped, "2027-03", key = "PER_UNIT").andExpect(status().isConflict)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM money.tariff_version WHERE entrance_id = ?", Int::class.java, entrance)).isEqualTo(0)

        val carried = paperDecision(entrance)
        record(entrance, untyped, "2027-04", keyDecisionId = carried).andExpect(status().isCreated)   // the tariff on one decision, the key on another
        val basis = jdbc.queryForObject("SELECT basis::text FROM money.tariff_version WHERE entrance_id = ?", String::class.java, entrance)
        assertThat(basis).contains("\"splitKey\"").contains(carried).contains("RUNNING_COST_SPLIT@")
    }

    @Test
    fun `PM-FEE-002 per person needs no key decision, and a version before the law bound the split to a majority is recorded as before`() {
        val entrance = entrance()
        val untyped = paperDecision(entrance, item = null)
        record(entrance, untyped, "2027-01", key = "PER_PERSON").andExpect(status().isCreated)
        record(entrance, untyped, "2023-01").andExpect(status().isCreated)
        val bases = jdbc.queryForList("SELECT basis::text FROM money.tariff_version WHERE entrance_id = ?", String::class.java, entrance)
        assertThat(bases).hasSize(2).noneMatch { it.contains("splitKey") }
    }

    @Test
    fun `PM-FEE-012 a version recorded on a paper decision is read back with its decision and months, the later ending the earlier`() {
        val entrance = entrance()
        val decision = paperDecision(entrance)
        record(entrance, decision, "2027-01").andExpect(status().isCreated)
        record(entrance, decision, "2027-07").andExpect(status().isCreated)
        record(entrance, decision, "2027-07").andExpect(status().isConflict)

        val path = "/api/money/entrances/$entrance/tariff-versions"
        mvc.perform(get(path)).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].validFrom").value("2027-07"))
        mvc.perform(get(path).param("period", "2027-03")).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].validFrom").value("2027-01")).andExpect(jsonPath("$[0].decisionId").value(decision))
            .andExpect(jsonPath("$[0].lines[0].totalMinor").value(10000))
        mvc.perform(get(path).param("period", "2026-12")).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
    }

    @Test
    fun `PM-FEE-010 a version keeps the shop's multiple under its decision, and refuses a fraction or a flat's`() {
        val entrance = entrance()
        val made = send("/api/registry/entrances/$entrance/units", """{"units":[
            {"designation":"магазин","unitType":"SHOP","idealParts":"40.0000","businessUse":true},
            {"designation":"ап. 1","unitType":"FLAT","idealParts":"60.0000"}]}""").andExpect(status().isCreated).andReturn().response.contentAsString
        val (shop, flat) = json.readTree(made).get("unitIds").map { it.asText() }
        val decision = paperDecision(entrance, item = null)
        val multiple = zues.law.numberOn("BUSINESS_USE_MULTIPLIER_MIN", "2027-01-01").toInt()   // read, never typed
        fun version(from: String, unit: String, m: String) = send(
            "/api/money/entrances/$entrance/tariff-versions",
            """{"decisionId":"$decision","validFrom":"$from","lines":[{"stream":"MAINTENANCE","key":"PER_PERSON","rateMinor":450},{"stream":"REPAIR_FUND","key":"BY_IDEAL_PARTS","totalMinor":2000}],"businessMultiples":[{"unitId":"$unit","multiple":$m}]}""",
        )
        version("2027-02", shop, "$multiple.5").andExpect(status().isBadRequest)
        version("2027-02", flat, "$multiple").andExpect(status().isBadRequest)
        version("2027-02", shop, "$multiple").andExpect(status().isCreated)
            .andExpect(jsonPath("$.businessMultiples[0].unitId").value(shop)).andExpect(jsonPath("$.businessMultiples[0].multiple").value(multiple))
        mvc.perform(get("/api/money/entrances/$entrance/tariff-versions").param("period", "2027-03")).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].businessMultiples[0].multiple").value(multiple)).andExpect(jsonPath("$[0].decisionId").value(decision))
    }

    @Test
    fun `PM-SEC-004 the tariff versions are not emptied, and the rows remain`() {
        val entrance = entrance()
        record(entrance, paperDecision(entrance), "2027-01").andExpect(status().isCreated)
        org.assertj.core.api.Assertions.assertThatThrownBy { jdbc.execute("TRUNCATE money.tariff_version") }.isInstanceOf(org.springframework.dao.DataAccessException::class.java).hasMessageContaining("is not emptied")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM money.tariff_version WHERE entrance_id = ?", Int::class.java, entrance)).isEqualTo(1)
    }

    @Test
    fun `PM-FEE-012 a version on a made-up id or another entrance's decision is refused, and a stored one is never altered`() {
        val entrance = entrance()
        for (cited in listOf("GA-2027-1", UUID.randomUUID().toString(), paperDecision(entrance()))) {
            val refused = record(entrance, cited, "2027-01").andExpect(status().isBadRequest).andReturn().response.contentAsString
            assertThat(refused).contains(cited).contains("PM-FEE-012")
        }
        record(entrance, paperDecision(entrance), "2027-01").andExpect(status().isCreated)
        jdbc.update("UPDATE money.tariff_version SET valid_from = '2027-02-01' WHERE entrance_id = ?", entrance)
        jdbc.update("DELETE FROM money.tariff_version WHERE entrance_id = ?", entrance)
        assertThat(jdbc.queryForObject("SELECT valid_from FROM money.tariff_version WHERE entrance_id = ?", LocalDate::class.java, entrance))
            .isEqualTo(LocalDate.of(2027, 1, 1))
    }

    @Test
    fun `PM-FUND-002 a version keeps its basis, its hash and the versions that read it — checked against the law's floor in force`() {
        val entrance = entrance()
        send("/api/registry/entrances/$entrance/units", """{"units":[
            {"designation":"ап. 1","unitType":"FLAT","idealParts":"40.0000"},
            {"designation":"ап. 2","unitType":"FLAT","idealParts":"60.0000"}]}""").andExpect(status().isCreated)
        val floor = zues.law.fundFloorOn("2027-01-01")!!                                   // the law's row, never typed
        fun version(from: String, fundMinor: Long) = send(
            "/api/money/entrances/$entrance/tariff-versions",
            """{"decisionId":"${paperDecision(entrance)}","validFrom":"$from","lines":[{"stream":"REPAIR_FUND","key":"BY_IDEAL_PARTS","totalMinor":$fundMinor}]}""",
        )
        version("2027-01", 1_000).andExpect(status().isBadRequest)                           // 40% of 10.00 is below the floor
            .andExpect(jsonPath("$.floorMinor").value(floor.floorMinor)).andExpect(jsonPath("$.minimumWageMinor").value(floor.minimumWage.value.toLong()))
        version("2027-01", 2_000).andExpect(status().isCreated)                              // 40% of 20.00 meets it
        val row = jdbc.queryForMap("SELECT basis::text AS basis, basis_hash, law_version, engine_version FROM money.tariff_version WHERE entrance_id = ?", entrance)
        val checked = json.readTree(row["basis"] as String).get("fundFloor")
        assertThat(checked.get("checked").asBoolean()).isTrue()
        assertThat(checked.get("floorMinor").asLong()).isEqualTo(floor.floorMinor)
        assertThat(checked.get("minimumWage").get("source").asText()).isEqualTo(floor.minimumWage.source)
        assertThat(row["basis_hash"]).isEqualTo(BasisJson.hash(row["basis"] as String))   // as stored (FEE-15, PM-LAW-007)
        assertThat(listOf(row["law_version"], row["engine_version"])).containsExactly(zues.law.CATALOGUE_VERSION, zues.law.ENGINE_VERSION)
    }
}
