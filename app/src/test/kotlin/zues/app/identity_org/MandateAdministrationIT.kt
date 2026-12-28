package zues.app.identity_org

import zues.app.EntranceScope
import zues.app.Keyring
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.reset
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Role
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private const val MANDATE_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * Recording a mandate on a real Postgres, the application wired as it runs with sign-in configured and one
 * administrator named: the administrator ties a login and records a mandate over HTTP, and that manager then reads the
 * book — the whole chain from an empty deployment, with no SQL for anything the api serves. A successor ends the
 * predecessor's reading; the record of it all is never changed (PM-SEC-001, PM-GOV-004, PM-SEC-004, PM-SEC-011).
 * The requests carry the login a decoded token would give; the decoder itself is the web tests'. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$MANDATE_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-m", "domuvai.deployment.mode=PROFESSIONAL"])
@AutoConfigureMockMvc
class MandateAdministrationIT {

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
    @Autowired lateinit var administration: MandateAdministration
    @Autowired lateinit var roles: MandateRoles
    @Autowired lateinit var mandateStore: MandateStore
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var keyring: Keyring
    @MockitoSpyBean lateinit var log: MandateActLog      // the real one; one test makes it fail
    @MockitoBean lateinit var decisions: GaDecisions     // the assembly's port; the real adapter asks it (GaDecisionsTest has its answers)

