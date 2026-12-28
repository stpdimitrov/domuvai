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
import java.util.UUID
import zues.app.SharedPostgres

private const val AS_REALM_IT = "https://id.example.test/realms/domuvai"

/** The association's founding agreement over HTTP on a real Postgres, weighed through the registry's port (PM-GOV-011, PM-GOV-013). Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$AS_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-as"])
@AutoConfigureMockMvc
class AssociationIT {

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
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var documents: zues.app.evidence.Documents
    @Autowired lateinit var keys: zues.app.Keyring

    private fun admin() = jwt().jwt { it.subject("operator-as").issuer(AS_REALM_IT) }
    private fun record(entrance: UUID, founders: List<UUID>) = mvc.perform(
        post("/api/identity/entrances/$entrance/association").contentType(MediaType.APPLICATION_JSON).with(admin()).content(
            """{"name":"Сдружение Изгрев","seat":"София","purpose":"обновяване","decisionOrder":"с мнозинство","agreedOn":"2026-10-01",
               "bodies":[{"name":"Управителен съвет","composition":"трима","mandate":"управлява"}],"founders":[${founders.joinToString(",") { "\"$it\"" }}]}""",
        ),
    )

    @Test
    fun `PM-GOV-011 PM-GOV-013 PM-REG-005 founders short of the threshold store nothing, at it the agreement is stored and read back with its BULSTAT, and never changed`() {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Изгрев 5") }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'ASSOCIATION')", it, condominium) }
        keys.provision(entrance)                                    // written past the registry: its key too (PM-SEC-010)
        // the four units in one statement: the entrance's ideal parts sum to 100 at every commit (PM-ORG-002)
        val parts = listOf("40", "26.99", "0.01", "33")
        val parties = parts.map { UUID.randomUUID().also { p -> jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, 'Собственик')", p, entrance) } }
        val units = parts.map { UUID.randomUUID() }
        jdbc.update(
            "INSERT INTO registry.unit (id, entrance_id, designation, unit_type, ideal_parts_pct) VALUES " + parts.indices.joinToString(", ") { "(?, ?, ?, 'APARTMENT', ${parts[it]})" },
            *parts.indices.flatMap { listOf(units[it], entrance, "ап. ${it + 1}") }.toTypedArray(),
        )
        parts.indices.forEach {
            jdbc.update("INSERT INTO registry.title (id, entrance_id, unit_id, party_id, title_role, share, valid_from) VALUES (gen_random_uuid(), ?, ?, ?, 'OWN', 1, '2026-01-01')", entrance, units[it], parties[it])
        }
        val (a, b, c) = parties

        mvc.perform(get("/api/identity/entrances/$entrance/association").with(admin())).andExpect(status().isNoContent)
        record(entrance, listOf(a, b)).andExpect(status().isUnprocessableEntity).andExpect(jsonPath("$.rule").value("PM-GOV-011"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.association_agreement", Long::class.java)).isEqualTo(0)

        record(entrance, listOf(a, b, c)).andExpect(status().isOk).andExpect(jsonPath("$.foundersPct").value(67))
        mvc.perform(get("/api/identity/entrances/$entrance/association").with(admin())).andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value("Сдружение Изгрев")).andExpect(jsonPath("$.seat").value("София"))
            .andExpect(jsonPath("$.purpose").value("обновяване")).andExpect(jsonPath("$.decisionOrder").value("с мнозинство"))
            .andExpect(jsonPath("$.bodies[0].composition").value("трима")).andExpect(jsonPath("$.bodies[0].mandate").value("управлява"))
            .andExpect(jsonPath("$.founders.length()").value(3)).andExpect(jsonPath("$.lawVersion").exists())
        record(entrance, listOf(a, b, c)).andExpect(status().isConflict)
        // Rule: PM-LAW-007 — the stored basis, as stored, is the text its hash was taken over
        assertThat(jdbc.queryForObject("SELECT encode(sha256(convert_to(basis::text, 'UTF8')), 'hex') = basis_hash FROM identity_org.association_agreement WHERE entrance_id = ?", Boolean::class.java, entrance)).isTrue()
        bulstatThenGrantStanding(entrance)
        agreementDocument(entrance, a)

        assertThatThrownBy { jdbc.update("UPDATE identity_org.association_agreement SET name = 'друго' WHERE entrance_id = ?", entrance) }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.update("DELETE FROM identity_org.association_founder") }.isInstanceOf(DataAccessException::class.java)
    }

    // Rule: PM-GOV-013
    private fun agreementDocument(entrance: UUID, managerParty: UUID) {
        val generate = post("/api/identity/entrances/$entrance/association/document")
        mvc.perform(generate.with(admin())).andExpect(status().isForbidden)                       // the administrator authors no document
        val tag = UUID.randomUUID().toString().take(8)
        logins.tie(AS_REALM_IT, "manager-$tag", managerParty)
        jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'BM', ?, '2026-01-01', '2099-01-01')", entrance, managerParty)
        val manager = jwt().jwt { it.subject("manager-$tag").issuer(AS_REALM_IT) }
        val hash = mvc.perform(post("/api/identity/entrances/$entrance/association/document").with(manager)).andExpect(status().isCreated)
            .andExpect(jsonPath("$.stored").value(true)).andReturn().response.contentAsString.substringAfter("\"contentHash\":\"").substringBefore("\"")
        mvc.perform(post("/api/identity/entrances/$entrance/association/document").with(manager)).andExpect(status().isOk).andExpect(jsonPath("$.contentHash").value(hash))
        val row = jdbc.queryForMap(
            "SELECT d.id, d.kind, d.content_hash, d.author_party_id FROM evidence.document d WHERE d.entrance_id = ?", entrance,
        )
        val bytes = documents.content(entrance, row["id"] as UUID)!!     // the file is stored sealed (PM-SEC-010): read through evidence's API
        row["text"] = String(bytes, Charsets.UTF_8)
        row["taken"] = jdbc.queryForObject("SELECT encode(sha256(?), 'hex')", String::class.java, bytes)
        assertThat(row["kind"]).isEqualTo("ASSOCIATION_AGREEMENT"); assertThat(row["content_hash"]).isEqualTo(hash); assertThat(row["taken"]).isEqualTo(hash)
        assertThat(row["author_party_id"]).isEqualTo(managerParty)
        assertThat(row["text"] as String).contains("Наименование: Сдружение Изгрев", "Седалище: София", "Цел: обновяване", "Ред за вземане на решения: с мнозинство", "Състав: трима", "Мандат: управлява")
    }

    private fun bulstat(entrance: UUID, code: String, on: String, ref: String) = mvc.perform(
        post("/api/identity/entrances/$entrance/association/bulstat").contentType(MediaType.APPLICATION_JSON).with(admin())
            .content("""{"code":"$code","registeredOn":"$on","authorityRef":"$ref"}"""),
    )

    // Rule: PM-REG-005
    private fun bulstatThenGrantStanding(entrance: UUID) {
        mvc.perform(get("/api/identity/entrances/$entrance/association").with(admin()))
            .andExpect(jsonPath("$.applicantEligible").value(false)).andExpect(jsonPath("$.applicantIneligibleReason").value(org.hamcrest.Matchers.containsString("PM-REG-005")))
        bulstat(entrance, "176177845", "2026-10-05", "АВ 1").andExpect(status().isBadRequest)
        bulstat(entrance, "176177844", "2026-10-05", "АВ 1").andExpect(status().isOk)
        bulstat(entrance, "100000086", "2026-10-06", "АВ 2").andExpect(status().isOk)
        mvc.perform(get("/api/identity/entrances/$entrance/association").with(admin()))
            .andExpect(jsonPath("$.bulstat.code").value("100000086")).andExpect(jsonPath("$.bulstat.authorityRef").value("АВ 2"))
            .andExpect(jsonPath("$.applicantEligible").value(true))
        assertThatThrownBy { jdbc.update("UPDATE identity_org.association_bulstat SET code = '176177844'") }.isInstanceOf(DataAccessException::class.java)
    }
}
