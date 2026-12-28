package zues.app.registry

import zues.app.Keyring
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private const val MUN_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * SEC-MUN over HTTP on a real Postgres: the manager records the municipality's access, and the municipality reads the
 * adopted ЗМДТ statement of users of that entrance — and nothing else, nowhere else, never past its last day. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$MUN_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode="])
@AutoConfigureMockMvc
class MunicipalExportIT {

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
    @Autowired lateinit var keyring: Keyring
    @Autowired lateinit var logins: Logins
    @MockitoBean lateinit var decisions: BindingDecisions

    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))
    private val year = 2027

    private class Place(val entrance: UUID, val manager: String, val controller: String)

    private fun system(work: () -> Unit) = EntranceScope.within(EntranceScope.System("test: the municipal export")) { work() }

    private fun party(entrance: UUID, name: String, subject: String): UUID = UUID.randomUUID().also {
        system { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, entrance, name) }
        logins.tie(MUN_REALM_IT, subject, it)
    }

    /** An entrance with a manager, a controller, one flat of two occupants, and a statement for [year] adopted. */
    private fun place(): Place {
        val tag = UUID.randomUUID().toString()
        val entrance = UUID.randomUUID()
        system {
            val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Общинска 1')", it) }
            jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", entrance, condominium)
            keyring.provision(entrance)
            val unit = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.unit (id, entrance_id, designation, unit_type, ideal_parts_pct) VALUES (?, ?, 'ап. 1', 'APARTMENT', 0)", it, entrance) }
            repeat(2) { jdbc.update("INSERT INTO registry.household_member (id, entrance_id, unit_id, valid_from) VALUES (?, ?, ?, '2020-01-01')", UUID.randomUUID(), entrance, unit) }
        }
        val place = Place(entrance, "manager-$tag", "controller-$tag")
        for ((body, subject) in listOf("BM" to place.manager, "CTL" to place.controller)) {
            val p = party(entrance, "Мандат $body", subject)
            system {
                jdbc.update(
                    "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), entrance, body, p, today.minusMonths(1), today.plusMonths(11),
                )
            }
        }
        val decision = UUID.randomUUID()
        whenever(decisions.of(any())).thenReturn(emptyList())
        whenever(decisions.of(entrance)).thenReturn(listOf(BindingDecision(decision, today.minusDays(1), "ЗМДТ", DecisionSource.PAPER, true, true)))
        mvc.perform(post("/api/registry/entrances/$entrance/zmdt-statements").by(place.manager).json("""{"year":$year,"asOf":"${today.minusDays(1)}","decisionId":"$decision"}"""))
            .andExpect(status().isCreated)
        return place
    }

    /** A municipality's party in [entrance], tied to a login of its own: the party and the login's subject. */
    private fun municipality(entrance: UUID, name: String): Pair<UUID, String> = "mun-${UUID.randomUUID()}".let { party(entrance, name, it) to it }

    private fun MockHttpServletRequestBuilder.by(subject: String) = with(jwt().jwt { it.subject(subject).issuer(MUN_REALM_IT) })
    private fun MockHttpServletRequestBuilder.json(body: String) = contentType(MediaType.APPLICATION_JSON).content(body)

    private fun grant(p: Place, party: UUID, from: LocalDate, lastDay: LocalDate? = null, by: String = p.manager) = mvc.perform(
        post("/api/identity/entrances/${p.entrance}/municipal-access").by(by)
            .json("""{"partyId":"$party","validFrom":"$from"${lastDay?.let { ""","lastDay":"$it"""" } ?: ""}}"""),
    )

    private fun statement(p: Place, subject: String) = mvc.perform(get("/api/registry/entrances/${p.entrance}/zmdt-statements/$year").by(subject))

    @Test
    fun `PM-REG-006 the municipality the manager gave access reads the adopted statement of users and nothing else`() {
        val p = place()
        val (municipality, subject) = municipality(p.entrance, "Столична община")
        statement(p, subject).andExpect(status().isForbidden)

        grant(p, municipality, today.minusDays(3)).andExpect(status().isCreated)
        statement(p, subject).andExpect(status().isOk)
            .andExpect(jsonPath("$.adopted[0].lines[0].designation").value("ап. 1"))
            .andExpect(jsonPath("$.adopted[0].totalOccupants").value(2))

        // the export is a read of the book's counts by an outside party: on the book's access log, served to that party
        system {
            assertThat(jdbc.queryForList("SELECT outcome FROM registry.book_access WHERE entrance_id = ? AND actor = ? AND kind = 'HEADCOUNT_READ'", String::class.java, p.entrance, municipality))
                .containsExactly("SERVED")
        }

        // the draft, the book and every other read are refused
        mvc.perform(get("/api/registry/entrances/${p.entrance}/zmdt-statements/draft").param("asOf", today.toString()).by(subject)).andExpect(status().isForbidden)
        mvc.perform(get("/api/registry/entrances/${p.entrance}/container-applications").by(subject)).andExpect(status().isForbidden)
        mvc.perform(get("/api/identity/entrances/${p.entrance}/staff-assignments").by(subject)).andExpect(status().isForbidden)

        // another entrance's statement is not the municipality's to read
        val other = place()
        statement(other, subject).andExpect(status().isForbidden)
    }

    @Test
    fun `PM-SEC-001 MUN is held only while the manager's record is in force, and only the manager or the board records it`() {
        val p = place()
        val (lapsed, lapsedSubject) = municipality(p.entrance, "Община — минал достъп")
        grant(p, lapsed, today.minusMonths(2), lastDay = today.minusDays(1)).andExpect(status().isCreated)
        statement(p, lapsedSubject).andExpect(status().isForbidden)

        // an access ended by a row of its own: refused from the next day, and the end is recorded once
        val (ended, endedSubject) = municipality(p.entrance, "Община — прекратен достъп")
        val id = grant(p, ended, today.minusMonths(1)).andExpect(status().isCreated).andReturn().response.contentAsString.substringAfter("\"accessId\":\"").substringBefore('"')
        statement(p, endedSubject).andExpect(status().isOk)
        val end = { day: LocalDate -> mvc.perform(post("/api/identity/entrances/${p.entrance}/municipal-access/$id/end").by(p.manager).json("""{"lastDay":"$day"}""")) }
        end(today.minusDays(1)).andExpect(status().isOk)
        statement(p, endedSubject).andExpect(status().isForbidden)
        end(today.minusDays(2)).andExpect(status().isConflict)

        // an end cuts an access short, never past the record's own last day
        val (bounded, _) = municipality(p.entrance, "Община — срочен достъп")
        val boundedId = grant(p, bounded, today.minusDays(5), lastDay = today.plusDays(5)).andExpect(status().isCreated)
            .andReturn().response.contentAsString.substringAfter("\"accessId\":\"").substringBefore('"')
        mvc.perform(post("/api/identity/entrances/${p.entrance}/municipal-access/$boundedId/end").by(p.manager).json("""{"lastDay":"${today.plusDays(6)}"}"""))
            .andExpect(status().isBadRequest)

        // a non-manager — the controller, the municipality itself — cannot record access
        grant(p, ended, today, by = p.controller).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        grant(p, ended, today, by = endedSubject).andExpect(status().isForbidden)
        mvc.perform(post("/api/identity/entrances/${p.entrance}/municipal-access/$id/end").by(p.controller).json("""{"lastDay":"$today"}""")).andExpect(status().isForbidden)
        system {
            assertThat(jdbc.queryForList("SELECT act FROM identity_org.municipal_access_act WHERE entrance_id = ? ORDER BY at, act", String::class.java, p.entrance))
                .containsExactlyInAnyOrder("RECORD_REFUSED", "RECORD_REFUSED", "END_REFUSED")
        }
    }

    @Test
    fun `PM-SEC-004 a municipal access and its end name the login that recorded them and cannot be changed or removed`() {
        val p = place()
        val (municipality, _) = municipality(p.entrance, "Община")
        grant(p, municipality, today).andExpect(status().isCreated)
        grant(p, municipality, today, by = p.controller).andExpect(status().isForbidden)   // a refused attempt: a row of municipal_access_act to guard
        system {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.municipal_access_act WHERE entrance_id = ?", Int::class.java, p.entrance)).isEqualTo(1)
            assertThat(jdbc.queryForObject("SELECT recorded_by_subject FROM identity_org.municipal_access WHERE entrance_id = ?", String::class.java, p.entrance)).isEqualTo(p.manager)
            assertThatThrownBy { jdbc.update("UPDATE identity_org.municipal_access SET last_day = valid_from WHERE entrance_id = ?", p.entrance) }.isInstanceOf(DataAccessException::class.java)
            assertThatThrownBy { jdbc.update("DELETE FROM identity_org.municipal_access WHERE entrance_id = ?", p.entrance) }.isInstanceOf(DataAccessException::class.java)
            assertThatThrownBy { jdbc.update("DELETE FROM identity_org.municipal_access_act WHERE entrance_id = ?", p.entrance) }.isInstanceOf(DataAccessException::class.java)
        }
    }

    private fun grants(p: Place, subject: String) = mvc.perform(get("/api/identity/entrances/${p.entrance}/municipal-access").by(subject))

    @Test
    fun `PM-SEC-001 the grants of an entrance are listed, active and ended`() {
        val p = place()
        val (lapsed, _) = municipality(p.entrance, "Община — минал достъп")
        val (current, _) = municipality(p.entrance, "Столична община")
        grant(p, lapsed, today.minusMonths(2), lastDay = today.minusDays(1)).andExpect(status().isCreated)
        grant(p, current, today.minusDays(3)).andExpect(status().isCreated)

        grants(p, p.manager).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2))
            // the latest recorded first
            .andExpect(jsonPath("$[0].partyId").value(current.toString()))
            .andExpect(jsonPath("$[0].accessId").isNotEmpty)
            .andExpect(jsonPath("$[0].validFrom").value(today.minusDays(3).toString()))
            .andExpect(jsonPath("$[0].grantedBySubject").value(p.manager))
            .andExpect(jsonPath("$[0].grantedByIssuer").value(MUN_REALM_IT))
            .andExpect(jsonPath("$[0].status").value("ACTIVE"))
            .andExpect(jsonPath("$[1].partyId").value(lapsed.toString()))
            .andExpect(jsonPath("$[1].lastDay").value(today.minusDays(1).toString()))
            .andExpect(jsonPath("$[1].status").value("ENDED"))
    }

    @Test
    fun `PM-SEC-001 another entrance cannot list them`() {
        val p = place()
        val other = place()
        val (municipality, subject) = municipality(p.entrance, "Община")
        grant(p, municipality, today).andExpect(status().isCreated)

        grants(p, other.manager).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        grants(other, other.manager).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
        // nor the controller of the entrance, nor the municipality the record is about
        grants(p, p.controller).andExpect(status().isForbidden)
        grants(p, subject).andExpect(status().isForbidden)
    }
}