    private val run = UUID.randomUUID().toString().take(8)
    private val operator = Asking(Login(MANDATE_REALM_IT, "operator-m"), null)
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun entrance(): UUID {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Шипка $run") }
        return UUID.randomUUID().also {
            jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium)
            EntranceScope.within(EntranceScope.System("test")) { keyring.provision(it) }
        }
    }

    /** BOOK-02e: a party is registered in an entrance; these hold no title here, so they are registered in one aside. */
    private val aside: UUID by lazy {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Другаде 1") }
        UUID.randomUUID().also {
            jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'Б', 'GA')", it, condominium)
            EntranceScope.within(EntranceScope.System("test")) { keyring.provision(it) }
        }
    }

    private fun party(name: String): UUID = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, aside, name) }

    /** A party of [entrance] holding a title — [role] — to a unit of its own there from [since]: one who may sit on its boards (PM-GOV-006).
     *  Its unit carries no ideal parts: an entrance's parts sum to 100% or are not yet entered (PM-ORG-002), and a seat on a board asks for a title, not a share. */
    private fun titled(entrance: UUID, name: String, role: String = "OWN", since: LocalDate = LocalDate.parse("2000-01-01")): UUID {
        val party = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, entrance, name) }
        val unit = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.unit (id, entrance_id, designation, unit_type, ideal_parts_pct) VALUES (?, ?, ?, 'APARTMENT', 0)", it, entrance, "ап. $name") }
        jdbc.update("INSERT INTO registry.title (id, entrance_id, unit_id, party_id, title_role, share, valid_from) VALUES (gen_random_uuid(), ?, ?, ?, ?, 1, ?)", entrance, unit, party, role, since)
        return party
    }

    private fun MockHttpServletRequestBuilder.by(subject: String) = with(jwt().jwt { it.subject(subject).issuer(MANDATE_REALM_IT) })
    private fun json(path: String, body: String) = post(path).contentType(MediaType.APPLICATION_JSON).content(body)
    private fun aMandate(body: String, party: UUID, from: LocalDate, to: LocalDate) =
        """{"body":"$body","partyId":"$party","validFrom":"$from","validTo":"$to","protocolRef":"Протокол № 3 от $from"}"""
    private fun acts(entrance: UUID) = jdbc.queryForList("SELECT act FROM identity_org.mandate_act WHERE entrance_id = ? ORDER BY at, act", String::class.java, entrance)
    private fun mandateId(entrance: UUID, party: UUID) = jdbc.queryForObject("SELECT id FROM identity_org.management_mandate WHERE entrance_id = ? AND party_id = ?", UUID::class.java, entrance, party)!!

    @Test
    fun `PM-SEC-001 from an empty deployment — the administrator ties a login and records a mandate, and that manager reads the book — nobody else can do either`() {
        val block = entrance()
        val maria = party("Мария Иванова")
        val ivan = party("Иван Петров")
        val mandates = "/api/identity/entrances/$block/mandates"
        val book = "/api/registry/entrances/$block/book"

        // Nobody is anybody yet: Maria is signed in and reads nothing.
        mvc.perform(get(book).param("purpose", "годишен отчет").by("login-$run-maria")).andExpect(status().isForbidden)
        // She cannot tie her own login, nor give herself the mandate; nor can the administrator read the book.
        mvc.perform(json("/api/identity/logins", """{"subject":"login-$run-maria","partyId":"$maria"}""").by("login-$run-maria")).andExpect(status().isForbidden)
        mvc.perform(json(mandates, aMandate("BM", maria, today.minusMonths(1), today.plusMonths(23))).by("login-$run-maria")).andExpect(status().isForbidden)
        mvc.perform(get(book).param("purpose", "проверка").by("operator-m")).andExpect(status().isForbidden)

        // The administrator says who she is and records the protocol's mandate …
        mvc.perform(json("/api/identity/logins", """{"subject":"login-$run-maria","partyId":"$maria"}""").by("operator-m")).andExpect(status().isOk)
        mvc.perform(json(mandates, aMandate("BM", maria, today.minusMonths(1), today.plusMonths(23))).by("operator-m"))
            .andExpect(status().isOk).andExpect(jsonPath("$.mandateId").isNotEmpty).andExpect(jsonPath("$.succeeded.length()").value(0))
        // … and now she reads the book. Ivan, signed in and tied, with no mandate, does not.
        mvc.perform(get(book).param("purpose", "годишен отчет").by("login-$run-maria")).andExpect(status().isOk)
        mvc.perform(json("/api/identity/logins", """{"subject":"login-$run-ivan","partyId":"$ivan"}""").by("operator-m")).andExpect(status().isOk)
        mvc.perform(get(book).param("purpose", "проверка").by("login-$run-ivan")).andExpect(status().isForbidden)
        // Even as the manager she records no mandate — not Ivan's, not an end to her own.
        mvc.perform(json(mandates, aMandate("CTL", ivan, today, today.plusYears(2))).by("login-$run-maria")).andExpect(status().isForbidden)
        mvc.perform(json("$mandates/${mandateId(block, maria)}/end", """{"on":"$today","protocolRef":"x"}""").by("login-$run-maria")).andExpect(status().isForbidden)

        assertThat(acts(block)).containsExactlyInAnyOrder("RECORD_REFUSED", "RECORDED", "RECORD_REFUSED", "END_REFUSED")
        assertThat(jdbc.queryForMap("SELECT by_subject, body, party_id, protocol_ref, rule_id FROM identity_org.mandate_act WHERE entrance_id = ? AND act = 'RECORDED'", block).values)
            .containsExactly("operator-m", "BM", maria, "Протокол № 3 от ${today.minusMonths(1)}", "PM-SEC-001")
        assertThat(jdbc.queryForObject("SELECT protocol_ref FROM identity_org.management_mandate WHERE entrance_id = ?", String::class.java, block)).startsWith("Протокол № 3")
    }

    @Test
    fun `PM-GOV-004 a successor recorded ends the predecessor on its first day — he reads until then and not after, and each past day keeps its answer`() {
        val block = entrance()
        val petar = titled(block, "Петър Димов")
        val maria = party("Мария Иванова")
        val mandates = "/api/identity/entrances/$block/mandates"
        val book = "/api/registry/entrances/$block/book"
        for ((subject, who) in listOf("login-$run-petar" to petar, "login-$run-maria2" to maria))
            mvc.perform(json("/api/identity/logins", """{"subject":"$subject","partyId":"$who"}""").by("operator-m")).andExpect(status().isOk)

        // Petar's mandate ran out two months ago and nobody was elected: he continues, and reads.
        val began = today.minusMonths(26)
        mvc.perform(json(mandates, aMandate("BM", petar, began, began.plusYears(2))).by("operator-m")).andExpect(status().isOk)
        val first = mandateId(block, petar)
        mvc.perform(get(book).param("purpose", "проверка").by("login-$run-petar")).andExpect(status().isOk)

        // Maria is elected, from last week: recording her mandate ends his on her first day.
        val took = today.minusDays(7)
        mvc.perform(json(mandates, aMandate("BM", maria, took, took.plusYears(2))).by("operator-m"))
            .andExpect(status().isOk).andExpect(jsonPath("$.succeeded[0]").value(first.toString()))
        val second = mandateId(block, maria)
        assertThat(jdbc.queryForObject("SELECT succeeded_at FROM identity_org.management_mandate WHERE id = ?", java.sql.Date::class.java, first)!!.toLocalDate()).isEqualTo(took)
        mvc.perform(get(book).param("purpose", "проверка").by("login-$run-petar")).andExpect(status().isForbidden)
        mvc.perform(get(book).param("purpose", "годишен отчет").by("login-$run-maria2")).andExpect(status().isOk)

        // PM-SEC-011: who held the office on each day, with the mandate that says so.
        assertThat(roles.holdersOn(block, began.minusDays(1))).isEmpty()
        assertThat(roles.holdersOn(block, took.minusDays(1))).containsExactly(RoleHolder(petar, Role.BM, first))
        assertThat(roles.holdersOn(block, took)).containsExactly(RoleHolder(maria, Role.BM, second))
        assertThat(roles.holdersOn(block, today)).containsExactly(RoleHolder(maria, Role.BM, second))

        // The end is recorded once: it is not moved, by the api or by a second successor.
        mvc.perform(json("$mandates/$first/end", """{"on":"${today.minusYears(1)}","protocolRef":"Протокол"}""").by("operator-m")).andExpect(status().isConflict)
        mvc.perform(json("$mandates/$second/end", """{"on":"${took.minusDays(1)}","protocolRef":"Протокол"}""").by("operator-m")).andExpect(status().isBadRequest)      // before it began
        mvc.perform(json("$mandates/$second/end", """{"on":"${today.plusDays(1)}","protocolRef":"Протокол"}""").by("operator-m")).andExpect(status().isBadRequest)     // not yet happened
        mvc.perform(json("$mandates/$second/end", """{"on":"$today"}""").by("operator-m")).andExpect(status().isBadRequest)                                            // on no basis
        // A manager is recorded after the one it succeeds: one beside Maria, or behind her, is refused — nothing would end it.
        for (first in listOf(took, took.minusMonths(3)))
            mvc.perform(json(mandates, aMandate("BM", petar, first, first.plusYears(1))).by("operator-m")).andExpect(status().isConflict)
        mvc.perform(json(mandates, aMandate("MB", petar, took, took.plusYears(1))).by("operator-m")).andExpect(status().isConflict)
        mvc.perform(json("$mandates/${UUID.randomUUID()}/end", """{"on":"$today","protocolRef":"Протокол"}""").by("operator-m")).andExpect(status().isNotFound)
        mvc.perform(json("/api/identity/entrances/${entrance()}/mandates/$second/end", """{"on":"$today","protocolRef":"Протокол"}""").by("operator-m")).andExpect(status().isNotFound)   // not that entrance's
        assertThat(roles.holdersOn(block, took.minusDays(1))).containsExactly(RoleHolder(petar, Role.BM, first))
        assertThat(jdbc.queryForMap("SELECT mandate_id, on_day, succeeded_by, by_subject, rule_id FROM identity_org.mandate_act WHERE entrance_id = ? AND act = 'ENDED'", block).values)
            .containsExactly(first, java.sql.Date.valueOf(took), second, "operator-m", "PM-GOV-004")

        // What cannot be recorded, said to the administrator: a mandate longer than the law's term on its first day, a party or an entrance nobody registered.
        val term = zues.law.numberOn("CONTROL_TERM_YEARS", today.toString()).toLong()
        mvc.perform(json(mandates, aMandate("CTL", petar, today, today.plusYears(term).plusDays(1))).by("operator-m")).andExpect(status().isBadRequest).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("PM-GOV-007")))
        // The figure is the law module's alone: the table carries no check of a mandate's length any more.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE conrelid = 'identity_org.management_mandate'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) ILIKE '%interval%'", Long::class.java)).isEqualTo(0)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE conrelid = 'identity_org.management_mandate'::regclass AND conname = 'management_mandate_check'", Long::class.java)).isEqualTo(1)
        mvc.perform(json(mandates, aMandate("CTL", UUID.randomUUID(), today, today.plusYears(1))).by("operator-m")).andExpect(status().isBadRequest)
        // BM, not a board: an unknown entrance holds no title, so a board member would be refused for that (PM-GOV-006) before the 404 is reached.
        mvc.perform(json("/api/identity/entrances/${UUID.randomUUID()}/mandates", aMandate("BM", petar, today, today.plusYears(1))).by("operator-m")).andExpect(status().isNotFound)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ?", Long::class.java, block)).isEqualTo(2)
    }

    @Test
    fun `PM-GOV-004 a board member recorded ends an earlier manager and members whose dates ran out — a fellow member still in term keeps the office`() {
        val block = entrance()
        val (manager, expired, first, second, newcomer) = listOf("Управител", "Изтекъл член", "Първи член", "Втори член", "Нов член").map { titled(block, it) }
        val took = today.minusDays(7)
        val elected = took.minusYears(1)                                                            // the day the sitting board was elected
        fun record(body: String, who: UUID, from: LocalDate, to: LocalDate) = (administration.record(operator, block, RecordMandate(body, who, from, to, "Протокол")) as MandateAnswer.Done).value
        val earlierManager = record("BM", party("Предишен управител"), elected.minusYears(3), elected.minusYears(2)).mandateId   // ran out, still acting
        val expiredMember = record("MB", expired, elected.minusYears(2), elected)                    // runs up to the election day, and not into it
        assertThat(expiredMember.succeeded).containsExactly(earlierManager)                         // a board replaces a manager
        // the board is elected: its first member ends the one whose dates ran out; the second, elected the same day, ends nobody
        assertThat(record("MB", first, elected, elected.plusYears(2)).succeeded).containsExactly(expiredMember.mandateId)
        assertThat(record("MB", second, elected, elected.plusYears(2)).succeeded).isEmpty()
        val controller = record("CTL", titled(block, "Контрольор"), elected, elected.plusYears(2)).mandateId
        // a member added later cuts nobody short: the others are within their own dates
        val added = record("MB", newcomer, took, took.plusYears(2))
        assertThat(added.succeeded).isEmpty()
        assertThat(roles.holdersOn(block, today).filter { it.role == Role.MB }.map { it.partyId }).containsExactlyInAnyOrder(first, second, newcomer)
        assertThat(roles.holdersOn(block, elected.minusDays(1)).map { it.partyId }).containsExactly(expired)   // and the day before the election keeps its answer
        // The audit's case, on the table and through both sides: a member whose own dates run out while a colleague
        // by-elected in that term sits on keeps the office — nobody was elected to succeed them — and recording the
        // colleague ended nothing.
        val hall = entrance()
        val (a, b) = listOf("Член А", "Член Б").map { titled(hall, it) }
        fun seat(who: UUID, from: LocalDate, to: LocalDate) = (administration.record(operator, hall, RecordMandate("MB", who, from, to, "Протокол")) as MandateAnswer.Done).value
        val termOfAEnds = today.minusMonths(1)
        seat(a, termOfAEnds.minusYears(2), termOfAEnds)
        assertThat(seat(b, termOfAEnds.minusMonths(10), termOfAEnds.plusMonths(14)).succeeded).isEmpty()
        assertThat(roles.holdersOn(hall, termOfAEnds.minusDays(1)).map { it.partyId }).containsExactlyInAnyOrder(a, b)
        assertThat(roles.holdersOn(hall, termOfAEnds).map { it.partyId }).containsExactlyInAnyOrder(a, b)       // the first day outside A's term
        assertThat(roles.holdersOn(hall, today).map { it.partyId }).containsExactlyInAnyOrder(a, b)
        // … and that is what the entrance's offices say over HTTP today: A acting past term since the day it ended, B in term
        val acting = mvc.perform(get("/api/identity/entrances/$hall/mandates").by("operator-m")).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2)).andReturn().response.contentAsString
        assertThat(acting).contains(""""partyId":"$a"""").contains("\"EXPIRED_ACTING\"").contains(""""actingSince":"$termOfAEnds"""")
        mvc.perform(get("/api/identity/entrances/$hall/mandates").by("login-$run-nobody")).andExpect(status().isForbidden)
        // … until somebody is elected once A's term is over: recording them ends A on their first day, and B sits on.
        val c = titled(hall, "Член В")
        assertThat(seat(c, today.minusDays(3), today.plusYears(1)).succeeded).containsExactly(mandateId(hall, a))
        assertThat(roles.holdersOn(hall, today.minusDays(4)).map { it.partyId }).containsExactlyInAnyOrder(a, b)
        assertThat(roles.holdersOn(hall, today).map { it.partyId }).containsExactlyInAnyOrder(b, c)

        // … and a sole manager replaces the board, sitting members too — a controller is nobody's predecessor
        val replaced = record("BM", manager, today, today.plusYears(2))
        assertThat(replaced.succeeded).containsExactlyInAnyOrder(mandateId(block, first), mandateId(block, second), added.mandateId)
        assertThat(roles.holdersOn(block, today).map { it.partyId to it.role }).contains(manager to Role.BM).doesNotContain(first to Role.MB, second to Role.MB, newcomer to Role.MB)
        assertThat(roles.holdersOn(block, today).map { it.mandateId }).contains(controller)
    }

    @Test
    fun `PM-FUND-004 the chair is stored on a board member's mandate and its entry, one at a time, kept as the mandate is — and the table refuses it on any other office`() {
        val block = entrance()
        val chair = titled(block, "Председател")
        val recorded = (administration.record(operator, block, RecordMandate("MB", chair, today, today.plusYears(2), "Протокол № 7", chair = true)) as MandateAnswer.Done).value.mandateId
        assertThat(jdbc.queryForObject("SELECT chair FROM identity_org.management_mandate WHERE id = ?", Boolean::class.java, recorded)).isTrue()
        assertThat(jdbc.queryForObject("SELECT chair FROM identity_org.mandate_act WHERE mandate_id = ? AND act = 'RECORDED'", Boolean::class.java, recorded)).isTrue()
        assertThatThrownBy { administration.record(operator, block, RecordMandate("MB", titled(block, "Втори"), today, today.plusYears(2), "Протокол № 8", chair = true)) }
            .isInstanceOf(MandateChairTaken::class.java)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ?", Long::class.java, block)).isEqualTo(1)
        assertThat(acts(block)).containsExactly("RECORDED")
        // the mark is never changed, not even beside the one change the table allows
        for (change in listOf("SET chair = false", "SET succeeded_at = valid_from, chair = false"))
            assertThatThrownBy { jdbc.update("UPDATE identity_org.management_mandate $change WHERE id = ?", recorded) }.describedAs(change).isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, chair) VALUES (gen_random_uuid(), ?, 'CTL', ?, ?, ?, 'п', true)", block, chair, today, today.plusYears(1))
        }.hasMessageContaining("management_mandate_chair_is_a_board_member")
    }

    @Test
    fun `PM-GOV-015 remuneration = 0 is stored and read back as a value set, apart from none — kept as the mandate is, and the table refuses half of one`() {
        val block = entrance()
        val zero = (administration.record(operator, block, RecordMandate("CTL", titled(block, "Контрольор"), today, today.plusYears(1), "Протокол № 9",
            remuneration = SetRemuneration(0, RemunerationPeriod.MONTH, "Решение № 2"))) as MandateAnswer.Done).value.mandateId
        val unset = (administration.record(operator, block, RecordMandate("CSH", titled(block, "Касиер"), today, today.plusYears(1), "Протокол № 9")) as MandateAnswer.Done).value.mandateId
        val read = mandateStore.ofEntrance(block).associateBy { it.id }
        assertThat(read.getValue(zero).remuneration).isEqualTo(Remuneration(0, RemunerationPeriod.MONTH, "Решение № 2"))
        assertThat(read.getValue(unset).remuneration).isNull()
        assertThat(jdbc.queryForObject("SELECT remuneration_minor FROM identity_org.mandate_act WHERE mandate_id = ? AND act = 'RECORDED'", Long::class.java, zero)).isEqualTo(0L)
        for (change in listOf("SET remuneration_minor = 100", "SET succeeded_at = valid_from, remuneration_decision_ref = 'друго'"))
            assertThatThrownBy { jdbc.update("UPDATE identity_org.management_mandate $change WHERE id = ?", zero) }.describedAs(change).isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, remuneration_minor) VALUES (gen_random_uuid(), ?, 'CSH', ?, ?, ?, 'п', 0)", block, titled(block, "Друг"), today, today.plusYears(1))
        }.hasMessageContaining("management_mandate_remuneration_is_whole")
    }

    @Test
    fun `PM-GOV-006 only an owner or a user sits on the board or the control board — an occupant, or a title not yet begun, is a 400 naming the rule and nothing is stored`() {
        val block = entrance()
        val mandates = "/api/identity/entrances/$block/mandates"
        val owner = titled(block, "Собственик")
        val user = titled(block, "Ползвател", role = "USR")
        val later = titled(block, "Бъдещ собственик", since = today.plusDays(1))
        // an occupant of the owner's unit: in the household, named in the book, holding no title
        val occupant = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, 'Наемател')", it, block) }
        jdbc.update("INSERT INTO registry.household_member (id, entrance_id, unit_id, party_id, is_child_under_6, valid_from) SELECT gen_random_uuid(), ?, unit_id, ?, false, '2000-01-01' FROM registry.title WHERE party_id = ?", block, occupant, owner)

        for ((office, who) in listOf("MB" to occupant, "CTL" to occupant, "MB" to later, "CTL" to later, "MB" to party("Другаде")))
            mvc.perform(json(mandates, aMandate(office, who, today, today.plusYears(1))).by("operator-m"))
                .andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-GOV-006"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ?", Long::class.java, block)).isEqualTo(0)
        assertThat(acts(block)).isEmpty()

        mvc.perform(json(mandates, aMandate("MB", owner, today, today.plusYears(1))).by("operator-m")).andExpect(status().isOk)
        mvc.perform(json(mandates, aMandate("CTL", user, today, today.plusYears(1))).by("operator-m")).andExpect(status().isOk)
        assertThat(roles.holdersOn(block, today).map { it.partyId to it.role }).containsExactlyInAnyOrder(owner to Role.MB, user to Role.CTL)
    }

    @Test
    fun `PM-GOV-003 saving a 4-member board is a 400 naming the rule and nothing is stored — a board of 3 is in force, its chair marked`() {
        val block = entrance()
        val board = "/api/identity/entrances/$block/mandates/board"
        val owners = List(4) { titled(block, "Член $it") }
        fun elect(members: List<UUID>) =
            """{"members":[${members.joinToString(",") { "\"$it\"" }}],"chair":"${members[0]}","validFrom":"$today","validTo":"${today.plusYears(1)}","protocolRef":"Протокол № 4 от $today"}"""
        mvc.perform(json(board, elect(owners)).by("operator-m")).andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-GOV-003"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ?", Long::class.java, block)).isEqualTo(0)
        assertThat(acts(block)).isEmpty()

        mvc.perform(json(board, elect(owners.take(3))).by("operator-m")).andExpect(status().isOk)
        assertThat(roles.holdersOn(block, today).map { it.partyId to it.role }).containsExactlyInAnyOrderElementsOf(owners.take(3).map { it to Role.MB })
        assertThat(jdbc.queryForList("SELECT party_id FROM identity_org.management_mandate WHERE entrance_id = ? AND chair", UUID::class.java, block)).containsExactly(owners[0])
        assertThat(acts(block)).containsExactly("RECORDED", "RECORDED", "RECORDED")
    }

    @Test
    fun `PM-GOV-003 a board is every member's mandate or none — a member whose entry cannot be written leaves nothing of the board stored`() {
        val block = entrance()
        val members = List(3) { titled(block, "Член $it") }
        doThrow(IllegalStateException("the entry could not be written")).whenever(log).record(argThat { act == "RECORDED" && partyId == members[1] })
        assertThatThrownBy { administration.elect(operator, block, ElectBoard(members, null, today, today.plusYears(1), "Протокол № 4")) }.isInstanceOf(IllegalStateException::class.java)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ?", Long::class.java, block)).isEqualTo(0)
        assertThat(acts(block)).isEmpty()
        reset(log)
    }

    @Test
    fun `PM-SEC-004 the act and its entry stand or fall together, and the record is never changed or removed`() {
        val block = entrance()
        val maria = party("Мария Иванова")
        val request = RecordMandate("BM", maria, today, today.plusYears(2), "Протокол № 4")
        doThrow(IllegalStateException("the entry could not be written")).whenever(log).record(argThat { act == "RECORDED" && entranceId == block })
        assertThatThrownBy { administration.record(operator, block, request) }.isInstanceOf(IllegalStateException::class.java)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ?", Long::class.java, block)).isEqualTo(0)
        reset(log)
        val recorded = (administration.record(operator, block, request) as MandateAnswer.Done).value.mandateId
        doThrow(IllegalStateException("the entry could not be written")).whenever(log).record(argThat { act == "ENDED" && entranceId == block })
        assertThatThrownBy { administration.end(operator, block, recorded, today, "Протокол") }.isInstanceOf(IllegalStateException::class.java)
        assertThat(jdbc.queryForObject("SELECT succeeded_at FROM identity_org.management_mandate WHERE id = ?", java.sql.Date::class.java, recorded)).isNull()
        // a successor whose predecessor's end cannot be entered is not recorded either
        assertThatThrownBy { administration.record(operator, block, RecordMandate("BM", party("Наследник"), today.plusDays(1), today.plusYears(1), "Протокол № 5")) }.isInstanceOf(IllegalStateException::class.java)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ?", Long::class.java, block)).isEqualTo(1)
        reset(log)

        jdbc.update("UPDATE identity_org.mandate_act SET act = 'ENDED', by_subject = 'somebody-else' WHERE entrance_id = ?", block)   // ignored
        jdbc.update("DELETE FROM identity_org.mandate_act WHERE entrance_id = ?", block)                                               // ignored
        assertThatThrownBy { jdbc.execute("TRUNCATE identity_org.mandate_act") }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(jdbc.queryForMap("SELECT act, by_subject, mandate_id FROM identity_org.mandate_act WHERE entrance_id = ?", block).values).containsExactly("RECORDED", "operator-m", recorded)

        val row = "INSERT INTO identity_org.mandate_act (id, act, entrance_id, mandate_id, body, party_id, valid_from, valid_to, on_day, protocol_ref, by_issuer, by_subject, rule_id, at) " +
            "VALUES (gen_random_uuid(), ?, ?, ?, ?, ?, ?::date, ?::date, ?::date, ?, 'i', 'op', ?, now())"
        for (bad in listOf(
            arrayOf("RECORDED", block, null, "BM", maria, "2026-01-01", "2027-01-01", null, "п", "PM-SEC-001"),       // names no mandate
            arrayOf("RECORDED", block, recorded, "BM", maria, "2026-01-01", "2027-01-01", null, null, "PM-SEC-001"),  // no protocol
            arrayOf("ENDED", block, recorded, null, null, null, null, null, null, "PM-SEC-001"),                      // no day
            arrayOf("PEEKED", block, recorded, null, null, null, null, "2026-01-01", null, "PM-SEC-001"),
            arrayOf("ENDED", block, recorded, null, null, null, null, "2026-01-01", null, "a rule"),
        )) assertThatThrownBy { jdbc.update(row, *bad) }.describedAs(bad.joinToString()).isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { jdbc.update(row, "ENDED", block, recorded, null, null, null, null, "2026-01-01", null, "PM-SEC-001") }.isInstanceOf(DataIntegrityViolationException::class.java)   // an end on no basis

        // PM-SEC-011 — the mandate's own table: a mandate is added and its end recorded once; nothing else about it changes, and it is not removed.
        for (change in listOf(
            "SET succeeded_at = valid_from - 1", "SET protocol_ref = 'друг протокол'", "SET party_id = '${party("Друг")}'", "SET valid_from = valid_from - 30",
            "SET valid_to = valid_to + 1", "SET body = 'CTL'", "SET succeeded_at = current_date, valid_to = valid_to + 1",
        )) assertThatThrownBy { jdbc.update("UPDATE identity_org.management_mandate $change WHERE id = ?", recorded) }.describedAs(change).isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { jdbc.update("DELETE FROM identity_org.management_mandate WHERE id = ?", recorded) }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { jdbc.execute("TRUNCATE identity_org.management_mandate") }.hasMessageContaining("foreign key")                                  // a fund account's reference refuses it first
        assertThatThrownBy { jdbc.execute("TRUNCATE identity_org.management_mandate CASCADE") }.isInstanceOf(DataIntegrityViolationException::class.java)   // past the reference, the table's own trigger
        assertThat((administration.end(operator, block, recorded, today, "Протокол № 6") as MandateAnswer.Done).value.on).isEqualTo(today)
        assertThatThrownBy { jdbc.update("UPDATE identity_org.management_mandate SET succeeded_at = current_date - 30 WHERE id = ?", recorded) }.isInstanceOf(DataIntegrityViolationException::class.java)   // not moved
        assertThatThrownBy { jdbc.update("UPDATE identity_org.management_mandate SET succeeded_at = NULL WHERE id = ?", recorded) }.isInstanceOf(DataIntegrityViolationException::class.java)               // nor taken back
    }

    @Test
    fun `PM-PMC-004 the firm's mandate is stored over HTTP on its delegation decision, kept as the mandate is — refused with a 409 and nothing stored otherwise`() {
        val block = entrance()
        val elsewhere = entrance()
        val firm = party("Управител ООД $run")
        val (passed, failed, theirs) = listOf("passed", "failed", "theirs").map { UUID.randomUUID().toString() }
        whenever(decisions.itemType(block, passed)).thenReturn("PM_DELEGATION")
        whenever(decisions.itemType(elsewhere, theirs)).thenReturn("PM_DELEGATION")   // another entrance's decision
        fun firmsMandate(decision: String?) = aMandate("PMC", firm, today, today.plusYears(3)).replace("}", decision?.let { ""","delegationDecisionId":"$it"}""" } ?: "}")
        for (decision in listOf(null, failed, theirs)) {
            mvc.perform(json("/api/identity/entrances/$block/mandates", firmsMandate(decision)).by("operator-m"))
                .andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-PMC-004"))
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ?", Long::class.java, block)).isEqualTo(0)
        mvc.perform(json("/api/identity/entrances/$block/mandates", firmsMandate(passed)).by("operator-m")).andExpect(status().isOk)
        val recorded = mandateId(block, firm)
        assertThat(jdbc.queryForObject("SELECT delegation_decision_id FROM identity_org.management_mandate WHERE id = ?", String::class.java, recorded)).isEqualTo(passed)
        assertThat(jdbc.queryForObject("SELECT delegation_decision_id FROM identity_org.mandate_act WHERE mandate_id = ? AND act = 'RECORDED'", String::class.java, recorded)).isEqualTo(passed)
        assertThat(roles.held(Asking(null, firm), block, today)).isEmpty()      // roleless: the firm and its staff hold nothing yet
        for (change in listOf("SET delegation_decision_id = 'друго'", "SET succeeded_at = valid_from, delegation_decision_id = NULL"))
            assertThatThrownBy { jdbc.update("UPDATE identity_org.management_mandate $change WHERE id = ?", recorded) }.describedAs(change).isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (gen_random_uuid(), ?, 'PMC', ?, ?, ?, 'п')", block, firm, today, today.plusYears(1))
        }.hasMessageContaining("management_mandate_firm_is_delegated")
        assertThatThrownBy {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, delegation_decision_id) VALUES (gen_random_uuid(), ?, 'CSH', ?, ?, ?, 'п', 'x')", block, firm, today, today.plusYears(1))
        }.hasMessageContaining("management_mandate_delegation_only_firm")
    }
}

