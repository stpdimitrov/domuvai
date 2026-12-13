package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.app.evidence.Documents
import zues.app.evidence.StoreDocument
import java.time.LocalDate
import java.util.UUID

/** A closed complex's management contract end to end against real PostgreSQL: HTTP → service → the table. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ManagementContractIT {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var documents: Documents
    @Autowired lateinit var port: ClosedComplexContracts

    private fun entrance(form: String): Pair<UUID, UUID> {
        val id = registry.registerEntrance(RegisterEntrance("ул. Витоша ${UUID.randomUUID()}", "А", form, null)).entranceId
        val author = ownership.registerParty(RegisterParty(id, "Строител ЕООД"))
        return id to documents.store(StoreDocument(id, "entrance:$id", "CERTIFICATE", "application/pdf", "договор".toByteArray(), author)).id
    }

    private fun post(entranceId: UUID, body: Map<String, Any?>) = mvc.perform(
        post("/api/registry/entrances/$entranceId/management-contracts").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)),
    ).andReturn().response

    @Test
    fun `PM-ORG-006 a closed complex's contract is stored with its copy's hash, other forms are a 409, and a record is never edited`() {
        val (closed, document) = entrance("CLOSED_COMPLEX")
        val first = post(closed, mapOf("notaryDeed" to "нот. акт № 12", "deedDate" to "2026-03-02", "documentId" to document))
        assertThat(first.status).isEqualTo(201)
        val firstId = json.readTree(first.contentAsByteArray)["id"].asText()
        assertThat(json.readTree(first.contentAsByteArray)["documentHash"].asText()).matches("[0-9a-f]{64}")
        assertThat(post(closed, mapOf("notaryDeed" to "нот. акт № 12", "deedDate" to "2026-03-02", "documentId" to document)).status).isEqualTo(409)

        val (ga, gaDocument) = entrance("GA")
        assertThat(post(ga, mapOf("notaryDeed" to "нот. акт № 1", "deedDate" to "2026-03-02", "documentId" to gaDocument)).status).isEqualTo(409)

        assertThat(jdbc.update("UPDATE registry.management_contract SET notary_deed = 'x'")).isZero()
        assertThat(jdbc.update("DELETE FROM registry.management_contract")).isZero()
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.management_contract") }.hasMessageContaining("not emptied")
        val listed = json.readTree(mvc.perform(get("/api/registry/entrances/$closed/management-contracts")).andReturn().response.contentAsByteArray)
        assertThat(listed.map { it["id"].asText() to it["notaryDeed"].asText() }).containsExactly(firstId to "нот. акт № 12")
    }

    @Test
    fun `PM-ORG-007 the entry reference is stored and the published port reads the contract registered from its entry date`() {
        val (closed, document) = entrance("CLOSED_COMPLEX")
        val first = post(closed, mapOf("notaryDeed" to "нот. акт № 7", "deedDate" to "2026-03-02", "documentId" to document))
        val firstId = json.readTree(first.contentAsByteArray)["id"].asText()
        assertThat(port.standing(closed, LocalDate.parse("2026-05-01"))).isEqualTo(ContractStanding.UNREGISTERED)

        val entered = post(closed, mapOf(
            "notaryDeed" to "нот. акт № 7", "deedDate" to "2026-03-02", "entryReference" to "вх. рег. № 1234/2026",
            "entryDate" to "2026-04-10", "documentId" to document, "supersedes" to firstId,
        ))
        assertThat(entered.status).isEqualTo(201)
        assertThat(jdbc.queryForObject("SELECT entry_reference FROM registry.management_contract WHERE supersedes = ?::uuid", String::class.java, firstId))
            .isEqualTo("вх. рег. № 1234/2026")
        assertThat(port.standing(closed, LocalDate.parse("2026-04-09"))).isEqualTo(ContractStanding.UNREGISTERED)
        assertThat(port.standing(closed, LocalDate.parse("2026-04-10"))).isEqualTo(ContractStanding.REGISTERED)
        assertThat(post(closed, mapOf("notaryDeed" to "нот. акт № 7", "deedDate" to "2026-03-02", "entryReference" to "вх. № 1", "documentId" to document, "supersedes" to firstId)).status)
            .isEqualTo(400)
    }
}
