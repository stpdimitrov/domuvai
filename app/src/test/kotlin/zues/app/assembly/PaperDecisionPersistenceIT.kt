package zues.app.assembly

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
import zues.app.SharedPostgres
import zues.app.identity_org.DelegationDecisions
import zues.app.identity_org.Logins
import java.util.UUID

private const val PAPER_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * A decision taken on paper on a real Postgres, the application wired as it runs with sign-in configured and one
 * administrator named: what the administrator records stays as it was recorded, whoever asks the table to change it
 * (PM-SEC-004), and the table takes no record short of what the protocol must give (PM-DOC-007). Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$PAPER_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-p"])
@AutoConfigureMockMvc
class PaperDecisionPersistenceIT {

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
    @Autowired lateinit var readLog: PaperDecisionReadRepository
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var keys: zues.app.EntranceKeys

    private val content = """{"decisionText":"Вноска за управление\nи поддръжка","protocolDate":"2026-03-14","protocolRef":"Протокол № 3","archiveLocation":"шкаф в офиса","custodian":"Иван Иванов"}"""

    private fun entrance(): UUID {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Шипка ${UUID.randomUUID()}") }
        return UUID.randomUUID().also {
            jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium)
            zues.app.EntranceScope.within(zues.app.EntranceScope.System("test: the entrance's key, as its registration gives it")) { keys.provision(it) }   // PM-SEC-010
        }
    }

    /** Sent under an `Idempotency-Key` (PM-SYS-014): a fresh one unless [key] names it, none when it is null. */
    private fun record(entrance: UUID, key: String? = UUID.randomUUID().toString(), body: String = content, subject: String = "operator-p") = mvc.perform(
        post("/api/assembly/entrances/$entrance/paper-decisions").contentType(MediaType.APPLICATION_JSON).content(body)
            .apply { if (key != null) header("Idempotency-Key", key) }
            .with(jwt().jwt { it.subject(subject).issuer(PAPER_REALM_IT) }),
    )

    private fun records(entrance: UUID) = jdbc.queryForList("SELECT * FROM assembly.paper_decision WHERE entrance_id = ? ORDER BY recorded_at", entrance)
    private fun keys(entrance: UUID) = jdbc.queryForList("SELECT * FROM assembly.vote_request_key WHERE entrance_id = ? ORDER BY kept_at", entrance)

    private fun recorded(entrance: UUID): String = record(entrance).andExpect(status().isCreated).andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')

    @Autowired lateinit var standing: GaDecisions

    @Test
    fun `PM-FUND-007 a paper decision's spending mark is kept with it, never changed, and the port answers it - a mark with no ceiling too`() {
        val at = entrance()
        val capped = record(at, body = content.dropLast(1) + ""","spending":{"purpose":"PASSPORT_MEASURE","ceilingMinor":80000}}""")
            .andExpect(status().isCreated).andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')
        val open = record(at, body = content.dropLast(1) + ""","spending":{"purpose":"GA_PURPOSE"}}""")
            .andExpect(status().isCreated).andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')
        assertThat(standing.spending(at, capped)).isEqualTo(SpendingMark(SpendingPurpose.PASSPORT_MEASURE, 80_000, capped))
        assertThat(standing.spending(at, open)).isEqualTo(SpendingMark(SpendingPurpose.GA_PURPOSE, decisionId = open))
        assertThat(standing.spending(at, recorded(at))).isNull()
        assertThat(standing.spending(entrance(), capped)).isNull()
        assertThatThrownBy { jdbc.execute("UPDATE assembly.paper_decision SET spending_ceiling_minor = 1 WHERE id = '$capped'") }.isInstanceOf(DataAccessException::class.java)
        for ((purpose, ceiling) in listOf("PARTY" to null, "WORKS" to 0L, null to 5L))
            assertThatThrownBy {
                jdbc.update(
                    "INSERT INTO assembly.paper_decision (id, entrance_id, decision_text, protocol_date, protocol_ref, archive_location, custodian, custodian_sealed, decision_text_sealed, basis, basis_hash, " +
                        "law_version, engine_version, recorded_at, deciding_body, spending_purpose, spending_ceiling_minor) SELECT gen_random_uuid(), entrance_id, decision_text, protocol_date, " +
                        "protocol_ref, archive_location, custodian, custodian_sealed, decision_text_sealed, basis, basis_hash, law_version, engine_version, recorded_at, deciding_body, ?, ? FROM assembly.paper_decision WHERE id = ?::uuid",
                    purpose, ceiling, capped,
                )
            }.describedAs("$purpose $ceiling").isInstanceOf(DataAccessException::class.java).hasMessageContaining("paper_decision_spending")
    }

    @Autowired lateinit var delegations: DelegationDecisions

    @Test
    fun `PM-PMC-004 a paper delegation above 50 percent is kept with its majority, answers PM_DELEGATION, and is never changed - 50 percent stores nothing`() {
        val at = entrance()
        fun delegating(forParts: String) = content.replace("2026-03-14", "2026-11-14").dropLast(1) + ""","delegation":{"forParts":"$forParts"}}"""
        record(at, body = delegating("50")).andExpect(status().isUnprocessableEntity)
        assertThat(records(at)).isEmpty()
        assertThat(keys(at)).isEmpty()
        val id = record(at, body = delegating("50.01")).andExpect(status().isCreated).andExpect(jsonPath("$.delegation.majorityRuleId").value("PM_DELEGATION@2026-09-03"))
            .andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')
        val unmarked = recorded(at)
        assertThat(standing.itemType(at, id)).isEqualTo("PM_DELEGATION")
        assertThat(standing.itemType(at, unmarked)).isNull()
        assertThat(delegations.delegates(at, id)).isTrue()
        assertThat(delegations.delegates(at, unmarked)).isFalse()
        assertThat(records(at).first { it["id"].toString() == id }["delegation_for_parts"].toString()).isEqualTo("50.01")
        assertThatThrownBy { jdbc.execute("UPDATE assembly.paper_decision SET delegation_for_parts = 40 WHERE id = '$id'") }.isInstanceOf(DataAccessException::class.java)
        for ((parts, rule) in listOf("60" to null, null to "PM_DELEGATION@2026-09-03", "0" to "x", "100.5" to "x"))
            assertThatThrownBy {
                jdbc.update(
                    "INSERT INTO assembly.paper_decision (id, entrance_id, decision_text, protocol_date, protocol_ref, archive_location, custodian, custodian_sealed, decision_text_sealed, basis, basis_hash, " +
                        "law_version, engine_version, recorded_at, deciding_body, delegation_for_parts, delegation_majority_rule_id) SELECT gen_random_uuid(), entrance_id, decision_text, protocol_date, " +
                        "protocol_ref, archive_location, custodian, custodian_sealed, decision_text_sealed, basis, basis_hash, law_version, engine_version, recorded_at, deciding_body, ?::numeric, ? FROM assembly.paper_decision WHERE id = ?::uuid",
                    parts, rule, id,
                )
            }.describedAs("$parts $rule").isInstanceOf(DataAccessException::class.java).hasMessageContaining("paper_decision_delegation")
    }

    @Test
    fun `PM-FEE-003 a paper decision's stated item type is kept with it and answered, never changed - none stated answers none`() {
        val at = entrance()
        fun stating(item: String) = content.replace("2026-03-14", "2026-11-14").dropLast(1) + ""","item":$item}"""
        record(at, body = stating("""{"itemType":"RUNNING_COST_SPLIT","forParts":"50"}""")).andExpect(status().isUnprocessableEntity)
        record(at, body = stating("""{"itemType":"PM_DELEGATION"}""")).andExpect(status().isUnprocessableEntity)
        record(at, body = stating("""{"itemType":"RUNNING_COST_SPLIT","forParts":60}""")).andExpect(status().isBadRequest)
        assertThat(records(at)).isEmpty()
        val id = record(at, body = stating("""{"itemType":"RUNNING_COST_SPLIT","forParts":"60.5"}""")).andExpect(status().isCreated)
            .andExpect(jsonPath("$.item.majorityRuleId").value("RUNNING_COST_SPLIT@2023-09-29"))
            .andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')
        assertThat(standing.itemType(at, id)).isEqualTo("RUNNING_COST_SPLIT")
        assertThat(standing.itemType(at, recorded(at))).isNull()
        assertThat(standing.itemType(entrance(), id)).isNull()
        assertThatThrownBy { jdbc.execute("UPDATE assembly.paper_decision SET item_type = 'GENERAL' WHERE id = '$id'") }.isInstanceOf(DataAccessException::class.java)
    }

    @Test
    fun `PM-GA-025 a paper decision's stated term is kept with it and answered - part of the keyed request, never changed`() {
        val at = entrance()
        val key = UUID.randomUUID().toString()
        val body = content.dropLast(1) + ""","statedTerm":"2027-03-31"}"""
        val id = record(at, key, body).andExpect(status().isCreated).andExpect(jsonPath("$.statedTerm").value("2027-03-31"))
            .andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')
        record(at, key, body).andExpect(status().isCreated).andExpect(jsonPath("$.id").value(id))      // the same request again: the record first made
        record(at, key).andExpect(status().isConflict)                                                // the same key without the term is another request
        assertThat(records(at).single()["stated_term"].toString()).isEqualTo("2027-03-31")
        assertThat(records(at).map { it["id"].toString() }).containsExactly(id)
        assertThatThrownBy { jdbc.execute("UPDATE assembly.paper_decision SET stated_term = NULL WHERE id = '$id'") }.isInstanceOf(DataAccessException::class.java)
        record(at).andExpect(status().isCreated).andExpect(jsonPath("$.statedTerm").doesNotExist())   // most state none
    }

    @Test
    fun `PM-DEBT-010 a paper decision's remission mark is kept with it, line by line, never changed, and the port answers it`() {
        val at = entrance()
        val (one, two) = UUID.randomUUID() to UUID.randomUUID()
        val id = record(at, body = content.dropLast(1) + ""","remission":{"units":[{"unitId":"$one","ceilingMinor":50000},{"unitId":"$two"}]}}""")
            .andExpect(status().isCreated).andExpect(jsonPath("$.remission.units.length()").value(2)).andExpect(jsonPath("$.remission.decisionId").doesNotExist())
            .andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')
        val mark = checkNotNull(standing.remission(at, id))
        assertThat(mark.decisionId).isEqualTo(id)
        assertThat(mark.of(one)).isEqualTo(RemittedUnit(one, 50_000))
        assertThat(mark.of(two)).isEqualTo(RemittedUnit(two))
        assertThat(standing.remission(at, recorded(at))).isNull()
        assertThat(standing.remission(entrance(), id)).isNull()
        for (change in listOf("UPDATE assembly.remission_mark SET ceiling_minor = 1", "DELETE FROM assembly.remission_mark", "TRUNCATE assembly.remission_mark"))
            assertThatThrownBy { jdbc.execute("$change") }.describedAs(change).isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy {
            jdbc.update("INSERT INTO assembly.remission_mark (id, paper_decision_id, unit_id) VALUES (gen_random_uuid(), ?::uuid, ?::uuid)", id, one)
        }.isInstanceOf(DataAccessException::class.java)   // a unit once per decision
    }

    @Test
    fun `PM-SEC-010 a new custodian of a paper decision is stored sealed, never in plaintext`() {
        val at = entrance()
        record(at).andExpect(status().isCreated).andExpect(jsonPath("$.custodian").value("Иван Иванов"))
        val row = records(at).single()
        assertThat(row["custodian"]).isNull()
        val sealed = row["custodian_sealed"] as ByteArray
        assertThat(String(sealed, Charsets.UTF_8)).doesNotContain("Иван", "Иванов")
        // the basis holds the sealed name, and its hash covers it as stored
        assertThat(row["basis"] as String).contains("шкаф в офиса by sealed:" + java.util.Base64.getEncoder().encodeToString(sealed)).doesNotContain("Иванов")
        assertThat(row["basis_hash"]).isEqualTo(sha256Hex(row["basis"] as String))
    }

    @Test
    fun `PM-SEC-010 a new decision_text is stored sealed, never in plaintext`() {
        val at = entrance()
        val id = record(at).andExpect(status().isCreated).andExpect(jsonPath("$.decisionText").value("Вноска за управление\nи поддръжка"))
            .andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')
        val row = records(at).single()
        assertThat(row["decision_text"]).isNull()
        val sealed = row["decision_text_sealed"] as ByteArray
        assertThat(String(sealed, Charsets.UTF_8)).doesNotContain("Вноска")
        assertThat(row["basis"] as String).endsWith("\nsealed:" + java.util.Base64.getEncoder().encodeToString(sealed)).doesNotContain("Вноска")
        assertThat(row["basis_hash"]).isEqualTo(sha256Hex(row["basis"] as String))
        assertThat(row["id"].toString()).isEqualTo(id)
    }

    @Test
    fun `PM-SEC-004 a record names who made it, and is not changed, removed or emptied by anyone`() {
        val id = recorded(entrance())
        val kept = jdbc.queryForMap("SELECT * FROM assembly.paper_decision WHERE id = ?::uuid", id)
        assertThat(kept["login_subject"]).isEqualTo("operator-p")
        assertThat(kept["login_issuer"]).isEqualTo(PAPER_REALM_IT)
        assertThat(kept["decision_text"]).isNull()
        assertThat(kept["basis_hash"] as String).matches("[0-9a-f]{64}")
        for (attempt in listOf("UPDATE assembly.paper_decision SET custodian = 'друг' WHERE id = '$id'", "DELETE FROM assembly.paper_decision WHERE id = '$id'", "TRUNCATE assembly.paper_decision"))
            assertThatThrownBy { jdbc.execute(attempt) }.describedAs(attempt).isInstanceOf(DataAccessException::class.java).hasMessageContaining("paper_decision")
        assertThat(jdbc.queryForMap("SELECT * FROM assembly.paper_decision WHERE id = ?::uuid", id)).usingRecursiveComparison().isEqualTo(kept)   // bytea compared by content
    }

    private fun correct(entrance: UUID, id: String, reason: String = "грешно преписан текст", key: String = UUID.randomUUID().toString()) = mvc.perform(
        post("/api/assembly/entrances/$entrance/paper-decisions/$id/corrections").contentType(MediaType.APPLICATION_JSON)
            .content("""{"reason":"$reason","decision":${content.replace("Вноска за управление", "Вноска за поддръжка")}}""")
            .header("Idempotency-Key", key).with(jwt().jwt { it.subject("operator-p").issuer(PAPER_REALM_IT) }),
    )

    @Test
    fun `PM-SEC-010 a new correction_reason is stored sealed, never in plaintext`() {
        val at = entrance()
        val right = correct(at, recorded(at)).andExpect(status().isCreated).andExpect(jsonPath("$.correctionReason").value("грешно преписан текст"))
            .andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')
        val row = jdbc.queryForMap("SELECT correction_reason, correction_reason_sealed, basis FROM assembly.paper_decision WHERE id = ?::uuid", right)
        assertThat(row["correction_reason"]).isNull()
        assertThat(String(row["correction_reason_sealed"] as ByteArray, Charsets.UTF_8)).doesNotContain("грешно")
        assertThat(row["basis"] as String).doesNotContain("грешно", "Вноска")
    }

    @Test
    fun `PM-SEC-004 a correction supersedes a record without changing it, kept with who and why - and a record is superseded once`() {
        val at = entrance()
        val wrong = recorded(at)
        val kept = jdbc.queryForMap("SELECT * FROM assembly.paper_decision WHERE id = ?::uuid", wrong)
        val key = UUID.randomUUID().toString()
        val right = correct(at, wrong, key = key).andExpect(status().isCreated).andExpect(jsonPath("$.supersedes").value(wrong))
            .andExpect(jsonPath("$.correctionReason").value("грешно преписан текст")).andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')
        correct(at, wrong, key = key).andExpect(status().isCreated).andExpect(jsonPath("$.id").value(right))   // the same request again: the same record
        assertThat(jdbc.queryForMap("SELECT * FROM assembly.paper_decision WHERE id = ?::uuid", wrong)).usingRecursiveComparison().isEqualTo(kept)   // bytea compared by content
        val correction = jdbc.queryForMap("SELECT * FROM assembly.paper_decision WHERE id = ?::uuid", right)
        assertThat(correction["supersedes"].toString()).isEqualTo(wrong)
        // Rule: PM-SEC-010 — why it was corrected is stored sealed alone
        assertThat(correction["correction_reason"]).isNull()
        assertThat(correction["login_subject"]).isEqualTo("operator-p")
        assertThat(correction["recorded_at"]).isNotNull()

        correct(at, wrong).andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-SEC-004"))   // superseded once: a chain, not a fork
        correct(at, right, reason = " ").andExpect(status().isBadRequest)                                      // a reason is required
        correct(entrance(), right).andExpect(status().isNotFound)                                              // another entrance's record
        correct(at, right).andExpect(status().isCreated)                                                       // the correction is corrected in turn
        assertThat(records(at)).hasSize(3)
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO assembly.paper_decision (id, entrance_id, decision_text, protocol_date, protocol_ref, archive_location, custodian, custodian_sealed, decision_text_sealed, basis, basis_hash, " +
                    "law_version, engine_version, recorded_at, deciding_body, supersedes, correction_reason) SELECT gen_random_uuid(), entrance_id, decision_text, protocol_date, " +
                    "protocol_ref, archive_location, custodian, custodian_sealed, decision_text_sealed, basis, basis_hash, law_version, engine_version, recorded_at, deciding_body, id, 'again' FROM assembly.paper_decision WHERE id = ?::uuid",
                wrong,
            )
        }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("paper_decision_superseded_once")
        for (attempt in listOf("UPDATE assembly.paper_decision SET supersedes = NULL, correction_reason = NULL WHERE id = '$right'", "DELETE FROM assembly.paper_decision WHERE id = '$wrong'"))
            assertThatThrownBy { jdbc.execute(attempt) }.describedAs(attempt).isInstanceOf(DataAccessException::class.java)
    }

    @Test
    fun `PM-SEC-004 the log of who read a custodian is not changed, removed or emptied by anyone`() {
        val block = entrance()
        val id = UUID.randomUUID()
        jdbc.update("INSERT INTO assembly.paper_decision_read (id, entrance_id, at, outcome) VALUES (?, ?, now(), 'OPEN')", id, block)
        val kept = jdbc.queryForMap("SELECT * FROM assembly.paper_decision_read WHERE id = ?", id)
        jdbc.update("UPDATE assembly.paper_decision_read SET outcome = 'SERVED', login_subject = 'x', rule_id = 'PM-SEC-002' WHERE id = ?", id)
        jdbc.update("DELETE FROM assembly.paper_decision_read WHERE id = ?", id)
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.paper_decision_read") }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("is not emptied")
        assertThat(jdbc.queryForMap("SELECT * FROM assembly.paper_decision_read WHERE id = ?", id)).isEqualTo(kept)
        assertThatThrownBy { jdbc.update("INSERT INTO assembly.paper_decision_read (id, entrance_id, at, outcome) VALUES (gen_random_uuid(), ?, now(), 'SERVED')", block) }
            .isInstanceOf(DataAccessException::class.java)   // a name served names its reader
    }

    @Test
    fun `PM-SEC-004 a read of the log is kept as the rest are - not changed, removed or emptied, oldest first, and never OPEN`() {
        val block = entrance()
        val older = UUID.randomUUID()
        val log = UUID.randomUUID()
        jdbc.update("INSERT INTO assembly.paper_decision_read (id, entrance_id, at, outcome) VALUES (?, ?, now() - interval '1 hour', 'OPEN')", older, block)
        jdbc.update("INSERT INTO assembly.paper_decision_read (id, entrance_id, login_subject, at, outcome, rule_id, read_of) VALUES (?, ?, 'login-ctl', now(), 'SERVED', 'PM-GOV-008', 'LOG')", log, block)
        val kept = jdbc.queryForMap("SELECT * FROM assembly.paper_decision_read WHERE id = ?", log)
        jdbc.update("UPDATE assembly.paper_decision_read SET read_of = 'CUSTODIAN' WHERE id = ?", log)
        jdbc.update("DELETE FROM assembly.paper_decision_read WHERE id = ?", log)
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.paper_decision_read") }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("is not emptied")
        assertThat(jdbc.queryForMap("SELECT * FROM assembly.paper_decision_read WHERE id = ?", log)).isEqualTo(kept)
        assertThat(readLog.findByEntranceIdOrderByAtAscIdAsc(block).map { it.id to it.readOf }).containsExactly(older to "CUSTODIAN", log to "LOG")   // a row from before the column reads CUSTODIAN
        for (refused in listOf("'OPEN', NULL, 'LOG'", "'SERVED', 'PM-SEC-001', 'ELSE'"))
            assertThatThrownBy { jdbc.update("INSERT INTO assembly.paper_decision_read (id, entrance_id, at, outcome, rule_id, read_of) VALUES (gen_random_uuid(), ?, now(), $refused)", block) }
                .describedAs(refused).isInstanceOf(DataAccessException::class.java)
    }

    @Test
    fun `PM-GOV-008 the controller's read of the log is entered and returned last as LOG, and a refused read enters nothing`() {
        val block = entrance()
        val controller = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, block, "Мария Иванова") }
        logins.tie(PAPER_REALM_IT, "login-ctl-p", controller)
        jdbc.update(sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'CTL', ?, current_date - 30, current_date + 300)"), block, controller)
        jdbc.update("INSERT INTO assembly.paper_decision_read (id, entrance_id, at, outcome) VALUES (gen_random_uuid(), ?, now() - interval '1 hour', 'OPEN')", block)
        fun log(subject: String) = mvc.perform(get("/api/assembly/entrances/$block/paper-decisions/reads").with(jwt().jwt { it.subject(subject).issuer(PAPER_REALM_IT) }))
        for (refused in listOf("someone-else", "operator-p")) log(refused).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-002"))
        assertThat(readLog.findByEntranceIdOrderByAtAscIdAsc(block)).hasSize(1)
        log("login-ctl-p").andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].readOf").value("CUSTODIAN")).andExpect(jsonPath("$[1].readOf").value("LOG")).andExpect(jsonPath("$[1].outcome").value("SERVED"))
            .andExpect(jsonPath("$[1].actor").value(controller.toString())).andExpect(jsonPath("$[1].ruleId").value("PM-GOV-008"))
        assertThat(readLog.findByEntranceIdOrderByAtAscIdAsc(block).map { it.readOf }).containsExactly("CUSTODIAN", "LOG")
    }

    @Test
    fun `PM-DOC-007 the table itself takes no record without its archive location or custodian`() {
        val block = entrance()
        val insert = "INSERT INTO assembly.paper_decision (id, entrance_id, decision_text, protocol_date, protocol_ref, archive_location, custodian, basis, basis_hash, law_version, engine_version, recorded_at, deciding_body) " +
            "VALUES (gen_random_uuid(), '$block', 'т', DATE '2026-03-14', 'п', %s, %s, 'б', '${"a".repeat(64)}', 'л', 'е', now(), 'GENERAL_ASSEMBLY')"
        for ((location, custodian) in listOf("NULL" to "'к'", "' '" to "'к'", "'м'" to "NULL", "'м'" to "' '"))
            assertThatThrownBy { jdbc.update(insert.format(location, custodian)) }.isInstanceOf(DataAccessException::class.java)
        jdbc.update(insert.format("'м'", "'к'"))   // the one the rest differ from: only the refused field refuses it
    }

    @Test
    fun `PM-SEC-001 an entrance nobody registered is a 404, said to the administrator`() {
        record(UUID.randomUUID()).andExpect(status().isNotFound).andExpect(jsonPath("$.error").isNotEmpty)
    }

    @Test
    fun `PM-SYS-014 replaying a recorded paper decision twice records it once - the same key and request answer with the record first made`() {
        val block = entrance()
        val key = UUID.randomUUID().toString()
        val first = record(block, key).andExpect(status().isCreated).andReturn().response.contentAsString
        for (again in 1..2) assertThat(record(block, key).andExpect(status().isCreated).andReturn().response.contentAsString).isEqualTo(first)
        assertThat(records(block)).hasSize(1)
        assertThat(keys(block).single()["operation"]).isEqualTo("RECORD_PAPER_DECISION")
        record(block).andExpect(status().isCreated)   // another key is another record: the same protocol may be transcribed twice only on purpose
        assertThat(records(block)).hasSize(2)
    }

    @Test
    fun `PM-SYS-014 a paper decision's key is refused for another request or operation, and one without an Idempotency-Key is a 400`() {
        val block = entrance()
        val key = UUID.randomUUID().toString()
        record(block, key).andExpect(status().isCreated)
        record(block, key, body = content.replace("Иван Иванов", "Мария Иванова")).andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("Idempotency-Key $key was used for another request (PM-SYS-014)"))
        val vote = UUID.randomUUID().toString()
        jdbc.update("INSERT INTO assembly.vote_request_key (id, entrance_id, idempotency_key, operation, request_hash, kept_at) VALUES (gen_random_uuid(), ?, ?, 'RECORD_VOTE', 'h', now())", block, vote)
        record(block, vote).andExpect(status().isConflict)
        record(block, key = null).andExpect(status().isBadRequest)
        record(block, key = " ").andExpect(status().isBadRequest)
        assertThat(records(block)).hasSize(1)
        assertThat(keys(block)).hasSize(2)
    }

    @Test
    fun `PM-SEC-004 a replayed paper decision adds no record and edits none - its record names the key, which is never changed or removed`() {
        val block = entrance()
        val key = UUID.randomUUID().toString()
        record(block, key).andExpect(status().isCreated)
        val (made, kept) = records(block) to keys(block)
        assertThat(made.single()["request_key_id"]).isEqualTo(kept.single()["id"])
        record(block, key).andExpect(status().isCreated)
        jdbc.update("UPDATE assembly.vote_request_key SET request_hash = 'x' WHERE entrance_id = ?", block)
        jdbc.update("DELETE FROM assembly.vote_request_key WHERE entrance_id = ?", block)
        assertThatThrownBy { jdbc.update("UPDATE assembly.paper_decision SET request_key_id = NULL WHERE entrance_id = ?", block) }.isInstanceOf(DataAccessException::class.java)
        assertThat(records(block)).usingRecursiveComparison().isEqualTo(made)
        assertThat(keys(block)).isEqualTo(kept)
    }

    @Test
    fun `PM-SEC-001 a replayed paper decision is answered only to the administrator - the policy is asked before the key is looked up`() {
        val block = entrance()
        val key = UUID.randomUUID().toString()
        record(block, key).andExpect(status().isCreated)
        record(block, key, subject = "someone-else").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
            .andExpect(jsonPath("$.id").doesNotExist())
        record(block, " ", subject = "someone-else").andExpect(status().isForbidden)
        assertThat(records(block)).hasSize(1)
    }
}