/**
 * The same tables with sign-in switched off in so many words, as the seed runs: a mandate and the end it brings are
 * recorded over HTTP with no login, each entry stored naming nobody and kept as any other (PM-SEC-001, PM-SEC-004).
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off", "domuvai.auth.issuer-uri=", "domuvai.auth.audience=", "domuvai.auth.admins="])
@AutoConfigureMockMvc
class MandateOpenIT {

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

    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun entrance(): UUID {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Шипка ${UUID.randomUUID()}") }
        return UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
    }

    /** BOOK-02e: a party is registered in an entrance; these hold no title here, so they are registered in one aside. */
    private val aside: UUID by lazy {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Другаде 1") }
        UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'Б', 'GA')", it, condominium) }
    }

    private fun party(name: String): UUID = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, aside, name) }

    private fun record(entrance: UUID, party: UUID, from: LocalDate) = mvc.perform(
        post("/api/identity/entrances/$entrance/mandates").contentType(MediaType.APPLICATION_JSON)
            .content("""{"body":"BM","partyId":"$party","validFrom":"$from","validTo":"${from.plusYears(1)}","protocolRef":"Протокол от $from"}"""),
    )

    private fun entries(entrance: UUID) =
        jdbc.queryForList("SELECT act, by_issuer, by_subject FROM identity_org.mandate_act WHERE entrance_id = ? ORDER BY act DESC", entrance).map { it.values.toList() }

    @Test
    fun `PM-SEC-004 with sign-in switched off a mandate and the end it brings are stored naming nobody, and kept`() {
        val block = entrance()
        record(block, party("Мария Иванова"), today.minusMonths(6)).andExpect(status().isOk)
        record(block, party("Иван Петров"), today).andExpect(status().isOk).andExpect(jsonPath("$.succeeded.length()").value(1))
        val named = listOf(listOf("RECORDED", null, null), listOf("RECORDED", null, null), listOf("ENDED", null, null))
        assertThat(entries(block)).isEqualTo(named)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ? AND succeeded_at = ?", Long::class.java, block, java.sql.Date.valueOf(today))).isEqualTo(1)

        jdbc.update("UPDATE identity_org.mandate_act SET by_issuer = 'i', by_subject = 'somebody-else' WHERE entrance_id = ?", block)   // ignored
        jdbc.update("DELETE FROM identity_org.mandate_act WHERE entrance_id = ?", block)                                                // ignored
        assertThat(entries(block)).isEqualTo(named)
    }

    @Test
    fun `PM-SEC-004 a login is named whole or not at all, and a refusal always names one — the table refuses anything else`() {
        val row = "INSERT INTO identity_org.mandate_act (id, act, entrance_id, mandate_id, on_day, protocol_ref, by_issuer, by_subject, rule_id, at) " +
            "VALUES (gen_random_uuid(), 'ENDED', ?, ?, current_date, 'п', ?, ?, 'PM-SEC-001', now())"
        val block = entrance()
        val mandate = UUID.randomUUID()
        for ((issuer, subject) in listOf("i" to null, null to "op")) {
            assertThatThrownBy { jdbc.update(row, block, mandate, issuer, subject) }.describedAs("$issuer $subject").isInstanceOf(DataIntegrityViolationException::class.java)
        }
        jdbc.update(row, block, mandate, null, null)
        jdbc.update(row, block, mandate, "i", "op")
        for (refusal in listOf("RECORD_REFUSED", "END_REFUSED")) {   // a refusal names who was refused: with nobody signed in none is written
            val nobody = "INSERT INTO identity_org.mandate_act (id, act, entrance_id, rule_id, at) VALUES (gen_random_uuid(), ?, ?, 'PM-SEC-001', now())"
            assertThatThrownBy { jdbc.update(nobody, refusal, block) }.describedAs(refusal).isInstanceOf(DataIntegrityViolationException::class.java)
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.mandate_act WHERE entrance_id = ?", Long::class.java, block)).isEqualTo(2)
    }
}
