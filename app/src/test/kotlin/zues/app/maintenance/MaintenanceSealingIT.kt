package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.SharedPostgres
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.math.BigDecimal
import java.security.MessageDigest
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import java.util.UUID

/**
 * Maintenance's personal values (PM-SEC-010, ADR-017 §2.3): each new one stored only sealed, and those written before the
 * cipher sealed once by the one-off command — read from the raw rows by a connection outside the application. Only the
 * entrance has to exist, for its key: the other references' triggers are off. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class MaintenanceSealingIT {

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

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var sealing: MaintenanceFieldsToSeal
    @Autowired lateinit var cipher: FieldCipher
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var transactions: TransactionTemplate
    @Autowired lateinit var shared: SharedFacilityStore
    @Autowired lateinit var assets: AssetStore
    @Autowired lateinit var tenders: TenderStore
    @Autowired lateinit var orders: WorkOrderStore
    @Autowired lateinit var defects: DefectStore
    @Autowired lateinit var violations: ViolationStore
    @Autowired lateinit var access: AccessRequestStore
    @Autowired lateinit var programmes: EnergyProgrammeStore
    @Autowired lateinit var passports: PassportStore

    private val system = EntranceScope.System("MaintenanceSealingIT: the stores and the one-off sealing")
    private val day = LocalDate.of(2026, 3, 14)
    private val at = Instant.parse("2026-03-14T10:00:00Z")
    private val value = "Иван Иванов ЕТ"

    private fun <T> connected(work: (java.sql.Connection) -> T): T =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use(work)

    private fun update(statement: String): Int = connected { c -> c.createStatement().use { it.executeUpdate(statement) } }

    private fun raw(table: String, column: String, entrance: UUID): Pair<String?, ByteArray?> = connected { c ->
        c.createStatement().use { s ->
            s.executeQuery("SELECT $column, ${column}_sealed FROM $table WHERE entrance_id = '$entrance'").use { it.next(); it.getString(1) to it.getBytes(2) }
        }
    }

    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Шипка ${UUID.randomUUID()}", "А", "GA")).entranceId

    /** [write] through the module's own store, then the raw row: sealed, never in plaintext, and [read] gives it back. */
    private fun storedSealed(field: PersonalField, write: (UUID) -> Unit, read: (UUID) -> String?) {
        val entrance = entrance()
        EntranceScope.within(system) {
            transactions.execute { jdbc.execute("SET LOCAL session_replication_role = replica"); write(entrance) }
            val (plain, sealed) = raw(field.qualified.substringBeforeLast('.'), field.qualified.substringAfterLast('.'), entrance)
            assertThat(plain).isNull()
            assertThat(String(sealed!!, Charsets.UTF_8)).doesNotContain("Иван")
            assertThat(cipher.open(entrance, field, sealed)).isEqualTo(value)
            assertThat(read(entrance)).isEqualTo(value)
        }
    }

    private fun agreement(entrance: UUID, facility: UUID) {
        shared.add(entrance, facility, UUID.randomUUID(), "Котелна", at, null)
        val rep = Participant(entrance, BigDecimal(100), "ОС-1", listOf(Representative(value, true, RepresentativeVote.FOR)))
        shared.agree(entrance, facility, ShareAgreement(UUID.randomUUID(), SharePurpose.OTHER, false, ShareBasis.JOINT_MEETING, day, "m", listOf(rep), "PM-ORG-010", "", "l", "e", at), null)
    }

    @Test
    fun `PM-SEC-010 a new joint_meeting_representative name is stored sealed, never in plaintext`() {
        var held: UUID? = null
        storedSealed(REPRESENTATIVE_NAME, {
            held = it
            agreement(it, UUID.randomUUID())
        }) { e -> jdbc.queryForObject("SELECT name_sealed FROM maintenance.joint_meeting_representative WHERE entrance_id = ?", ByteArray::class.java, e)!!.let { cipher.open(e, REPRESENTATIVE_NAME, it) } }
        // the agreement's basis, kept as long as it, carries the row's sealed bytes and never the name; its hash is of it as stored
        val (basis, hash, sealed) = EntranceScope.within(system) {
            jdbc.queryForObject(
                "SELECT a.basis, a.basis_hash, r.name_sealed FROM maintenance.share_agreement a JOIN maintenance.joint_meeting_representative r ON r.agreement_id = a.id WHERE a.entrance_id = ?",
                { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getBytes(3)) }, held,
            )!!
        }
        assertThat(basis).doesNotContain("Иван").contains("sealed:" + Base64.getEncoder().encodeToString(sealed))
        assertThat(hash).isEqualTo(MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) })
    }

    private fun asset(e: UUID, id: UUID) = assets.addAsset(e, Asset(id, AssetType.LIFT, "Асансьор", at, emptyList(), emptyList()), null)

    @Test
    fun `PM-SEC-010 a new asset_contract contractor is stored sealed, never in plaintext`() = storedSealed(CONTRACTOR_OF_CONTRACT, { e ->
        val id = UUID.randomUUID()
        asset(e, id)
        assets.addContract(e, id, ServiceContract(UUID.randomUUID(), value, null, day, null, at), null)
    }) { assets.assets(it).single().contracts.single().contractor }

    @Test
    fun `PM-SEC-010 a new asset_inspection inspector is stored sealed, never in plaintext`() = storedSealed(INSPECTOR, { e ->
        val id = UUID.randomUUID()
        asset(e, id)
        assets.addInspection(e, id, Inspection(UUID.randomUUID(), day, value, UUID.randomUUID(), InspectionOutcome.PASSED, day, UUID.randomUUID(), at), null)
    }) { assets.assets(it).single().inspections.single().inspector }

    @Test
    fun `PM-SEC-010 a new work_quote contractor is stored sealed, never in plaintext`() {
        val order = UUID.randomUUID()
        storedSealed(CONTRACTOR_OF_QUOTE, { tenders.addQuote(it, order, Quote(UUID.randomUUID(), value, 1, UUID.randomUUID(), at), null) }) {
            tenders.quotes(it, order).single().contractor
        }
    }

    @Test
    fun `PM-SEC-010 a new work_order description is stored sealed, never in plaintext`() {
        val order = UUID.randomUUID()
        storedSealed(ORDER_DESCRIPTION, {
            orders.add(it, order, value, WorkClass.entries.first(), day, at)
            orders.addEntry(it, order, 1, WorkStatus.RAISED, null, "PM-MNT-001", at, null)
        }) { orders.orders(it).single().description }
    }

    @Test
    fun `PM-SEC-010 a new work_completion contractor is stored sealed, never in plaintext`() {
        val order = UUID.randomUUID()
        storedSealed(CONTRACTOR_OF_COMPLETION, {
            orders.add(it, order, "Покрив", WorkClass.entries.first(), day, at)
            orders.addEntry(it, order, 1, WorkStatus.RAISED, null, "PM-MNT-001", at, null)
            orders.complete(it, order, Completion(value, day, 12), at, null)
        }) { orders.orders(it).single().completion!!.contractor }
    }

    @Test
    fun `PM-SEC-010 a new defect_report description is stored sealed, never in plaintext`() = storedSealed(DEFECT_DESCRIPTION, {
        defects.add(it, UUID.randomUUID(), UUID.randomUUID(), ReportDefect(commonPart = "стълбище"), value, listOf(UUID.randomUUID()), day, at)
    }) { defects.reports(it, day).single().description }

    private fun violation(e: UUID, id: UUID, description: String) =
        violations.add(e, Violation(id, null, ViolationKind.entries.first(), description, day, listOf(UUID.randomUUID()), null, at), null)

    @Test
    fun `PM-SEC-010 a new violation description is stored sealed, never in plaintext`() =
        storedSealed(VIOLATION_DESCRIPTION, { violation(it, UUID.randomUUID(), value) }) { violations.violations(it).single().description }

    @Test
    fun `PM-SEC-010 a new violation_step note is stored sealed, never in plaintext`() = storedSealed(VIOLATION_NOTE, {
        val id = UUID.randomUUID()
        violation(it, id, "x")
        violations.step(it, id, ViolationStep(ViolationStatus.REMEDIED, day, null, value, at), null)
    }) { violations.violations(it).single().steps.single().note }

    private fun request(e: UUID, id: UUID) =
        access.add(e, AccessRequest(id, UUID.randomUUID(), UUID.randomUUID(), AccessPurpose.SURVEY, day, null, day, day, null, at), null)

    @Test
    fun `PM-SEC-010 a new access_answer refusal_reason is stored sealed, never in plaintext`() = storedSealed(REFUSAL_REASON, {
        val id = UUID.randomUUID()
        request(it, id)
        access.answer(it, id, AccessAnswered(AccessAnswer.REFUSED, value, day, at), null)
    }) { access.requests(it).single().answer!!.refusalReason }

    @Test
    fun `PM-SEC-010 a new access_escalation note is stored sealed, never in plaintext`() = storedSealed(ESCALATION_NOTE, {
        val id = UUID.randomUUID()
        request(it, id)
        access.escalate(it, id, AccessEscalated(day, value, null, at), null)
    }) { access.requests(it).single().escalation!!.note }

    @Test
    fun `PM-SEC-010 a new energy_programme_stage note is stored sealed, never in plaintext`() = storedSealed(STAGE_NOTE, {
        val id = UUID.randomUUID()
        val applicant = ProgrammeApplicant(UUID.randomUUID(), "Сдружение", "123456789")
        programmes.add(it, EnergyProgramme(id, "Програма", "1", ProgrammeSource.EU, day, applicant, "0".repeat(64), "l", "e", at, emptyList(), ProgrammeStage.APPLICATION), "{}", null)
        programmes.stage(it, id, ProgrammeStageEntry(ProgrammeStage.APPLICATION, day, listOf(UUID.randomUUID()), emptyList(), value, at), null)
    }) { programmes.programmes(it).single().stages.single().note }

    @Test
    fun `PM-SEC-010 a new technical_passport issuer is stored sealed, never in plaintext`() = storedSealed(PASSPORT_ISSUER, {
        passports.add(it, TechnicalPassport(UUID.randomUUID(), "ОС-1", day, value, UUID.randomUUID(), null, at, emptyList()), null)
    }) { passports.passports(it).single().issuer }

    /** One row as it stood before the cipher, in plaintext: its columns after entrance_id, the personal one last. */
    private class Legacy(val field: PersonalField, val columns: String, val values: String) {
        val table = field.qualified.substringBeforeLast('.')
        val column = field.qualified.substringAfterLast('.')
    }

    private val x = "'${UUID.randomUUID()}'"

    private val legacy = listOf(
        Legacy(REPRESENTATIVE_NAME, "agreement_id, participant_entrance_id, seq, present, vote, name", "$x, $x, 1, true, 'FOR'"),
        Legacy(CONTRACTOR_OF_CONTRACT, "id, asset_id, valid_from, recorded_at, contractor", "$x, $x, current_date, now()"),
        Legacy(INSPECTOR, "id, asset_id, inspected_on, document_id, outcome, next_due_on, task_id, recorded_at, inspector", "$x, $x, current_date, $x, 'PASSED', current_date, gen_random_uuid(), now()"),
        Legacy(CONTRACTOR_OF_QUOTE, "id, work_order_id, amount_minor, document_id, recorded_at, contractor", "gen_random_uuid(), $x, 1, $x, now()"),
        Legacy(ORDER_DESCRIPTION, "id, work_class, raised_on, recorded_at, description", "gen_random_uuid(), 'NECESSARY', current_date, now()"),
        Legacy(CONTRACTOR_OF_COMPLETION, "work_order_id, completed_on, warranty_months, recorded_at, contractor", "gen_random_uuid(), current_date, 12, now()"),
        Legacy(DEFECT_DESCRIPTION, "id, reported_by, common_part, photo_document_ids, reported_on, recorded_at, description", "gen_random_uuid(), $x, 'x', ARRAY[$x]::uuid[], current_date, now()"),
        Legacy(VIOLATION_DESCRIPTION, "id, kind, observed_on, photo_document_ids, recorded_at, description", "gen_random_uuid(), 'SEIZURE_OF_COMMON_PARTS', current_date, ARRAY[$x]::uuid[], now()"),
        Legacy(VIOLATION_NOTE, "violation_id, status, on_day, recorded_at, note", "$x, 'REMEDIED', current_date, now()"),
        Legacy(REFUSAL_REASON, "request_id, answer, answered_on, recorded_at, refusal_reason", "gen_random_uuid(), 'REFUSED', current_date, now()"),
        Legacy(ESCALATION_NOTE, "request_id, escalated_on, recorded_at, note", "gen_random_uuid(), current_date, now()"),
        Legacy(STAGE_NOTE, "programme_id, stage, on_day, document_ids, work_order_ids, recorded_at, note", "$x, 'AUDIT', current_date, ARRAY[$x]::uuid[], '{}', now()"),
        Legacy(PASSPORT_ISSUER, "id, decision_id, issued_on, document_id, recorded_at, issuer", "gen_random_uuid(), 'ОС-1', current_date, $x, now()"),
    )

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val entrance = entrance()
        // the scoped role of a request never holds UPDATE on any of them: only the one-off sealing, as SYSTEM, changes a row
        legacy.forEach {
            assertThat(jdbc.queryForObject("SELECT has_table_privilege('domuvai_scoped', ?, 'UPDATE')", Boolean::class.java, it.table)).describedAs(it.table).isFalse()
        }
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                legacy.forEach { s.execute("INSERT INTO ${it.table} (entrance_id, ${it.columns}) VALUES ('$entrance', ${it.values}, '$value')") }
            }
        }
        val shaped = "'\\x${"00".repeat(40)}'::bytea"
        fun refused(row: Legacy, set: String) =
            assertThatThrownBy { update("UPDATE ${row.table} SET $set WHERE entrance_id = '$entrance'") }.describedAs("${row.table}: $set").isInstanceOf(SQLException::class.java)
        // no row is removed, sealed or not
        fun kept(row: Legacy) =
            assertThatThrownBy { update("DELETE FROM ${row.table} WHERE entrance_id = '$entrance'") }.describedAs("DELETE ${row.table}").isInstanceOf(SQLException::class.java)
        // on a plaintext row: another value, or the sealing shape with another column changed, is not let through
        legacy.forEach {
            kept(it)
            refused(it, "${it.column} = 'друг'")
            refused(it, "${it.column} = NULL, ${it.column}_sealed = $shaped, entrance_id = '${UUID.randomUUID()}'")
            assertThat(raw(it.table, it.column, entrance).first).isEqualTo(value)
        }

        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isEqualTo(legacy.size)
        val once = legacy.map { row ->
            val (plain, sealed) = raw(row.table, row.column, entrance)
            assertThat(plain).describedAs(row.table).isNull()
            assertThat(String(sealed!!, Charsets.UTF_8)).doesNotContain("Иван")
            assertThat(EntranceScope.within(EntranceScope.of(entrance)) { cipher.open(entrance, row.field, sealed) }).isEqualTo(value)
            sealed.toList()
        }
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        // on a sealed row: neither another sealed value nor the plaintext back
        legacy.forEach {
            kept(it)
            refused(it, "${it.column}_sealed = $shaped")
            refused(it, "${it.column} = 'друг', ${it.column}_sealed = NULL")
        }
        assertThat(legacy.map { raw(it.table, it.column, entrance).second!!.toList() }).isEqualTo(once)
    }

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun <T> one(sql: String, read: (java.sql.ResultSet) -> T): T = connected { c -> c.createStatement().use { s -> s.executeQuery(sql).use { it.next(); read(it) } } }

    /** A joint meeting's agreement as recorded before SEC10-11: the names in the rows and in the hashed basis; its id. */
    private fun legacyAgreement(entrance: UUID, decision: String = "ОС-1", hash: (String) -> String = ::sha): UUID {
        val agreement = UUID.randomUUID()
        val facility = UUID.randomUUID()
        val basis = "JOINT_MEETING OTHER separate=false held=$day majority=m; $entrance 100% by $decision [$value:FORДруг:absent]"
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                s.execute(
                    "INSERT INTO maintenance.share_agreement (id, facility_id, entrance_id, purpose, separate_condominiums, basis_kind, meeting_held_on, majority, rule_id, basis, basis_hash, law_version, engine_version, recorded_at) " +
                        "VALUES ('$agreement', '$facility', '$entrance', 'OTHER', false, 'JOINT_MEETING', '$day', 'm', 'PM-ORG-010', '$basis', '${hash(basis)}', 'l', 'e', now())",
                )
                listOf("1, true, 'FOR', '$value'", "2, false, NULL, 'Друг'").forEach {
                    s.execute("INSERT INTO maintenance.joint_meeting_representative (agreement_id, entrance_id, participant_entrance_id, seq, present, vote, name) VALUES ('$agreement', '$entrance', '$entrance', $it)")
                }
            }
        }
        return agreement
    }

    private fun basisOf(agreement: UUID) = one("SELECT basis, basis_hash, basis_restored_at IS NOT NULL FROM maintenance.share_agreement WHERE id = '$agreement'") {
        Triple(it.getString(1), it.getString(2), it.getBoolean(3))
    }

    @Test
    fun `PM-SEC-010 a legacy share agreement basis is re-stored with its names sealed, its hash still verifiable, once`() {
        val entrance = entrance()
        val agreement = legacyAgreement(entrance)
        val (before, hash, _) = basisOf(agreement)
        EntranceScope.within(system) { sealing.sealExisting() }
        val (basis, after, restored) = basisOf(agreement)
        assertThat(restored).isTrue()
        assertThat(basis).doesNotContain("Иван", "Друг")
        assertThat(after).isEqualTo(hash)
        val opened = EntranceScope.within(system) {
            Regex("sealed:([A-Za-z0-9+/=]+)").replace(basis) { cipher.open(entrance, REPRESENTATIVE_NAME, Base64.getDecoder().decode(it.groupValues[1])) }
        }
        assertThat(opened).isEqualTo(before)
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        assertThat(basisOf(agreement).first).isEqualTo(basis)
    }

    @Test
    fun `PM-SEC-010 a legacy basis whose hash does not verify is left and recorded once`() {
        val entrance = entrance()
        val agreement = legacyAgreement(entrance) { "0".repeat(64) }
        EntranceScope.within(system) { sealing.sealExisting() }
        EntranceScope.within(system) { sealing.sealExisting() }
        assertThat(basisOf(agreement).first).contains(value)
        assertThat(basisOf(agreement).third).isFalse()
        assertThat(one("SELECT count(*) FROM maintenance.plaintext_left_log WHERE row_id = '$agreement'") { it.getInt(1) }).isEqualTo(1)
    }

    @Test
    fun `PM-SEC-004 the re-storing changes the representatives' segments of a basis alone`() {
        val entrance = entrance()
        val agreement = legacyAgreement(entrance) { "0".repeat(64) }
        val shaped = basisOf(agreement).first.replace("[$value:FORДруг:absent]", "[sealed:eA==:FORsealed:eA==:absent]")
        EntranceScope.within(system) {
            fun restore(basis: String) = jdbc.update("UPDATE maintenance.share_agreement SET basis = ?, basis_restored_at = now() WHERE id = ?", basis, agreement)
            assertThatThrownBy { restore(shaped.replace("100%", "90%")) }.rootCause().hasMessageContaining("append-only")
            assertThat(restore(shaped)).isEqualTo(1)
        }
        EntranceScope.within(system) { sealing.sealExisting() }
    }

    @Test
    fun `PM-SEC-010 a legacy basis already holding the token's mark is left and recorded, and the rest is still sealed`() {
        val entrance = entrance()
        val marked = legacyAgreement(entrance, decision = "[sealed:x")
        val plain = legacyAgreement(entrance)
        EntranceScope.within(system) { sealing.sealExisting() }
        assertThat(basisOf(marked).third).isFalse()
        assertThat(basisOf(plain).third).isTrue()
        assertThat(one("SELECT count(*) FROM maintenance.plaintext_left_log WHERE row_id = '$marked'") { it.getInt(1) }).isEqualTo(1)
    }

    @Test
    fun `PM-SEC-004 no work order, share agreement or log row is removed or changed otherwise, as the scoped role or as SYSTEM`() {
        val entrance = entrance()
        val agreement = legacyAgreement(entrance) { "0".repeat(64) }
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                s.execute("INSERT INTO maintenance.work_order (id, entrance_id, description, work_class, raised_on, recorded_at) VALUES (gen_random_uuid(), '$entrance', '$value', 'NECESSARY', current_date, now())")
            }
        }
        EntranceScope.within(system) { sealing.sealExisting() }   // the agreement is recorded as left
        val tables = listOf("work_order", "share_agreement", "plaintext_left_log")
        for (scope in listOf(system, EntranceScope.of(entrance))) {
            EntranceScope.within(scope) {
                tables.forEach { t ->
                    assertThatThrownBy { jdbc.update("DELETE FROM maintenance.$t WHERE entrance_id = ?", entrance) }.describedAs("DELETE $t").isInstanceOf(Exception::class.java)
                    // the refusal names the table itself, not one the cascade reaches
                    assertThatThrownBy { jdbc.execute("TRUNCATE maintenance.$t CASCADE") }.describedAs("TRUNCATE $t").rootCause()
                        .hasMessageContaining(if (scope == system) "maintenance.$t is append-only" else "permission denied for table $t")
                }
            }
        }
        EntranceScope.within(system) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.plaintext_left_log SET logged_at = now() WHERE row_id = ?", agreement) }
                .rootCause().hasMessageContaining("append-only")
        }
        // as SYSTEM, a sealing-shaped change that also changes another column is refused
        val shaped = "'\\x${"00".repeat(40)}'::bytea"
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SELECT set_config('app.entrances', 'SYSTEM', false)")
                s.execute(
                    "INSERT INTO maintenance.work_order (id, entrance_id, description, work_class, raised_on, recorded_at) VALUES (gen_random_uuid(), '$entrance', '$value', 'NECESSARY', current_date, now())",
                )
                assertThatThrownBy { s.execute("UPDATE maintenance.work_order SET description = NULL, description_sealed = $shaped, work_class = 'LUXURY' WHERE entrance_id = '$entrance' AND description IS NOT NULL") }
                    .hasMessageContaining("append-only")
                val restored = "basis = 'x [sealed:y]', basis_restored_at = now()"
                assertThatThrownBy { s.execute("UPDATE maintenance.share_agreement SET $restored, majority = 'n' WHERE id = '$agreement'") }.hasMessageContaining("append-only")
                // and outside SYSTEM, neither change is let through at all
                s.execute("SELECT set_config('app.entrances', '', false)")
                assertThatThrownBy { s.execute("UPDATE maintenance.share_agreement SET $restored WHERE id = '$agreement'") }.hasMessageContaining("append-only")
                assertThatThrownBy { s.execute("UPDATE maintenance.work_order SET description = NULL, description_sealed = $shaped WHERE entrance_id = '$entrance' AND description IS NOT NULL") }
                    .hasMessageContaining("append-only")
            }
        }
        EntranceScope.within(system) { sealing.sealExisting() }   // the class's database is shared: nothing is left to seal
        // as SYSTEM, a row already sealed or re-stored takes no second change
        val restored = legacyAgreement(entrance)
        EntranceScope.within(system) {
            sealing.sealExisting()
            assertThat(basisOf(restored).third).isTrue()
            assertThatThrownBy { jdbc.update("UPDATE maintenance.share_agreement SET basis = basis || 'x', basis_restored_at = now() WHERE id = ?", restored) }
                .rootCause().hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("UPDATE maintenance.work_order SET description_sealed = $shaped WHERE entrance_id = ?", entrance) }
                .rootCause().hasMessageContaining("append-only")
        }
    }

    @Test
    fun `PM-SEC-010 the calendar tasks of before that name an inspector or issuer are recorded by id, once`() {
        val entrance = entrance()
        val named = listOf(
            "next periodic check of the LIFT x (y), owed by the entrance's manager: the inspection of 2026-03-14 by $value (PASSED, certificate z) states it due 2027-03-14",
            "remedial measure 1 of the technical passport ${UUID.randomUUID()} (issued on 2026-03-14 by $value, document d; more",
        )
        val unnamed = "next periodic check of the LIFT x (y), owed by the entrance's manager: the inspection of 2026-03-14 (PASSED, certificate z) states it due 2027-03-14"
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                (named + unnamed).forEachIndexed { i, basis ->
                    s.execute(
                        "INSERT INTO compliance.statutory_task (id, entrance_id, rule_id, subject, due_on, basis, basis_hash, law_version, engine_version, raised_at) " +
                            "VALUES (gen_random_uuid(), '$entrance', 'PM-MNT-006', 's$i', current_date, '${basis.replace("'", "''")}', '${"0".repeat(64)}', 'l', 'e', now())",
                    )
                }
                s.execute("INSERT INTO compliance.statutory_task_met (task_id, met_on, basis, recorded_at) SELECT id, current_date, 'met by the inspection of 2026-03-14 by $value (PASSED, certificate z)', now() FROM compliance.statutory_task WHERE entrance_id = '$entrance' AND subject = 's0'")
            }
        }
        // the migration drops its function after the one use: the test makes it again from the file's own text
        val migration = java.io.File(javaClass.getResource("/db/migration")!!.toURI()).listFiles()!!.single { it.name.endsWith("__maintenance_sealing_followups.sql") }.readText()
        val function = migration.substring(migration.indexOf("CREATE FUNCTION maintenance.log_named_calendar_rows")).substringBefore("\n\$\$;") + "\n\$\$"
        assertThat(one("SELECT to_regproc('maintenance.log_named_calendar_rows') IS NULL") { it.getBoolean(1) }).isTrue()
        connected { c -> c.createStatement().use { it.execute(function) } }
        fun log() = one("SELECT maintenance.log_named_calendar_rows()") { it.getInt(1) }
        assertThat(log()).isGreaterThanOrEqualTo(3)
        assertThat(log()).isZero()
        assertThat(one("SELECT count(*) FROM maintenance.plaintext_left_log WHERE entrance_id = '$entrance'") { it.getInt(1) }).isEqualTo(3)
        update("DROP FUNCTION maintenance.log_named_calendar_rows()")
    }
}
