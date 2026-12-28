package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.LocalDate
import java.util.UUID
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import zues.app.assembly.SpendingMark
import zues.app.assembly.SpendingPurpose
import zues.app.assembly.StandingAuthorisation

/**
 * The repair fund against real PostgreSQL: money paid into the fund's account is its balance and cash is
 * not, a signed-off disbursement is committed and no longer available (PM-FUND-009), an emergency beyond
 * the available balance is refused (PM-FUND-008), a payout lowers the balance and what is committed alike
 * while a cancellation frees what was committed (PM-FUND-007, PM-FUND-009), a handover statement is stored as
 * issued and never changed (PM-FUND-010), and each of the tables' own checks refuses its violation. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class FundPersistenceIT {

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
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var sealing: MoneyFieldsToSeal
    @MockitoBean lateinit var decisions: GaDecisions
    @MockitoBean lateinit var signer: QesSigner                                         // the signing port's fake adapter (ADR-015)
    @MockitoBean lateinit var floors: FundFloors     // not this IT's subject: no fund floor is checked (PM-FUND-002) — TariffVersionIT checks the law's

    @BeforeEach
    fun everyCitedDecisionPassed() {
        whenever(decisions.passed(any(), any())).thenReturn(true)
        decisions.carriesSplitKeys()
        whenever(decisions.spending(any(), any())).thenReturn(SpendingMark(SpendingPurpose.WORKS))    // a decision that lets works be paid for (PM-FUND-006)
    }

    private fun postFor(path: String, body: String, field: String): UUID {
        val response = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated).andReturn().response.contentAsString
        val node = json.readTree(response).get(field)
        return UUID.fromString((if (node.isArray) node.get(0) else node).asText())
    }

    private fun newKey() = UUID.randomUUID().toString()

    private fun disburse(entranceId: UUID, body: String, key: String = newKey()) = mvc.perform(
        post("/api/money/entrances/$entranceId/fund/disbursements").header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content(body),
    )

    private fun pay(entranceId: UUID, unitId: UUID, amountMinor: Long, into: String) =
        mvc.perform(
            post("/api/money/entrances/$entranceId/payments").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"unitId":"$unitId","amountMinor":$amountMinor,"valueDate":"2026-09-01","receivedInto":"$into"}"""),
        ).andExpect(status().isCreated)

    private data class Seeded(val entranceId: UUID, val unitId: UUID, val chair: UUID, val fundAccountId: UUID)

    /** An entrance with one flat and a repair fund account held by its chair. */
    private fun entranceWithFund(): Seeded {
        val entranceId = postFor("/api/registry/entrances", """{"address":"ул. Оборище 12","label":"А","managementForm":"GA"}""", "entranceId")
        val unitId = postFor(
            "/api/registry/entrances/$entranceId/units",
            """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}""", "unitIds",
        )
        val chair = postFor("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Иван Петров"}""", "partyId")
        val iban = "BG80BNBG${"%014d".format(System.nanoTime() % 100_000_000_000_000)}"
        val fundAccountId = postFor(
            "/api/money/entrances/$entranceId/fund-accounts",
            """{"iban":"$iban","purpose":"REPAIR_RENEWAL","holderName":"Иван Петров","holderKind":"ASSOCIATION","holderPartyId":"$chair"}""", "fundAccountId",
        )
        return Seeded(entranceId, unitId, chair, fundAccountId)
    }

    @Test
    fun `PM-FUND-007 PM-FUND-008 PM-FUND-009 money in is the balance, a signed-off disbursement is committed, an emergency is capped`() {
        val (entranceId, unitId, chair) = entranceWithFund()
        pay(entranceId, unitId, 50_000, "REPAIR_RENEWAL")
        pay(entranceId, unitId, 7_000, "CASH")                                         // cash is not in the fund's account

        disburse(entranceId, """{"amountMinor":20000,"purpose":"WORKS","decisionId":"GA-2026-7"}""")
            .andExpect(status().isCreated)
        disburse(entranceId, """{"amountMinor":30001,"purpose":"WORKS","emergencyJustification":"the roof leaks"}""")
            .andExpect(status().isConflict)                                          // 30 000 is available
        disburse(entranceId, """{"amountMinor":30000,"purpose":"WORKS","emergencyJustification":"the roof leaks"}""")
            .andExpect(status().isCreated)

        mvc.perform(get("/api/money/entrances/$entranceId/fund"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.balanceMinor").value(50_000))
            .andExpect(jsonPath("$.committedMinor").value(50_000))
            .andExpect(jsonPath("$.availableMinor").value(0))
            .andExpect(jsonPath("$.disbursements.length()").value(2))
    }

    @Test
    fun `PM-FUND-006 PM-FUND-007 PM-FUND-008 the table refuses a disbursement without its basis, one check at a time`() {
        val (entranceId, _, chair, fundAccountId) = entranceWithFund()
        fun insert(purpose: String, decision: String?, emergency: String?, measure: String?) = jdbc.update(
            "INSERT INTO fund_disbursement (id, entrance_id, fund_account_id, amount_minor, purpose, decision_id, emergency_justification, " +
                "passport_measure, authorised_by, status, committed_on) VALUES (?, ?, ?, 100, ?, ?, ?, ?, ?, 'COMMITTED', ?)",
            UUID.randomUUID(), entranceId, fundAccountId, purpose, decision, emergency, measure, chair, LocalDate.parse("2026-09-29"),
        )
        for ((row, constraint) in listOf(
            listOf("WORKS", null, null, null) to "fund_disbursement_decision_or_emergency",
            listOf("WORKS", "GA-2026-7", "the roof leaks", null) to "fund_disbursement_decision_or_emergency",
            listOf("GA_PURPOSE", null, "the roof leaks", null) to "fund_disbursement_emergency_is_works",
            listOf("PASSPORT_MEASURE", "GA-2026-7", null, null) to "fund_disbursement_measure_named",
            listOf("WORKS", "   ", null, null) to "fund_disbursement_decision_not_blank",
            listOf("WORKS", null, " ", null) to "fund_disbursement_justification_not_blank",
            listOf("PASSPORT_MEASURE", "GA-2026-7", null, "\t") to "fund_disbursement_measure_not_blank",
        )) {
            assertThatThrownBy { insert(row[0]!!, row[1], row[2], row[3]) }
                .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining(constraint)
        }
        for ((values, constraint) in listOf(
            "0, 'WORKS'" to "fund_disbursement_amount_minor_check",
            "100, 'PARTY'" to "fund_disbursement_purpose_check",
        )) {
            assertThatThrownBy {
                jdbc.update(
                    "INSERT INTO fund_disbursement (id, entrance_id, fund_account_id, amount_minor, purpose, decision_id, authorised_by, status, committed_on) " +
                        "VALUES (gen_random_uuid(), '$entranceId', '$fundAccountId', $values, 'GA-2026-7', '$chair', 'COMMITTED', DATE '2026-09-29')",
                )
            }.isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining(constraint)
        }
        insert("WORKS", null, "the roof leaks", null)                                    // an emergency repair, justified, is accepted
    }

    private fun signedOff(entranceId: UUID, body: String): Pair<UUID, String> {
        val response = disburse(entranceId, body).andExpect(status().isCreated).andReturn().response.contentAsString
        val node = json.readTree(response)
        return UUID.fromString(node.get("id").asText()) to node.get("committedOn").asText()
    }

    private fun act(entranceId: UUID, disbursementId: UUID, verb: String, body: String, key: String = newKey()) = mvc.perform(
        post("/api/money/entrances/$entranceId/fund/disbursements/$disbursementId/$verb").header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content(body),
    )

    @Test
    fun `PM-FUND-007 PM-FUND-009 a payout lowers the balance and what is committed alike, a cancellation frees what was committed`() {
        val (entranceId, unitId, chair) = entranceWithFund()
        pay(entranceId, unitId, 50_000, "REPAIR_RENEWAL")
        val (works, signedOn) = signedOff(entranceId, """{"amountMinor":20000,"purpose":"WORKS","decisionId":"GA-2026-7"}""")
        val (roof, _) = signedOff(entranceId, """{"amountMinor":10000,"purpose":"WORKS","emergencyJustification":"the roof leaks"}""")

        act(entranceId, works, "pay", """{"paidOn":"$signedOn"}""")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("PAID"))
            .andExpect(jsonPath("$.paidOn").value(signedOn))
            .andExpect(jsonPath("$.paidBy").value(chair.toString()))
        act(entranceId, works, "pay", """{"paidOn":"$signedOn"}""").andExpect(status().isConflict)   // once
        act(entranceId, roof, "cancel", """{"reason":"the roofer found no leak"}""")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("CANCELLED"))
        act(entranceId, roof, "pay", """{"paidOn":"$signedOn"}""").andExpect(status().isConflict)    // cancelled stays cancelled

        mvc.perform(get("/api/money/entrances/$entranceId/fund"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.balanceMinor").value(30_000))
            .andExpect(jsonPath("$.committedMinor").value(0))
            .andExpect(jsonPath("$.availableMinor").value(30_000))
        val legs = jdbc.queryForList("SELECT account, amount_minor FROM posting WHERE journal_id = ?", works)
            .associate { it["account"] as String to (it["amount_minor"] as Number).toLong() }
        assertThat(legs).isEqualTo(mapOf("BANK:REPAIR_RENEWAL" to -20_000L, "EXPENSE:REPAIR_FUND" to 20_000L))
    }

    @Test
    fun `PM-FUND-007 PM-FUND-009 the table refuses a payout or a cancellation it cannot account for, one check at a time`() {
        val (entranceId, _, chair) = entranceWithFund()
        val (open, signedOn) = signedOff(entranceId, """{"amountMinor":100,"purpose":"WORKS","decisionId":"GA-2026-7"}""")
        val day = "DATE '$signedOn'"
        fun update(set: String) = jdbc.update("UPDATE fund_disbursement SET $set WHERE id = '$open'")
        for ((set, constraint) in listOf(
            "status = 'SETTLED'" to "fund_disbursement_status_check",
            "paid_on = $day, paid_by = '$chair'" to "fund_disbursement_paid_dated",                       // a date, but not PAID
            "status = 'PAID'" to "fund_disbursement_paid_dated",                                           // PAID, but no date
            "status = 'PAID', paid_on = $day" to "fund_disbursement_paid_by_recorded",
            "status = 'PAID', paid_on = $day - 1, paid_by = '$chair'" to "fund_disbursement_paid_after_signed",
            "status = 'CANCELLED'" to "fund_disbursement_cancelled_dated",
            "status = 'CANCELLED', cancelled_on = $day, cancel_reason = 'revoked'" to "fund_disbursement_cancelled_by_recorded",
            "status = 'CANCELLED', cancelled_on = $day, cancelled_by = '$chair'" to "fund_disbursement_cancel_reason_recorded",
            "status = 'CANCELLED', cancelled_on = $day, cancelled_by = '$chair', cancel_reason = ' '" to "fund_disbursement_cancel_reason_not_blank",
            "status = 'CANCELLED', cancelled_on = $day - 1, cancelled_by = '$chair', cancel_reason = 'revoked'" to "fund_disbursement_cancelled_after_signed",
            "amount_minor = 99" to "stands as signed off, and is not rewritten",
        )) {
            assertThatThrownBy { update(set) }.isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining(constraint)
        }
        update("status = 'CANCELLED', cancelled_on = $day, cancelled_by = '$chair', cancel_reason = 'revoked'")   // fully recorded: accepted
        assertThatThrownBy { update("status = 'COMMITTED', cancelled_on = NULL, cancelled_by = NULL, cancel_reason = NULL") }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("is already CANCELLED, and closes once")
    }

    @Test
    fun `a fund write repeated with its Idempotency-Key returns the first record and writes nothing, and a reused key is refused`() {   // DEVBRIEF §8 (#58)
        val (entranceId, unitId, chair) = entranceWithFund()
        val successor = postFor("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")
        pay(entranceId, unitId, 50_000, "REPAIR_RENEWAL")
        val works = """{"amountMinor":20000,"purpose":"WORKS","decisionId":"GA-2026-7"}"""
        fun count(table: String) = jdbc.queryForObject("SELECT count(*) FROM $table WHERE entrance_id = ?", Long::class.java, entranceId)

        val first = json.readTree(disburse(entranceId, works, "k-commit").andExpect(status().isCreated).andReturn().response.contentAsString)
        val id = UUID.fromString(first.get("id").asText())
        val signedOn = first.get("committedOn").asText()
        disburse(entranceId, works, "k-commit").andExpect(status().isCreated).andExpect(jsonPath("$.id").value(id.toString()))
        assertThat(count("fund_disbursement")).isEqualTo(1)
        disburse(entranceId, works.replace("20000", "20001"), "k-commit")
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("Idempotency-Key was already used for a different request"))
        disburse(entranceId, works, " ").andExpect(status().isBadRequest)

        val paying = """{"paidOn":"$signedOn"}"""
        act(entranceId, id, "pay", paying, "k-pay").andExpect(status().isOk).andExpect(jsonPath("$.status").value("PAID"))
        act(entranceId, id, "pay", paying, "k-pay").andExpect(status().isOk).andExpect(jsonPath("$.status").value("PAID"))   // the answer, not a 409
        assertThat(jdbc.queryForObject("SELECT count(*) FROM posting WHERE journal_id = ?", Long::class.java, id)).isEqualTo(2)   // one payout journal
        act(entranceId, id, "cancel", """{"reason":"revoked"}""", "k-pay").andExpect(status().isConflict)   // a payout's key
        act(entranceId, id, "pay", paying, "k-commit").andExpect(status().isConflict)                                             // a sign-off's key
        mvc.perform(get("/api/money/entrances/$entranceId/fund")).andExpect(jsonPath("$.balanceMinor").value(30_000))

        val roof = UUID.fromString(
            json.readTree(disburse(entranceId, works, "k-roof").andReturn().response.contentAsString).get("id").asText(),
        )
        val cancelling = """{"reason":"the roofer found no leak"}"""
        act(entranceId, roof, "cancel", cancelling, "k-cancel").andExpect(status().isOk).andExpect(jsonPath("$.status").value("CANCELLED"))
        act(entranceId, roof, "cancel", cancelling, "k-cancel").andExpect(status().isOk).andExpect(jsonPath("$.status").value("CANCELLED"))
        disburse(entranceId, works, "k-roof").andExpect(status().isCreated).andExpect(jsonPath("$.status").value("CANCELLED"))   // as it stands now
        act(entranceId, roof, "pay", paying, "k-pay").andExpect(status().isConflict)                                             // another disbursement's key

        val statements = "/api/money/entrances/$entranceId/fund/handover-statements"
        fun issue(bank: Long, key: String) = mvc.perform(
            post(statements).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("""{"handoverOn":"$signedOn","outgoingPartyId":"$chair","incomingPartyId":"$successor","bankBalanceMinor":$bank}"""),
        )
        val issued = issue(30_000, "k-handover").andExpect(status().isCreated).andReturn().response.contentAsString
        assertThat(issue(30_000, "k-handover").andExpect(status().isCreated).andReturn().response.contentAsString).isEqualTo(issued)
        assertThat(count("fund_handover_statement")).isEqualTo(1)
        issue(29_000, "k-handover").andExpect(status().isConflict)
        issue(30_000, "k-commit").andExpect(status().isConflict)

        // Another entrance's key of the same text is its own: keys are kept per entrance.
        val (otherEntrance, _, otherChair) = entranceWithFund()
        val theirs = disburse(otherEntrance, works.replace(chair.toString(), otherChair.toString()), "k-commit")
            .andExpect(status().isCreated).andReturn().response.contentAsString
        assertThat(json.readTree(theirs).get("id").asText()).isNotEqualTo(id.toString())
        act(otherEntrance, id, "pay", paying, "k-pay").andExpect(status().isNotFound)       // neither this entrance's key nor its disbursement

        // The table keeps a key as it was first used.
        assertThat(count("fund_request_key")).isEqualTo(5)
        jdbc.update("UPDATE fund_request_key SET request_hash = 'x' WHERE entrance_id = ?", entranceId)   // ignored
        jdbc.update("DELETE FROM fund_request_key WHERE entrance_id = ?", entranceId)                     // ignored
        disburse(entranceId, works, "k-commit").andExpect(status().isCreated).andExpect(jsonPath("$.id").value(id.toString()))
        assertThat(count("fund_disbursement")).isEqualTo(2)
    }

    @Test
    fun `PM-FUND-010 a handover statement is stored as issued, reconciled against the bank or not, and never changed`() {
        val (entranceId, unitId, chair) = entranceWithFund()
        val successor = postFor("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")
        pay(entranceId, unitId, 50_000, "REPAIR_RENEWAL")
        val (works, signedOn) = signedOff(entranceId, """{"amountMinor":20000,"purpose":"WORKS","decisionId":"GA-2026-7"}""")
        act(entranceId, works, "pay", """{"paidOn":"$signedOn"}""").andExpect(status().isOk)
        signedOff(entranceId, """{"amountMinor":5000,"purpose":"WORKS","decisionId":"GA-2026-8"}""")   // unpaid: inherited
        val statements = "/api/money/entrances/$entranceId/fund/handover-statements"
        fun issue(incoming: UUID, bank: Long) = mvc.perform(
            post(statements).header("Idempotency-Key", newKey()).contentType(MediaType.APPLICATION_JSON)
                .content("""{"handoverOn":"$signedOn","outgoingPartyId":"$chair","incomingPartyId":"$incoming","bankBalanceMinor":$bank}"""),
        )

        val first = issue(successor, 30_000)
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.statement.receivedMinor").value(50_000))
            .andExpect(jsonPath("$.statement.paidOutMinor").value(20_000))
            .andExpect(jsonPath("$.statement.closingMinor").value(30_000))
            .andExpect(jsonPath("$.statement.reconciled").value(true))
            .andExpect(jsonPath("$.statement.committedMinor").value(5_000))
            .andExpect(jsonPath("$.statement.inherited.length()").value(1))
            .andReturn().response.contentAsString
        val second = issue(successor, 29_000)                                            // the bank shows less: stored all the same
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.statement.reconciled").value(false))
            .andExpect(jsonPath("$.statement.differenceMinor").value(-1_000))
            .andReturn().response.contentAsString
        issue(UUID.randomUUID(), 30_000)                                                // an unregistered incoming side
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("the statement conflicts with the fund's records, or a party named on it is not registered"))
        val firstId = UUID.fromString(json.readTree(first).get("id").asText())
        val secondId = json.readTree(second).get("id").asText()
        val hash = json.readTree(first).get("basisHash").asText()

        jdbc.update("UPDATE fund_handover_statement SET closing_minor = 0, received_minor = 0 WHERE id = ?", firstId)   // ignored
        jdbc.update("DELETE FROM fund_handover_statement WHERE id = ?", firstId)                                         // ignored
        val readBack = mvc.perform(get("$statements/$firstId"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.basisHash").value(hash))
            .andExpect(jsonPath("$.statement.closingMinor").value(30_000))
            .andReturn().response.contentAsString
        assertThat(BasisJson.hash(json.readTree(readBack).get("basis").asText())).isEqualTo(hash)   // anyone can check the hash
        assertThat(jdbc.queryForObject("SELECT closing_minor FROM fund_handover_statement WHERE id = ?", Long::class.java, firstId)).isEqualTo(30_000)
        mvc.perform(get(statements))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].id").value(secondId))                             // newest first: the correction
            .andExpect(jsonPath("$[1].id").value(firstId.toString()))
    }

    @Test
    fun `PM-FUND-010 both parties sign the statement's hash - SIGNED only with both, once a side, never another hash or another party, never changed`() {
        val (entranceId, unitId, chair) = entranceWithFund()
        val successor = postFor("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")
        pay(entranceId, unitId, 10_000, "REPAIR_RENEWAL")
        val statements = "/api/money/entrances/$entranceId/fund/handover-statements"
        val issued = json.readTree(
            mvc.perform(
                post(statements).header("Idempotency-Key", newKey()).contentType(MediaType.APPLICATION_JSON)
                    .content("""{"handoverOn":"2026-09-15","outgoingPartyId":"$chair","incomingPartyId":"$successor","bankBalanceMinor":10000}"""),
            ).andExpect(status().isCreated).andReturn().response.contentAsString,
        )
        val id = issued.get("id").asText()
        val hash = issued.get("basisHash").asText()
        whenever(signer.provider).thenReturn("fake")
        whenever(signer.sign(any())).thenAnswer { QesResult((it.arguments[0] as QesRequest).hash, "sig", java.time.Instant.now()) }
        fun sign(side: String) = mvc.perform(post("$statements/$id/signatures").contentType(MediaType.APPLICATION_JSON).content("""{"side":"$side"}"""))

        sign("OUTGOING").andExpect(status().isCreated).andExpect(jsonPath("$.status").value("ISSUED"))
        sign("OUTGOING").andExpect(status().isConflict)                                  // a side signs once
        sign("INCOMING").andExpect(status().isCreated).andExpect(jsonPath("$.status").value("SIGNED"))
            .andExpect(jsonPath("$.signatures[0].signerPartyId").value(chair.toString()))
            .andExpect(jsonPath("$.signatures[1].signedHash").value(hash))

        jdbc.update("UPDATE fund_handover_signature SET signed_hash = 'x', signature = 'forged' WHERE statement_id = ?::uuid", id)   // ignored
        jdbc.update("DELETE FROM fund_handover_signature WHERE statement_id = ?::uuid", id)                                         // ignored
        mvc.perform(get("$statements/$id/signatures")).andExpect(jsonPath("$.status").value("SIGNED")).andExpect(jsonPath("$.signatures[0].signature").value("sig"))

        val other = json.readTree(
            mvc.perform(
                post(statements).header("Idempotency-Key", newKey()).contentType(MediaType.APPLICATION_JSON)
                    .content("""{"handoverOn":"2026-09-15","outgoingPartyId":"$chair","incomingPartyId":"$successor","bankBalanceMinor":9000}"""),
            ).andReturn().response.contentAsString,
        ).get("id").asText()
        fun insert(side: String, party: UUID, signedHash: String) = jdbc.update(
            "INSERT INTO fund_handover_signature (id, statement_id, entrance_id, side, signer_party, signed_hash, provider, signature, signed_at, recorded_at) " +
                "VALUES (gen_random_uuid(), ?::uuid, ?, ?, ?, ?, 'fake', 'sig', now(), now())",
            other, entranceId, side, party, signedHash,
        )
        assertThatThrownBy { insert("OUTGOING", chair, hash) }                            // the first statement's hash, not this one's
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("fund_handover_signature_of_its_hash")
        val otherHash = jdbc.queryForObject("SELECT basis_hash FROM fund_handover_statement WHERE id = ?::uuid", String::class.java, other)
        assertThatThrownBy { insert("OUTGOING", successor, otherHash) }                   // the incoming party on the outgoing side
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("signed by the party it names")
        insert("OUTGOING", chair, otherHash)
        assertThatThrownBy { insert("OUTGOING", chair, otherHash) }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("fund_handover_signature_one_per_side")
    }

    @Test
    fun `PM-SEC-010 a new handover statement stores no plaintext holder name`() {
        val (entranceId, statement) = issuedStatement()
        val id = UUID.fromString(statement.get("id").asText())
        val row = jdbc.queryForMap("SELECT basis::text AS basis, basis_hash FROM fund_handover_statement s WHERE id = ?", id)
        val basis = row["basis"] as String
        val plaintext = jdbc.queryForObject(
            "SELECT count(*) FROM fund_handover_statement s WHERE entrance_id = ? AND strpos(row_to_json(s)::text, ?) > 0",
            Long::class.java, entranceId, statement.get("statement").get("holderName").asText(),
        )
        assertThat(plaintext).isZero()
        assertThat(json.readTree(basis).has("holderName")).isFalse()
        assertThat(json.readTree(basis).get("holderNameSealed").asText()).isNotBlank()
        assertThat(row["basis_hash"]).isEqualTo(BasisJson.hash(basis))
    }

    @Test
    fun `PM-SEC-010 the handover statement still reads the holder's name`() {
        val (entranceId, statement) = issuedStatement()
        val path = "/api/money/entrances/$entranceId/fund/handover-statements/${statement.get("id").asText()}"
        val held = json.readTree(mvc.perform(get("/api/money/entrances/$entranceId/fund")).andExpect(status().isOk).andReturn().response.contentAsString)
            .get("holderName").asText()
        assertThat(held).isNotBlank()
        assertThat(statement.get("statement").get("holderName").asText()).isEqualTo(held)
        mvc.perform(get(path)).andExpect(status().isOk).andExpect(jsonPath("$.statement.holderName").value(held))
            .andExpect(jsonPath("$.basisHash").value(statement.get("basisHash").asText()))
    }

    private fun issuedStatement(): Pair<UUID, com.fasterxml.jackson.databind.JsonNode> {
        val (entranceId, _, chair) = entranceWithFund()
        val successor = postFor("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")
        val answer = mvc.perform(
            post("/api/money/entrances/$entranceId/fund/handover-statements").header("Idempotency-Key", newKey()).contentType(MediaType.APPLICATION_JSON)
                .content("""{"handoverOn":"2026-09-15","outgoingPartyId":"$chair","incomingPartyId":"$successor","bankBalanceMinor":0}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return entranceId to json.readTree(answer)
    }

    private fun body(response: org.springframework.test.web.servlet.ResultActions) = json.readTree(response.andReturn().response.contentAsString)

    @Test
    fun `PM-SEC-010 a new emergency_justification, urgent_reason and cancel_reason is stored sealed, never in plaintext`() {
        val (entranceId, unitId, chair) = entranceWithFund()
        whenever(decisions.standingAuthorisation(any(), any())).thenReturn(StandingAuthorisation(100_000))
        pay(entranceId, unitId, 50_000, "REPAIR_RENEWAL")
        val emergency = body(disburse(entranceId, """{"amountMinor":100,"purpose":"WORKS","emergencyJustification":"ап. 1 на Иван Петров тече"}"""))
        val urgent = body(disburse(entranceId, """{"amountMinor":100,"purpose":"WORKS","decisionId":"GA-2026-7","urgentReason":"щранг при Петрови"}"""))
        val id = UUID.fromString(emergency.get("id").asText())
        val cancelled = body(act(entranceId, id, "cancel", """{"reason":"Петров плати сам"}"""))
        assertThat(cancelled.get("cancelReason").asText()).isEqualTo("Петров плати сам")
        for (row in listOf(id, UUID.fromString(urgent.get("id").asText()))) {
            assertThat(jdbc.asStored("money.fund_disbursement", row)).doesNotContain("Петров", "тече", "щранг")
        }
        val read = body(mvc.perform(get("/api/money/entrances/$entranceId/fund")))
        assertThat(read.get("disbursements").map { it.path("emergencyJustification").asText() }).contains("ап. 1 на Иван Петров тече")
        assertThat(read.get("disbursements").map { it.path("urgentReason").asText() }).contains("щранг при Петрови")

        // a signed-off disbursement's sealed words are not replaced, in the SYSTEM scope either
        assertThatThrownBy {
            EntranceScope.within(EntranceScope.System("FundPersistenceIT: a second sealing")) {
                jdbc.update("UPDATE fund_disbursement SET urgent_reason_sealed = decode(repeat('00', 40), 'hex') WHERE id = ?", UUID.fromString(urgent.get("id").asText()))
            }
        }.hasMessageContaining("is not rewritten")

        // the handover statement inherits the justification: its stored basis holds it sealed, and reads it back
        pay(entranceId, unitId, 100, "REPAIR_RENEWAL")
        disburse(entranceId, """{"amountMinor":100,"purpose":"WORKS","emergencyJustification":"покривът над Петрови"}""").andExpect(status().isCreated)
        val successor = postFor("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")
        val statements = "/api/money/entrances/$entranceId/fund/handover-statements"
        val today = java.time.LocalDate.now(java.time.ZoneId.of("Europe/Sofia"))
        val issued = body(
            mvc.perform(
                post(statements).header("Idempotency-Key", newKey()).contentType(MediaType.APPLICATION_JSON)
                    .content("""{"handoverOn":"$today","outgoingPartyId":"$chair","incomingPartyId":"$successor","bankBalanceMinor":0}"""),
            ).andExpect(status().isCreated),
        )
        assertThat(jdbc.asStored("money.fund_handover_statement", UUID.fromString(issued.get("id").asText()))).doesNotContain("Петров", "покривът")
        val again = body(mvc.perform(get("$statements/${issued.get("id").asText()}")).andExpect(status().isOk))
        assertThat(again.get("statement").get("inherited").map { it.path("emergencyJustification").asText() }).contains("покривът над Петрови")
    }

    @Test
    fun `PM-SEC-010 a new signature is stored sealed, never in plaintext, and sealing existing rows twice changes nothing`() {
        val (entranceId, _, chair) = entranceWithFund()
        val successor = postFor("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")
        val statements = "/api/money/entrances/$entranceId/fund/handover-statements"
        val issued = body(
            mvc.perform(
                post(statements).header("Idempotency-Key", newKey()).contentType(MediaType.APPLICATION_JSON)
                    .content("""{"handoverOn":"2026-09-15","outgoingPartyId":"$chair","incomingPartyId":"$successor","bankBalanceMinor":0}"""),
            ),
        ).get("id").asText()
        whenever(signer.provider).thenReturn("fake")
        whenever(signer.sign(any())).thenAnswer { QesResult((it.arguments[0] as QesRequest).hash, "cert CN=Иван Петров", java.time.Instant.now()) }
        mvc.perform(post("$statements/$issued/signatures").contentType(MediaType.APPLICATION_JSON).content("""{"side":"OUTGOING"}""")).andExpect(status().isCreated)
        val signed = jdbc.queryForObject("SELECT id FROM fund_handover_signature WHERE statement_id = ?::uuid", UUID::class.java, issued)!!
        assertThat(jdbc.asStored("money.fund_handover_signature", signed)).doesNotContain("Петров")

        // rows written before the cipher: a signature, and a closed disbursement's reasons
        val oldSignature = jdbc.legacyCopy(
            "money.fund_handover_signature", signed,
            mapOf("side" to "INCOMING", "signer_party" to successor.toString(), "signature" to "cert CN=Мария Иванова", "signature_sealed" to null),
        )
        val (open, day) = signedOff(entranceId, """{"amountMinor":100,"purpose":"WORKS","decisionId":"GA-2026-7"}""")
        val oldDisbursement = jdbc.legacyCopy(
            "money.fund_disbursement", open,
            mapOf("status" to "CANCELLED", "cancelled_on" to day, "cancelled_by" to chair.toString(), "cancel_reason" to "Петров отказа"),
        )
        // neither a plaintext nor a sealed row takes another change, in the SYSTEM scope either
        for (row in listOf(oldSignature, signed)) {
            assertThat(jdbc.update("UPDATE fund_handover_signature SET provider = 'forged' WHERE id = ?", row)).isZero()
            assertThat(jdbc.update("DELETE FROM fund_handover_signature WHERE id = ?", row)).isZero()
        }
        assertThatThrownBy { jdbc.update("UPDATE fund_disbursement SET cancel_reason = 'друго' WHERE id = ?", oldDisbursement) }
            .hasMessageContaining("closes once")
        assertThat(jdbc.update("DELETE FROM fund_disbursement WHERE id = ?", oldDisbursement)).isZero()
        for (table in listOf("fund_handover_signature", "fund_disbursement")) {
            assertThatThrownBy { jdbc.execute("TRUNCATE money.$table CASCADE") }.hasMessageContaining("not emptied")
        }
        // the sealing's own shape in the SYSTEM scope, with another column changed beside it: refused
        val other = "decode(repeat('00', 40), 'hex')"
        val system = EntranceScope.System("FundPersistenceIT: the one-off sealing")
        EntranceScope.within(system) {
            assertThat(
                jdbc.update("UPDATE fund_handover_signature SET signature = NULL, signature_sealed = $other, provider = 'forged' WHERE id = ?", oldSignature),
            ).isZero()
            assertThatThrownBy {
                jdbc.update("UPDATE fund_disbursement SET cancel_reason = NULL, cancel_reason_sealed = $other, amount_minor = 99 WHERE id = ?", oldDisbursement)
            }.hasMessageContaining("closes once")
        }
        // the sealing's own shape from a request's scoped role: refused
        EntranceScope.within(EntranceScope.of(entranceId)) {
            assertThatThrownBy {
                jdbc.update("UPDATE money.fund_handover_signature SET signature = NULL, signature_sealed = decode(repeat('00', 40), 'hex') WHERE id = ?", oldSignature)
            }.hasStackTraceContaining("permission denied")
            assertThatThrownBy {
                jdbc.update("UPDATE money.fund_disbursement SET cancel_reason = NULL, cancel_reason_sealed = decode(repeat('00', 40), 'hex') WHERE id = ?", oldDisbursement)
            }.hasStackTraceContaining("closes once")
        }

        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isGreaterThanOrEqualTo(2)
        val once = listOf(jdbc.asStored("money.fund_handover_signature", oldSignature), jdbc.asStored("money.fund_disbursement", oldDisbursement))
        assertThat(once.joinToString()).doesNotContain("Петров", "Иванова")
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        assertThat(listOf(jdbc.asStored("money.fund_handover_signature", oldSignature), jdbc.asStored("money.fund_disbursement", oldDisbursement))).isEqualTo(once)
        // a sealed value is not sealed again with other bytes
        EntranceScope.within(system) {
            for (row in listOf(oldSignature, signed)) {
                assertThat(jdbc.update("UPDATE fund_handover_signature SET signature_sealed = $other WHERE id = ?", row)).isZero()
            }
            assertThatThrownBy { jdbc.update("UPDATE fund_disbursement SET cancel_reason_sealed = $other WHERE id = ?", oldDisbursement) }
                .hasMessageContaining("closes once")
        }
        mvc.perform(get("$statements/$issued/signatures")).andExpect(jsonPath("$.signatures[1].signature").value("cert CN=Мария Иванова"))
    }

    @Test
    fun `PM-FUND-010 the table refuses a handover statement that does not reconcile or name two sides, one check at a time`() {
        val (entranceId, _, chair, fundAccountId) = entranceWithFund()
        val successor = postFor("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")
        val valid = linkedMapOf(
            "id" to "gen_random_uuid()", "entrance_id" to "'$entranceId'", "fund_account_id" to "'$fundAccountId'", "period_from" to "NULL",
            "handover_on" to "DATE '2026-09-15'", "outgoing_party" to "'$chair'", "incoming_party" to "'$successor'",
            "opening_minor" to "0", "received_minor" to "100", "paid_out_minor" to "40", "closing_minor" to "60", "bank_minor" to "60",
            "committed_minor" to "0", "basis" to "'{}'", "basis_hash" to "'h'", "law_version" to "'1.3'", "engine_version" to "'0.2.0'",
            "issued_on" to "DATE '2026-09-29'", "issued_at" to "now()",
        )
        fun insert(overrides: Map<String, String>) = (valid + overrides).let { row ->
            jdbc.update("INSERT INTO fund_handover_statement (${row.keys.joinToString()}) VALUES (${row.values.joinToString()})")
        }
        for ((overrides, constraint) in listOf(
            mapOf("incoming_party" to "'$chair'") to "fund_handover_statement_parties_differ",
            mapOf("closing_minor" to "61") to "fund_handover_statement_reconciles",
            mapOf("closing_minor" to "59") to "fund_handover_statement_reconciles",
            mapOf("period_from" to "DATE '2026-09-16'") to "fund_handover_statement_period",
            mapOf("issued_on" to "DATE '2026-09-14'") to "fund_handover_statement_not_ahead",
            mapOf("paid_out_minor" to "-1", "closing_minor" to "101") to "fund_handover_statement_paid_out_not_negative",
            mapOf("committed_minor" to "-1") to "fund_handover_statement_committed_not_negative",
        )) {
            assertThatThrownBy { insert(overrides) }.isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining(constraint)
        }
        insert(emptyMap())                                                                // reconciled, between two sides: accepted
        insert(mapOf("period_from" to "DATE '2026-09-15'"))                              // a one-day period
        insert(mapOf("received_minor" to "-10", "closing_minor" to "-50"))               // net receipts may be negative: a reversal
    }

    @Test
    fun `PM-PMC-008 PM-FUND-005 an entrance's journal is read whole and balanced from Postgres, with nothing of another entrance — and the operating account's balance apart from the fund's`() {
        val (entranceId, unitId, chair) = entranceWithFund()
        val other = entranceWithFund()
        val iban = "BG80BNBG${"%014d".format(System.nanoTime() % 100_000_000_000_000)}"
        postFor(
            "/api/money/entrances/$entranceId/fund-accounts",
            """{"iban":"$iban","purpose":"OPERATING","holderName":"Иван Петров","holderKind":"MANAGER","holderPartyId":"$chair"}""", "fundAccountId",
        )
        pay(entranceId, unitId, 50_000, "REPAIR_RENEWAL")                              // dated 2026-09-01
        pay(entranceId, unitId, 12_000, "OPERATING")
        pay(other.entranceId, other.unitId, 9_000, "REPAIR_RENEWAL")                   // another entrance's money
        val (works, signedOn) = signedOff(entranceId, """{"amountMinor":20000,"purpose":"WORKS","decisionId":"GA-2026-7"}""")
        act(entranceId, works, "pay", """{"paidOn":"$signedOn"}""").andExpect(status().isOk)
        mvc.perform(                                                                     // October's run, after the payments: a third kind of journal
            post("/api/money/entrances/$entranceId/charge-runs").contentType(MediaType.APPLICATION_JSON).content(
                json.writeValueAsString(
                    tariffs.adopted(entranceId, "2026-10", "2026-10-01", lines = listOf(AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 7_000)), decisionId = "GA-2026-7"),
                ),
            ),
        ).andExpect(status().isCreated)

        fun journal(entrance: UUID, from: String, to: String, account: String? = null) = json.readTree(
            mvc.perform(get("/api/money/entrances/$entrance/journal").param("from", from).param("to", to).apply { account?.let { param("account", it) } })
                .andExpect(status().isOk).andReturn().response.contentAsString,
        ).get("journals").toList()
        fun legs(entry: com.fasterxml.jackson.databind.JsonNode) = entry.get("legs").associate { it.get("account").asText() to it.get("amountMinor").asLong() }

        val all = journal(entranceId, "2026-09-01", signedOn)
        assertThat(all.take(2).map { it.get("source").asText() }).containsExactly("PAYMENT", "PAYMENT")   // oldest first: 01.09
        assertThat(all.drop(2).map { it.get("source").asText() }).containsExactlyInAnyOrder("CHARGE_RUN", "FUND_PAYOUT")
        val payout = all.single { it.get("journalId").asText() == works.toString() }
        assertThat(legs(all.single { it.get("source").asText() == "CHARGE_RUN" })).isEqualTo(mapOf("RECEIVABLE" to 7_000L, "INCOME:REPAIR_FUND" to -7_000L))
        assertThat(all).allSatisfy { entry -> assertThat(entry.get("legs").sumOf { it.get("amountMinor").asLong() }).isZero() }
        assertThat(legs(payout)).isEqualTo(mapOf("EXPENSE:REPAIR_FUND" to 20_000L, "BANK:REPAIR_RENEWAL" to -20_000L))
        assertThat(all.flatMap { it.get("legs") }.map { kotlin.math.abs(it.get("amountMinor").asLong()) }).doesNotContain(9_000L)   // PM-PMC-008

        val operating = journal(entranceId, "2026-09-01", signedOn, "BANK:OPERATING")
        assertThat(operating.map(::legs)).containsExactly(mapOf("BANK:OPERATING" to 12_000L, "ADVANCE" to -12_000L))
        assertThat(operating.single().get("legs").single { it.get("account").asText() == "ADVANCE" }.get("unitId").asText()).isEqualTo(unitId.toString())
        assertThat(journal(entranceId, "2026-08-01", "2026-08-31")).isEmpty()
        assertThat(journal(other.entranceId, "2026-09-01", signedOn).map(::legs))
            .containsExactly(mapOf("BANK:REPAIR_RENEWAL" to 9_000L, "ADVANCE" to -9_000L))

        mvc.perform(get("/api/money/entrances/$entranceId/operating-account"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.iban").value(iban))
            .andExpect(jsonPath("$.balanceMinor").value(12_000))                         // not the fund's 30 000
            .andExpect(jsonPath("$.outflowsRecorded").value(false))
        mvc.perform(get("/api/money/entrances/${other.entranceId}/operating-account")).andExpect(status().isNotFound)
    }
}
