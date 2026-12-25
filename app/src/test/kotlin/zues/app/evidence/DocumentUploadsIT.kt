package zues.app.evidence

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.app.registry.AssignTitle
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID

/**
 * Documents over HTTP against real PostgreSQL (EVD-01): uploaded typed, versioned, with their paper original or their
 * capture time; listed and read back as stored; a resident stores only a defect photo and reads only their own, and
 * reports a defect with it. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DocumentUploadsIT {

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
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private class Entrance(val id: UUID, val owner: String, val neighbour: String, val manager: String, val controller: String, val stranger: String) {
        val base = "/api/evidence/entrances/$id/documents"
    }

    private fun entrance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 13", "Г", "GA")).entranceId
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
        }.second
        return Entrance(entrance, owner("Иван Петров", flat1), owner("Георги Стоянов", flat2), office("BM", "Мария Иванова"), office("CTL", "Петър Колев"), login("Анна Тодорова").second)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun upload(login: String, e: Entrance, bytes: ByteArray, mediaType: String, vararg params: Pair<String, String>): ResultActions {
        val request = multipart(e.base).file(MockMultipartFile("file", "f", mediaType, bytes))
        params.forEach { (k, v) -> request.param(k, v) }
        return mvc.perform(request.with(signed(login)))
    }

    private fun id(r: ResultActions) = r.andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')

    @Test
    fun `PM-DOC-001 an upload is stored with its content hash, author, time and entity, and a re-upload is a new version`() {
        val e = entrance()
        val ref = "assembly:${UUID.randomUUID()}"
        val bytes = "покана".toByteArray()
        val first = id(
            upload(e.manager, e, bytes, "application/pdf", "kind" to "NOTICE", "entityRef" to ref).andExpect(status().isCreated)
                .andExpect(jsonPath("$.contentHash").value(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))))
                .andExpect(jsonPath("$.entityRef").value(ref)).andExpect(jsonPath("$.versionNo").value(1)).andExpect(jsonPath("$.storedAt").exists()),
        )
        upload(e.manager, e, "покана 2".toByteArray(), "application/pdf", "kind" to "NOTICE", "entityRef" to ref, "supersedes" to first)
            .andExpect(status().isCreated).andExpect(jsonPath("$.versionNo").value(2)).andExpect(jsonPath("$.supersedes").value(first))
        upload(e.manager, e, "покана 3".toByteArray(), "application/pdf", "kind" to "NOTICE", "entityRef" to ref, "supersedes" to first).andExpect(status().isConflict)
        mvc.perform(get(e.base).param("entityRef", ref).with(signed(e.controller))).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))
        mvc.perform(get("${e.base}/$first/content").with(signed(e.manager))).andExpect(status().isOk).andExpect(content().bytes(bytes))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
        upload(e.manager, e, bytes, "text/html", "kind" to "NOTICE", "entityRef" to ref).andExpect(status().isBadRequest)
        upload(e.stranger, e, bytes, "application/pdf", "kind" to "NOTICE", "entityRef" to ref).andExpect(status().isForbidden)
        mvc.perform(get(e.base).with(signed(e.stranger))).andExpect(status().isForbidden)
    }

    @Test
    fun `PM-DOC-008 an upload carries its validation report whole or not at all, and it is read back as sent`() {
        val e = entrance()
        val ref = "assembly:${UUID.randomUUID()}"
        val report = "<report>TOTAL-PASSED</report>".toByteArray()
        fun signedUpload(login: String, vararg params: Pair<String, String>): ResultActions {
            val request = multipart(e.base).file(MockMultipartFile("file", "f", "application/pdf", byteArrayOf(8)))
                .file(MockMultipartFile("signatureReport", "r", "application/xml", report))
            (listOf("kind" to "NOTICE", "entityRef" to ref) + params).forEach { (k, v) -> request.param(k, v) }
            return mvc.perform(request.with(signed(login)))
        }
        val facts = arrayOf("signatureValidator" to "Валидатор ООД", "signatureValidatedAt" to "2026-10-22T14:00:00Z", "signatureResult" to "TOTAL-PASSED")
        signedUpload(e.manager, facts[0], facts[1]).andExpect(status().isBadRequest)
        upload(e.manager, e, byteArrayOf(8), "application/pdf", "kind" to "NOTICE", "entityRef" to ref, facts[0]).andExpect(status().isBadRequest)
        val stored = id(
            signedUpload(e.manager, *facts).andExpect(status().isCreated).andExpect(jsonPath("$.signatureReport.result").value("TOTAL-PASSED"))
                .andExpect(jsonPath("$.signatureReport.contentHash").value(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(report)))),
        )
        mvc.perform(get("${e.base}/$stored/signature-report").with(signed(e.controller))).andExpect(status().isOk).andExpect(content().bytes(report))
        mvc.perform(get("${e.base}/$stored/signature-report").with(signed(e.owner))).andExpect(status().isNotFound)
        mvc.perform(get("${e.base}/$stored/signature-report").with(signed(e.stranger))).andExpect(status().isForbidden)
    }

    @Test
    fun `PM-DOC-002 an untyped upload is not accepted`() {
        val e = entrance()
        val ref = "assembly:${UUID.randomUUID()}"
        upload(e.manager, e, byteArrayOf(1), "application/pdf", "entityRef" to ref).andExpect(status().isBadRequest)
        upload(e.manager, e, byteArrayOf(1), "application/pdf", "kind" to "OTHER", "entityRef" to ref).andExpect(status().isBadRequest)
        mvc.perform(get(e.base).param("kind", "OTHER").with(signed(e.manager))).andExpect(status().isBadRequest)
    }

    @Test
    fun `PM-DOC-007 a protocol is uploaded only with its archive location and custodian`() {
        val e = entrance()
        val ref = "assembly:${UUID.randomUUID()}"
        upload(e.manager, e, byteArrayOf(2), "application/pdf", "kind" to "PROTOCOL", "entityRef" to ref).andExpect(status().isBadRequest)
        upload(e.manager, e, byteArrayOf(2), "application/pdf", "kind" to "PROTOCOL", "entityRef" to ref, "paperLocation" to "архивът на УС")
            .andExpect(status().isBadRequest)
        upload(e.manager, e, byteArrayOf(2), "application/pdf", "kind" to "PROTOCOL", "entityRef" to ref, "paperLocation" to "архивът на УС", "paperCustodian" to "председателят")
            .andExpect(status().isCreated).andExpect(jsonPath("$.paperOriginal.location").value("архивът на УС"))
    }

    @Test
    fun `PM-DOC-009 a defect photo keeps its capture time and its original bytes, unmodified`() {
        val e = entrance()
        val photo = byteArrayOf(-1, -40, -1, -32, 1, 2, 3)   // a JPEG's first bytes: returned exactly as uploaded
        val captured = "2026-12-24T08:30:00Z"
        upload(e.owner, e, photo, "image/jpeg", "kind" to "DEFECT_PHOTO").andExpect(status().isBadRequest)   // no capture time
        upload(e.owner, e, photo, "application/pdf", "kind" to "DEFECT_PHOTO", "capturedAt" to captured).andExpect(status().isBadRequest)
        val id = id(upload(e.owner, e, photo, "image/jpeg", "kind" to "DEFECT_PHOTO", "capturedAt" to captured).andExpect(status().isCreated)
            .andExpect(jsonPath("$.photoMetadata.capturedAt").value(captured)).andExpect(jsonPath("$.entityRef").value("entrance:${e.id}")))
        mvc.perform(get("${e.base}/$id/content").with(signed(e.owner))).andExpect(status().isOk)
            .andExpect(content().contentType("image/jpeg")).andExpect(content().bytes(photo))
    }

    private fun protocol(login: String, e: Entrance, kind: String, breach: String?): ResultActions {
        val request = multipart(e.base).file(MockMultipartFile("file", "f", "application/pdf", "протокол".toByteArray()))
        breach?.let { request.file(MockMultipartFile("breach", "", "application/json", it.toByteArray())) }
        return mvc.perform(request.param("kind", kind).with(signed(login)))
    }

    private fun breachBy(party: UUID) =
        """{"partyId":"$party","description":"Преградено стълбище","occurredAt":"2026-12-20T18:00:00Z","location":"етаж 2"}"""

    private fun partyIn(e: Entrance) = ownership.registerParty(RegisterParty(e.id, "Нарушител Тестов"))

    @Test
    fun `PM-DOC-004 a constative protocol is uploaded only with the person, the breach, the time and date and the place`() {
        val e = entrance()
        val complete = breachBy(partyIn(e))
        protocol(e.manager, e, "CONSTATIVE_PROTOCOL", null).andExpect(status().isBadRequest)
        for (element in listOf("partyId", "description", "occurredAt", "location")) {
            val missing = complete.replace("\"$element\"", "\"x\"")
            protocol(e.manager, e, "CONSTATIVE_PROTOCOL", missing).andExpect(status().isBadRequest)
        }
        protocol(e.manager, e, "NOTICE", complete).andExpect(status().isBadRequest)
        protocol(e.owner, e, "CONSTATIVE_PROTOCOL", complete).andExpect(status().isForbidden)
        protocol(e.manager, e, "CONSTATIVE_PROTOCOL", complete).andExpect(status().isCreated)
            .andExpect(jsonPath("$.breach.description").value("Преградено стълбище")).andExpect(jsonPath("$.breach.location").value("етаж 2"))
    }

    @Test
    fun `PM-MNT-011 a violation is confirmed by a constative protocol uploaded over HTTP`() {
        val e = entrance()
        val photo = id(upload(e.manager, e, byteArrayOf(5), "image/png", "kind" to "DEFECT_PHOTO", "capturedAt" to "2026-12-20T08:30:00Z").andExpect(status().isCreated))
        val protocol = id(protocol(e.manager, e, "CONSTATIVE_PROTOCOL", breachBy(partyIn(e))).andExpect(status().isCreated))
        val violations = "/api/maintenance/entrances/${e.id}/violations"
        val violation = mvc.perform(
            post(violations).with(signed(e.manager)).contentType(MediaType.APPLICATION_JSON)
                .content("""{"kind":"SEIZURE_OF_COMMON_PARTS","description":"Преградено стълбище","observedOn":"${today.minusDays(1)}","photoDocumentIds":["$photo"]}"""),
        ).andExpect(status().is2xxSuccessful).andReturn().response.contentAsString.substringAfter("\"violationId\":\"").substringBefore('"')
        mvc.perform(
            post("$violations/$violation/steps").with(signed(e.manager)).contentType(MediaType.APPLICATION_JSON)
                .content("""{"status":"CONFIRMED","on":"$today","protocolDocumentId":"$protocol"}"""),
        ).andExpect(status().is2xxSuccessful).andExpect(jsonPath("$.status").value("CONFIRMED"))
    }

    @Test
    fun `PM-MNT-014 a resident uploads a defect photo, reads only their own, and reports a defect with it`() {
        val e = entrance()
        val captured = "2026-12-24T08:30:00Z"
        upload(e.owner, e, byteArrayOf(9), "application/pdf", "kind" to "NOTICE", "entityRef" to "entrance:${e.id}").andExpect(status().isForbidden)
        upload(e.owner, e, byteArrayOf(9), "image/png", "kind" to "DEFECT_PHOTO", "capturedAt" to captured, "entityRef" to "assembly:${UUID.randomUUID()}").andExpect(status().isBadRequest)
        upload(e.stranger, e, byteArrayOf(9), "image/png", "kind" to "DEFECT_PHOTO", "capturedAt" to captured).andExpect(status().isForbidden)
        val mine = id(upload(e.owner, e, byteArrayOf(9), "image/png", "kind" to "DEFECT_PHOTO", "capturedAt" to captured).andExpect(status().isCreated))
        val theirs = id(upload(e.neighbour, e, byteArrayOf(8), "image/png", "kind" to "DEFECT_PHOTO", "capturedAt" to captured).andExpect(status().isCreated))
        upload(e.manager, e, byteArrayOf(7), "application/pdf", "kind" to "CERTIFICATE", "entityRef" to "entrance:${e.id}").andExpect(status().isCreated)

        mvc.perform(get(e.base).with(signed(e.owner))).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(mine))
        mvc.perform(get("${e.base}/$theirs/content").with(signed(e.owner))).andExpect(status().isNotFound)
        mvc.perform(get(e.base).param("kind", "DEFECT_PHOTO").with(signed(e.manager))).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))

        val report = mvc.perform(
            post("/api/maintenance/entrances/${e.id}/defect-reports").with(signed(e.owner)).contentType(MediaType.APPLICATION_JSON)
                .content("""{"commonPart":"Стълбище","description":"Счупено стъкло","photoDocumentIds":["$mine"]}"""),
        ).andExpect(status().isOk).andExpect(jsonPath("$.status").value("REPORTED")).andReturn().response.contentAsString
        assertThat(report).contains(mine)
    }
}
