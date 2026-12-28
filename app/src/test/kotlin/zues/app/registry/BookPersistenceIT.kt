package zues.app.registry

import zues.app.opened
import zues.app.FieldCipher
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.reset
import org.mockito.kotlin.whenever
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.kernel.toSofiaDate
import zues.law.constantOn
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The Book of the Condominium against real PostgreSQL: assemble it from a unit with an owner,
 * household and a non-use period, and from a unit with none, and check completeness both ways
 * (PM-BOOK-002) and that the electronic book reads back (PM-BOOK-001). Docker-gated — skips
 * locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class BookPersistenceIT {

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
    @MockitoSpyBean lateinit var book: BookService          // the real one; one test makes it fail after the entry is written
    @Autowired lateinit var declarations: DeclarationService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var cipher: FieldCipher
    @Autowired lateinit var headcounts: Units
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var transactions: PlatformTransactionManager

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"

    /** A registered party with a login of its own, tied to it. */
    private val aside by lazy { registry.registerEntrance(RegisterEntrance("ул. Другаде 1", "Б", "GA")).entranceId }   // BOOK-02e: a party is registered in an entrance
    private fun person(name: String, subject: String, entrance: UUID = aside): UUID = ownership.registerParty(RegisterParty(entrance, name)).also { logins.tie(realm, subject, it) }

    /** A mandate as the assembly's protocol would give it; nothing writes one through the api yet. */
    private fun mandate(entrance: UUID, body: String, party: UUID, from: LocalDate, to: LocalDate, succeededAt: LocalDate? = null) {
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, succeeded_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, body, party, from, to, succeededAt,
        )
    }

    /** The request as this login's: a token the api would have accepted, naming the subject under the test's issuer. */
    private fun MockHttpServletRequestBuilder.by(subject: String, more: Map<String, Any> = emptyMap()) =
        with(jwt().jwt { token -> token.subject(subject).issuer(realm).also { more.forEach { (name, value) -> it.claim(name, value) } } })

    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    @Test
    fun `PM-SEC-004 PM-BOOK-006 a refused read of an entrance with no key is a 403 and is entered, without what was typed`() {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Без ключ 1')", it) }
        val entrance = UUID.randomUUID().also {
            jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium)
        }
        val stranger = person("Иван Петров", "login-keyless")

        mvc.perform(get("/api/registry/entrances/$entrance/book").param("purpose", "кой живее в ап. 2").by("login-keyless"))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-BOOK-006"))

        assertThat(jdbc.queryForMap("SELECT actor, purpose, purpose_sealed, outcome FROM book_access WHERE entrance_id = ?", entrance).values)
            .containsExactly(stranger, "not sealed", null, "REFUSED")
    }

    @Test
    fun `PM-BOOK-003 PM-BOOK-004 a filed declaration persists with its template version and clears what was owed`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 3", "А", "GA")).entranceId
        val unit = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val party = ownership.registerParty(RegisterParty(entrance, "Мария Георгиева"))
        ownership.assignTitle(entrance, unit, AssignTitle(party, "OWN", validFrom = "2020-01-01"))
        val dayAfterDeadline = LocalDate.parse("2020-01-17")         // acquired 1 Jan 2020; the window closed on the 16th
        assertThat(declarations.overdue(entrance, dayAfterDeadline).single().partyName).isEqualTo("Мария Георгиева")

        val filed = declarations.file(entrance, unit, party, "ACQUISITION")
        assertThat(filed.templateVersion).isEqualTo(constantOn("BOOK_DECLARATION_TEMPLATE", filed.filedOn.toString()).value)
        assertThat(declarations.overdue(entrance, filed.filedOn)).isEmpty()         // filed: nothing owed now
        assertThat(declarations.overdue(entrance, dayAfterDeadline)).hasSize(1)     // and what was owed then still holds
    }

    @Test
    fun `PM-BOOK-001 002 the book assembles a unit's record and marks completeness`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 1", "А", "GA")).entranceId
        val unitIds = registry.registerUnits(
            entrance,
            listOf(
                RegisterUnit("ап. 1", "APARTMENT", idealParts = "60.0000"),
                RegisterUnit("ап. 2", "APARTMENT", idealParts = "40.0000"),
            ),
        )
        val unit1 = unitIds[0]
        val party = ownership.registerParty(RegisterParty(entrance, "Иван Петров"))
        ownership.assignTitle(entrance, unit1, AssignTitle(party, "OWN", validFrom = "2026-01-01"))
        registry.registerHousehold(
            entrance, unit1, listOf(RegisterMember(validFrom = "2026-01-01"), RegisterMember(validFrom = "2026-01-01")),
        )
        registry.registerAbsence(entrance, unit1, listOf(RegisterAbsence("2026-01-05", "2026-02-05")))

        val theBook = book.forEntrance(entrance, LocalDate.parse("2026-06-01"))

        assertThat(theBook.units).hasSize(2)
        val e1 = theBook.units.first { it.designation == "ап. 1" }
        assertThat(e1.idealParts).isEqualTo("60.0000")
        assertThat(e1.parties.first { it.name == "Иван Петров" }.role).isEqualTo("OWN")
        assertThat(e1.householdCount).isEqualTo(2)
        assertThat(e1.household).allSatisfy { assertThat(it.name).isNull(); assertThat(it.from).isEqualTo("2026-01-01") }
        assertThat(e1.nonUse).hasSize(1)
        assertThat(e1.complete).isTrue()                       // PM-BOOK-002: ideal parts + an owner named

        val e2 = theBook.units.first { it.designation == "ап. 2" }
        assertThat(e2.complete).isFalse()                      // no owner named
        assertThat(theBook.complete).isFalse()                 // not every unit is complete

        // PM-BOOK-001 — the electronic book reads back over HTTP, to its manager and on the record
        mandate(entrance, "BM", person("Мария Иванова", "login-manager"), today.minusMonths(1), today.plusMonths(11))
        mvc.perform(get("/api/registry/entrances/$entrance/book").param("on", "2026-06-01").param("purpose", "проверка").by("login-manager"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.units.length()").value(2))
    }

    @Test
    fun `PM-BOOK-002 a member entered with a registered party is served by name, and an unknown party stores nothing`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 11", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val maria = ownership.registerParty(RegisterParty(entrance, "Мария Георгиева", "EGN", "7501010010"))
        val rows = "SELECT count(*) FROM registry.household_member WHERE unit_id = ?"

        val unknown = UUID.randomUUID()
        assertThatThrownBy { registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-01-01", partyId = unknown))) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-ORG-001: no party $unknown")   // one of no entrance here (REG-06, #874)
        assertThat(jdbc.queryForObject(rows, Int::class.java, flat)).isZero()

        registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-01-01", partyId = maria), RegisterMember(validFrom = "2026-01-01")))

        val line = book.forEntrance(entrance, LocalDate.parse("2026-06-01")).units.single()
        assertThat(line.household.map { it.partyId to it.name }).containsExactlyInAnyOrder(maria to "Мария Георгиева", null to null)
        assertThat(line.household.toString()).doesNotContain("7501010010")   // PM-BOOK-011
    }

    @Test
    fun `PM-FEE-008 a refused repeat of a member leaves the unit's headcount unchanged, and one who moved out is entered again`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 13", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val maria = ownership.registerParty(RegisterParty(entrance, "Мария Георгиева"))
        fun occupants(on: String) = headcounts.forEntrance(entrance, LocalDate.parse(on)).single().occupants
        val member = registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-01-01", partyId = maria))).single()

        for (repeat in listOf(
            listOf(RegisterMember(validFrom = "2026-02-01"), RegisterMember(validFrom = "2026-02-01", partyId = maria)),  // already living there
            listOf(RegisterMember(validFrom = "2025-06-01", partyId = maria)),                                            // an earlier start overlaps too
        )) {
            assertThatThrownBy { registry.registerHousehold(entrance, flat, repeat) }
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-BOOK-002").hasMessageContaining(maria.toString())
        }
        assertThat(occupants("2026-06-01")).isEqualTo(1)

        registry.endHouseholdStay(entrance, flat, member, LocalDate.parse("2026-04-01"))
        registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-04-01", partyId = maria)))
        assertThat(occupants("2026-03-31")).isEqualTo(1)
        assertThat(occupants("2026-06-01")).isEqualTo(1)
    }

    @Test
    fun `PM-BOOK-002 PM-FEE-008 two concurrent entries of one party into one unit store exactly one row, the other a 400, and count her once`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 15", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val maria = ownership.registerParty(RegisterParty(entrance, "Мария Георгиева"))
        mandate(entrance, "BM", person("Мария Иванова", "login-manager"), today.minusMonths(1), today.plusMonths(11))
        val second = Executors.newSingleThreadExecutor()
        var blocked = false
        try {
            // The first entry is made and held uncommitted; the second, over HTTP, reads no stay of Maria's, passes the
            // service's check and inserts — and the table makes it wait for the first. Then the first commits.
            val pending = TransactionTemplate(transactions).execute {
                registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-01-01", partyId = maria)))
                second.submit<MvcResult> {
                    mvc.perform(
                        post("/api/registry/entrances/$entrance/units/$flat/household").by("login-manager")
                            .contentType(MediaType.APPLICATION_JSON).content("""{"members":[{"partyId":"$maria","validFrom":"2026-02-01"}]}"""),
                    ).andReturn()
                }.also { other ->
                    // the second waits on the first's transaction id; pg_locks is read afresh, not a snapshot
                    val waiting = "SELECT count(*) FROM pg_locks WHERE locktype = 'transactionid' AND NOT granted"
                    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
                    while (!other.isDone && !blocked && System.nanoTime() < until) {
                        blocked = jdbc.queryForObject(waiting, Int::class.java)!! > 0
                        if (!blocked) Thread.sleep(20)
                    }
                }
            }!!
            val refused = pending.get(30, TimeUnit.SECONDS).response
            assertThat(blocked).describedAs("the second entry got past the read and waited on the table").isTrue()
            assertThat(refused.status).isEqualTo(400)
            assertThat(refused.contentAsString).contains("PM-BOOK-002").contains(maria.toString())
        } finally {
            second.shutdownNow()
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.household_member WHERE unit_id = ? AND party_id = ?", Int::class.java, flat, maria)).isEqualTo(1)
        assertThat(headcounts.forEntrance(entrance, LocalDate.parse("2026-06-01")).single().occupants).isEqualTo(1)
    }

    @Test
    fun `PM-BOOK-002 a corrected move-out that runs into a later stay of the same party is a 400 and changes nothing`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 17", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val maria = ownership.registerParty(RegisterParty(entrance, "Мария Георгиева"))
        mandate(entrance, "BM", person("Мария Иванова", "login-manager"), today.minusMonths(1), today.plusMonths(11))
        val first = registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-01-01", partyId = maria))).single()
        registry.endHouseholdStay(entrance, flat, first, LocalDate.parse("2026-04-01"))
        registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-04-01", partyId = maria)))
        fun end(on: String) = mvc.perform(
            post("/api/registry/entrances/$entrance/units/$flat/household/$first/end").by("login-manager")
                .contentType(MediaType.APPLICATION_JSON).content("""{"on":"$on"}"""),
        )
        val stored = "SELECT valid_to FROM registry.household_member WHERE id = ?"

        end("2026-05-01").andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value(containsString("PM-BOOK-002")))
        assertThat(jdbc.queryForObject(stored, LocalDate::class.java, first)).isEqualTo(LocalDate.parse("2026-04-01"))

        end("2026-03-01").andExpect(status().isOk)                       // a correction clear of the later stay is recorded
        assertThat(jdbc.queryForObject(stored, LocalDate::class.java, first)).isEqualTo(LocalDate.parse("2026-03-01"))
    }

    @Test
    fun `PM-BOOK-002 against the table a party whose stay ended before the new validFrom is entered, and unnamed members are never refused`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 19", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val maria = ownership.registerParty(RegisterParty(entrance, "Мария Георгиева"))
        val first = registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-01-01", partyId = maria))).single()
        registry.endHouseholdStay(entrance, flat, first, LocalDate.parse("2026-03-01"))

        registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-04-01", partyId = maria)))
        repeat(2) { registry.registerHousehold(entrance, flat, listOf(RegisterMember(validFrom = "2026-01-01"), RegisterMember(validFrom = "2026-01-01"))) }
        // the table itself, past the service: overlapping unnamed stays are still not one person's
        jdbc.update("INSERT INTO registry.household_member (id, entrance_id, unit_id, valid_from) VALUES (?, ?, ?, ?)", UUID.randomUUID(), entrance, flat, LocalDate.parse("2026-01-01"))

        assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.household_member WHERE unit_id = ? AND party_id = ?", Int::class.java, flat, maria)).isEqualTo(2)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.household_member WHERE unit_id = ? AND party_id IS NULL", Int::class.java, flat)).isEqualTo(5)
    }

    @Test
    fun `PM-BOOK-006 owner A asking for the book is a 403 and an entry, the manager in office reads it, and one no longer in office does not`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 9", "А", "GA")).entranceId
        val other = registry.registerEntrance(RegisterEntrance("ул. Раковски 9", "Б", "GA")).entranceId
        val (flat1, flat2) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "60.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "40.0000")))
        val ownerA = person("Иван Петров", "login-owner-a", entrance)
        val ownerB = person("Георги Стоянов", "login-owner-b", entrance)
        ownership.assignTitle(entrance, flat1, AssignTitle(ownerA, "OWN", validFrom = "2020-01-01"))
        ownership.assignTitle(entrance, flat2, AssignTitle(ownerB, "OWN", validFrom = "2020-01-01"))
        registry.registerHousehold(entrance, flat2, listOf(RegisterMember(validFrom = "2020-01-01")))
        val manager = person("Мария Иванова", "login-manager")
        val former = person("Петър Димов", "login-former")
        val controller = person("Елена Колева", "login-controller")
        val boardMember = person("Радка Тонева", "login-board")
        val cashier = person("Стефан Илиев", "login-cashier")
        val took = today.minusMonths(1)                                                           // the day Maria took over from Petar
        mandate(entrance, "BM", former, took.minusYears(2), took, succeededAt = took)
        mandate(entrance, "BM", manager, took, took.plusYears(2))
        mandate(entrance, "CTL", controller, took, took.plusYears(2))
        mandate(entrance, "MB", boardMember, took, took.plusYears(2))
        mandate(entrance, "CSH", cashier, took, took.plusYears(2))
        mandate(other, "BM", person("Николай Василев", "login-next-door"), took, took.plusYears(2))
        val url = "/api/registry/entrances/$entrance/book"
        fun entries(outcome: String) = jdbc.queryForObject("SELECT count(*) FROM book_access WHERE entrance_id = ? AND outcome = ?", Long::class.java, entrance, outcome)

        // Owner A wants owner B's household: a 403, nothing of the book, and an entry of the refusal that names him and the rule.
        mvc.perform(get(url).param("purpose", "кой живее в ап. 2").by("login-owner-a"))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-BOOK-006")).andExpect(jsonPath("$.units").doesNotExist())
        val refusal = cipher.opened(entrance, jdbc.queryForMap("SELECT actor, purpose_sealed, kind, outcome, rule_id, login_issuer, login_subject FROM book_access WHERE entrance_id = ?", entrance))
        assertThat(refusal.values).containsExactly(ownerA, "кой живее в ап. 2", "BOOK_READ", "REFUSED", "PM-BOOK-006", realm, "login-owner-a")
        // … and saying he is the manager — as a parameter, as a claim — changes nothing: the reader is the login's party.
        mvc.perform(get(url).param("purpose", "проверка").param("actor", manager.toString()).by("login-owner-a", mapOf("actor" to manager.toString(), "partyId" to manager.toString())))
            .andExpect(status().isForbidden)
        // … and with no purpose, or about an entrance nobody registered, he is told the same and nothing more.
        mvc.perform(get(url).by("login-owner-a")).andExpect(status().isForbidden)
        mvc.perform(get("/api/registry/entrances/${UUID.randomUUID()}/book").param("purpose", "проверка").by("login-owner-a")).andExpect(status().isForbidden)

        // The manager, the board and the controller in office today read it; the cashier, the manager next door and the one before her do not —
        // not even the book as of a day in his own term: who may read is decided today.
        mvc.perform(get(url).param("purpose", "годишен отчет").by("login-manager")).andExpect(status().isOk).andExpect(jsonPath("$.units.length()").value(2))
        mvc.perform(get(url).param("purpose", "заседание на съвета").by("login-board")).andExpect(status().isOk)
        mvc.perform(get(url).param("purpose", "годишна проверка").by("login-controller")).andExpect(status().isOk)
        mvc.perform(get(url).param("purpose", "проверка").by("login-cashier")).andExpect(status().isForbidden)
        mvc.perform(get(url).param("purpose", "проверка").by("login-next-door")).andExpect(status().isForbidden)
        mvc.perform(get(url).param("purpose", "проверка").by("login-former")).andExpect(status().isForbidden)
        mvc.perform(get(url).param("on", took.minusYears(1).toString()).param("purpose", "проверка").by("login-former")).andExpect(status().isForbidden)
        // A login tied to no party, and nobody at all (sign-in is off in this test's application): refused, and still on the record.
        mvc.perform(get(url).param("purpose", "проверка").by("login-of-nobody")).andExpect(status().isForbidden)
        mvc.perform(get(url).param("purpose", "проверка").param("actor", manager.toString())).andExpect(status().isForbidden)
        assertThat(entries("SERVED")).isEqualTo(3)
        assertThat(entries("REFUSED")).isEqualTo(9)
        assertThat(jdbc.queryForList("SELECT purpose_sealed FROM book_access WHERE entrance_id = ?", entrance).map { cipher.opened(entrance, it)["purpose_sealed"] }.count { it == NO_PURPOSE_GIVEN }).isEqualTo(1)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_access WHERE entrance_id = ? AND actor IS NULL AND outcome = 'REFUSED'", Long::class.java, entrance)).isEqualTo(2)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_access WHERE entrance_id = ? AND actor = ? AND outcome = 'SERVED'", Long::class.java, entrance, manager)).isEqualTo(1)

        // The log of who read is the manager's to export, not owner A's — and it shows the refusals.
        mvc.perform(get("$url/access-log").param("purpose", "кой ме е гледал").by("login-owner-a")).andExpect(status().isForbidden)
        mvc.perform(get("$url/access-log").param("purpose", "проверка на КЗЛД").by("login-manager"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(14))
            .andExpect(jsonPath("$[0].outcome").value("REFUSED")).andExpect(jsonPath("$[0].actorName").value("Иван Петров")).andExpect(jsonPath("$[0].ruleId").value("PM-BOOK-006"))
            .andExpect(jsonPath("$[0].loginIssuer").value(realm)).andExpect(jsonPath("$[0].loginSubject").value("login-owner-a"))
            .andExpect(jsonPath("$[3].outcome").value("SERVED")).andExpect(jsonPath("$[3].actorName").value("Мария Иванова"))
            .andExpect(jsonPath("$[13].kind").value("LOG_EXPORT")).andExpect(jsonPath("$[13].outcome").value("SERVED"))

        // The table's own word on it: a served read is a party's, a refusal cites its rule, a login is whole.
        val row = "INSERT INTO book_access (id, entrance_id, actor, purpose, kind, book_date, at, outcome, rule_id, login_issuer, login_subject) VALUES (gen_random_uuid(), ?, ?, 'проверка', 'BOOK_READ', current_date, now(), ?, ?, ?, ?)"
        for (bad in listOf(
            arrayOf(entrance, null, "SERVED", "PM-BOOK-006", realm, "x"), arrayOf(entrance, manager, "REFUSED", null, realm, "x"),
            arrayOf(entrance, manager, "SERVED", "PM-BOOK-006", realm, null), arrayOf(entrance, manager, "PEEKED", "PM-BOOK-006", realm, "x"),
            arrayOf(entrance, manager, "SERVED", "any rule", realm, "x"),
        )) assertThatThrownBy { jdbc.update(row, *bad) }.describedAs(bad.joinToString()).isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `PM-BOOK-006 the owners list, the overdue list and the retention pass are the manager's and the board's — the controller reads and does not anonymise, an owner gets none`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 11", "А", "GA")).entranceId
        val (flat1, flat2) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "60.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "40.0000")))
        val ownerA = person("Иван Петров", "login-11-owner-a", entrance)
        ownership.assignTitle(entrance, flat1, AssignTitle(ownerA, "OWN", validFrom = "2020-01-01"))
        ownership.assignTitle(entrance, flat2, AssignTitle(person("Георги Стоянов", "login-11-owner-b", entrance), "OWN", validFrom = "2020-01-01"))
        val manager = person("Мария Иванова", "login-11-manager")
        val controller = person("Елена Колева", "login-11-controller")
        mandate(entrance, "BM", manager, today.minusMonths(1), today.plusMonths(11))
        mandate(entrance, "CTL", controller, today.minusMonths(1), today.plusMonths(11))
        mandate(entrance, "MB", person("Радка Тонева", "login-11-board"), today.minusMonths(1), today.plusMonths(11))
        val owners = "/api/registry/entrances/$entrance/owners"
        val overdue = "/api/registry/entrances/$entrance/book/declarations/overdue"
        val retention = "/api/registry/entrances/$entrance/book/retention"
        fun entries(kind: String, outcome: String) =
            jdbc.queryForObject("SELECT count(*) FROM book_access WHERE entrance_id = ? AND kind = ? AND outcome = ?", Long::class.java, entrance, kind, outcome)

        // Owner A is in the list himself, and still is not given his neighbours' names — nor may he anonymise anything.
        mvc.perform(get(owners).param("on", today.toString()).by("login-11-owner-a")).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-BOOK-006"))
        mvc.perform(get(overdue).by("login-11-owner-a")).andExpect(status().isForbidden)
        mvc.perform(post(retention).by("login-11-owner-a")).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-BOOK-010"))
        mvc.perform(get(owners).param("on", today.toString()).by("login-of-nobody")).andExpect(status().isForbidden)

        mvc.perform(get(owners).param("on", today.toString()).by("login-11-manager")).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))
        mvc.perform(get(overdue).by("login-11-manager")).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))      // neither owner ever declared
        mvc.perform(post(retention).by("login-11-manager")).andExpect(status().isOk).andExpect(jsonPath("$.on").value(today.toString()))
        mvc.perform(post(retention).by("login-11-board")).andExpect(status().isOk)
        mvc.perform(get(owners).param("on", today.toString()).by("login-11-controller")).andExpect(status().isOk)
        mvc.perform(get(overdue).by("login-11-controller")).andExpect(status().isOk)
        mvc.perform(post(retention).by("login-11-controller")).andExpect(status().isForbidden)                                    // reads all, writes none
            .andExpect(jsonPath("$.error").value(containsString("anonymised by the manager and the board")))

        assertThat(listOf(entries("OWNERS_LIST", "SERVED"), entries("OWNERS_LIST", "REFUSED"), entries("OVERDUE_LIST", "SERVED"), entries("OVERDUE_LIST", "REFUSED"),
            entries("RETENTION", "SERVED"), entries("RETENTION", "REFUSED"))).containsExactly(2L, 2L, 2L, 1L, 2L, 2L)
        assertThat(cipher.opened(entrance, jdbc.queryForMap("SELECT actor, purpose_sealed, rule_id, login_subject, book_date FROM book_access WHERE entrance_id = ? AND kind = 'RETENTION' AND outcome = 'SERVED' AND actor = ?", entrance, manager)).values)
            .containsExactly(manager, BookLists.RETENTION_PURPOSE, "PM-BOOK-010", "login-11-manager", java.sql.Date.valueOf(today))

        // This test's application runs with sign-in switched off: a request with no token is nobody's. The two lists are
        // still given then, each entered as given to nobody. The retention pass is not run — it cannot be undone, and
        // nobody would answer for it — and the book itself is not served.
        mvc.perform(get(owners).param("on", today.toString())).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))
        mvc.perform(get(overdue)).andExpect(status().isOk)
        assertThat(jdbc.queryForList("SELECT kind FROM book_access WHERE entrance_id = ? AND outcome = 'OPEN' AND actor IS NULL AND login_subject IS NULL ORDER BY kind", String::class.java, entrance))
            .containsExactly("OVERDUE_LIST", "OWNERS_LIST")
        mvc.perform(post(retention)).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-BOOK-010"))
        assertThat(entries("RETENTION", "SERVED")).isEqualTo(2)                                                                    // none added
        assertThat(entries("RETENTION", "REFUSED")).isEqualTo(3)
        mvc.perform(get("/api/registry/entrances/$entrance/book").param("purpose", "проверка")).andExpect(status().isForbidden)

        // The table takes the new kinds dated, and no other.
        val row = "INSERT INTO book_access (id, entrance_id, actor, purpose, kind, book_date, at) VALUES (gen_random_uuid(), ?, ?, 'проверка', ?, ?::date, now())"
        for (kind in listOf("OWNERS_LIST", "OVERDUE_LIST", "RETENTION")) {
            assertThatThrownBy { jdbc.update(row, entrance, manager, kind, null) }.describedAs(kind).isInstanceOf(DataIntegrityViolationException::class.java)
            jdbc.update(row, entrance, manager, kind, "2026-06-01")
        }
        assertThatThrownBy { jdbc.update(row, entrance, manager, "UNITS_LIST", "2026-06-01") }.isInstanceOf(DataIntegrityViolationException::class.java)
        // "Given to nobody" is a names list's only: not the book's, not the retention pass's, and not with a reader named.
        val open = "INSERT INTO book_access (id, entrance_id, actor, purpose, kind, book_date, at, outcome, rule_id) VALUES (gen_random_uuid(), ?, ?, 'проверка', ?, ?::date, now(), 'OPEN', 'PM-BOOK-006')"
        for ((kind, actor, date) in listOf(Triple("BOOK_READ", null, "2026-06-01"), Triple("RETENTION", null, "2026-06-01"), Triple("LOG_EXPORT", null, null), Triple("OWNERS_LIST", manager, "2026-06-01")))
            assertThatThrownBy { jdbc.update(open, entrance, actor, kind, date) }.describedAs("$kind $actor").isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { jdbc.update(open.replace("'OPEN'", "'SERVED'"), entrance, null, "OWNERS_LIST", "2026-06-01") }.isInstanceOf(DataIntegrityViolationException::class.java)   // a served entry still needs its reader
    }

    @Test
    fun `PM-BOOK-007 a read of the book writes its entry, a malformed one writes none, and an entry is never changed or removed`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 7", "А", "GA")).entranceId
        registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val manager = person("Мария Иванова", "login-manager-7")
        mandate(entrance, "BM", manager, today.minusMonths(1), today.plusMonths(11))
        val url = "/api/registry/entrances/$entrance/book"
        fun entries() = jdbc.queryForObject("SELECT count(*) FROM book_access WHERE entrance_id = ?", Long::class.java, entrance)
        fun read(purpose: String) = get(url).param("purpose", purpose).by("login-manager-7")

        mvc.perform(get(url).by("login-manager-7")).andExpect(status().isBadRequest)                              // no purpose
        mvc.perform(read(" ")).andExpect(status().isBadRequest)
        assertThat(entries()).isEqualTo(0)

        mvc.perform(read("годишен отчет").param("on", "2026-06-01")).andExpect(status().isOk).andExpect(jsonPath("$.units.length()").value(1))
        mvc.perform(read("справка за собственик")).andExpect(status().isOk)
        assertThat(entries()).isEqualTo(2)

        // The entry and the book stand or fall together: a read that fails after its entry was written leaves none.
        doThrow(IllegalStateException("the book could not be assembled")).whenever(book).forEntrance(eq(entrance), any())
        assertThatThrownBy { mvc.perform(read("неуспешно четене")) }.hasRootCauseInstanceOf(IllegalStateException::class.java)
        reset(book)
        assertThat(entries()).isEqualTo(2)

        jdbc.update("UPDATE book_access SET purpose = 'друго', outcome = 'REFUSED' WHERE entrance_id = ?", entrance)   // ignored
        jdbc.update("DELETE FROM book_access WHERE entrance_id = ?", entrance)                                    // ignored
        assertThatThrownBy { jdbc.execute("TRUNCATE book_access") }.isInstanceOf(DataIntegrityViolationException::class.java)   // refused
        mvc.perform(get("$url/access-log").param("purpose", "проверка на КЗЛД").by("login-manager-7"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(3))                                                           // the export is an entry too
            .andExpect(jsonPath("$[0].kind").value("BOOK_READ"))
            .andExpect(jsonPath("$[0].purpose").value("годишен отчет"))
            .andExpect(jsonPath("$[0].outcome").value("SERVED"))
            .andExpect(jsonPath("$[0].ruleId").value("PM-BOOK-006"))
            .andExpect(jsonPath("$[0].loginSubject").value("login-manager-7"))
            .andExpect(jsonPath("$[0].bookDate").value("2026-06-01"))
            .andExpect(jsonPath("$[0].actorName").value("Мария Иванова"))
            .andExpect(jsonPath("$[1].purpose").value("справка за собственик"))
            .andExpect(jsonPath("$[2].kind").value("LOG_EXPORT"))
            .andExpect(jsonPath("$[2].bookDate").doesNotExist())

        // The table's own refusals, one at a time: a read with no date, an export with one, a blank purpose, one too long, an unknown kind.
        val row = "INSERT INTO book_access (id, entrance_id, actor, purpose, kind, book_date, at) VALUES (gen_random_uuid(), ?, ?, ?, ?, ?::date, now())"
        for ((purpose, kind, date) in listOf(
            Triple("проверка", "BOOK_READ", null), Triple("проверка", "LOG_EXPORT", "2026-06-01"), Triple(" ", "BOOK_READ", "2026-06-01"),
            Triple("проверка", "PEEK", "2026-06-01"), Triple("о".repeat(501), "BOOK_READ", "2026-06-01"),
        )) {
            assertThatThrownBy { jdbc.update(row, entrance, manager, purpose, kind, date) }.isInstanceOf(DataIntegrityViolationException::class.java)
        }
        jdbc.update(row, entrance, manager, "проверка", "BOOK_READ", "2026-06-01")                                // and a sound one is taken
        assertThat(entries()).isEqualTo(4)
    }
}
