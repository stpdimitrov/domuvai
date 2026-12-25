package zues.app.evidence

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * The case file end to end against real PostgreSQL (Rule: PM-DOC-006, PM-SEC-004): one call bundles a matter's documents
 * oldest first with an index, and the export is entered in the access log. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class CaseFileIT {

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
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var documents: Documents

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun MockHttpServletRequestBuilder.by(subject: String) = with(jwt().jwt { it.subject(subject).issuer(realm) })
    private fun sha(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private class Fixture(val entrance: UUID, val unit: String, val manager: String, val managerParty: UUID, val stranger: String, val ids: List<UUID>)

    /** An entrance whose debtor flat has two documents, a manager in office, and a party who holds no role. */
    private fun entrance(): Fixture {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 5", "Б", "GA")).entranceId
        val unitId = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 7", "APARTMENT", idealParts = "100.0000"))).first()
        val tag = UUID.randomUUID().toString().take(8)
        val manager = ownership.registerParty(RegisterParty(entrance, "Мария Иванова")).also { logins.tie(realm, "manager-$tag", it) }
        val stranger = ownership.registerParty(RegisterParty(entrance, "Петър Петров")).also { logins.tie(realm, "stranger-$tag", it) }
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, 'BM', ?, ?, ?)",
            UUID.randomUUID(), entrance, manager, today, today.plusYears(1),
        )
        val unit = "unit:$unitId"
        val ids = EntranceScope.within(EntranceScope.of(entrance)) {
            listOf("покана", "заявление по чл. 410").map { documents.store(StoreDocument(entrance, unit, if (it == "покана") "NOTICE" else "FILING", "application/pdf", it.toByteArray(), manager)).id }
        }
        return Fixture(entrance, unit, "manager-$tag", manager, "stranger-$tag", ids)
    }

    @Test
    fun `PM-DOC-006 export case file for arrears - one zip of the debtor's documents oldest first with an index, the export logged`() {
        val f = entrance()
        val result = mvc.perform(post("/api/evidence/entrances/${f.entrance}/case-files").param("matter", "ARREARS").param("entityRef", f.unit).by(f.manager))
            .andExpect(status().isOk).andExpect(header().string("Content-Type", "application/zip")).andReturn()
        val archive = result.response.contentAsByteArray
        val files = ZipInputStream(ByteArrayInputStream(archive)).use { z -> generateSequence { z.nextEntry }.map { it.name to z.readAllBytes() }.toList() }
        assertThat(files.map { it.first }).containsExactly("000-index.csv", "001-$today-notice-v1.pdf", "002-$today-filing-v1.pdf")
        assertThat(String(files[2].second)).isEqualTo("заявление по чл. 410")
        assertThat(String(files[0].second)).contains("${f.ids[0]},001-$today-notice-v1.pdf,${sha("покана".toByteArray())}")

        // Rule: PM-SEC-004 — the export is personal-data access: entered, and kept as entered
        val row = jdbc.queryForMap("SELECT * FROM evidence.case_file_export WHERE entrance_id = ?", f.entrance)
        assertThat(row["matter"]).isEqualTo("ARREARS"); assertThat(row["entity_ref"]).isEqualTo(f.unit)
        assertThat(row["exported_by"]).isEqualTo(f.managerParty); assertThat(row["login_subject"]).isEqualTo(f.manager)
        assertThat(row["rule_id"]).isEqualTo("PM-MNT-001")
        assertThat(row["content_hash"]).isEqualTo(sha(archive)); assertThat(row["index_hash"]).isEqualTo(sha(files[0].second))
        assertThat((row["document_ids"] as java.sql.Array).array as Array<*>).containsExactly(*f.ids.toTypedArray())
        assertThatThrownBy { jdbc.update("DELETE FROM evidence.case_file_export WHERE entrance_id = ?", f.entrance) }.hasStackTraceContaining("neither changed nor removed")
    }

    @Test
    fun `PM-DOC-006 export case file for expulsion - refused to one without the role, nothing to bundle is a 404, neither logged`() {
        val f = entrance()
        mvc.perform(post("/api/evidence/entrances/${f.entrance}/case-files").param("matter", "EXPULSION").param("entityRef", f.unit).by(f.stranger))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-MNT-001"))
        mvc.perform(post("/api/evidence/entrances/${f.entrance}/case-files").param("matter", "EXPULSION").param("entityRef", "unit:${UUID.randomUUID()}").by(f.manager))
            .andExpect(status().isNotFound)
        mvc.perform(post("/api/evidence/entrances/${f.entrance}/case-files").param("matter", "EXPULSION").param("entityRef", "unit:7").by(f.manager))
            .andExpect(status().isBadRequest)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM evidence.case_file_export WHERE entrance_id = ?", Long::class.java, f.entrance)).isZero()
        mvc.perform(post("/api/evidence/entrances/${f.entrance}/case-files").param("matter", "EXPULSION").param("entityRef", f.unit).by(f.manager))
            .andExpect(status().isOk)
        assertThat(jdbc.queryForObject("SELECT matter FROM evidence.case_file_export WHERE entrance_id = ?", String::class.java, f.entrance)).isEqualTo("EXPULSION")
    }
}
