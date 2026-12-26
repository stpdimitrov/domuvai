package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import java.time.LocalDate
import java.util.UUID

/**
 * Row-level security on the identity_org schema (RLS-04; ADR-002 §2), against real PostgreSQL: another entrance's
 * mandates, house rules, refusals, firm registrations and association are not read and not written, whatever the query
 * says; a connection that names no entrance sees none; and the policy still derives an officer's role for the entrance
 * it is asked about, from a request that names none. The login is the container's superuser. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class IdentityOrgIsolationIT {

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

        /** Outside row-level security, and why: a sign-in names a party and is read before any entrance is known. */
        val OUTSIDE_ENTRANCES = listOf("identity_org.login", "identity_org.login_act")
    }

    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var policy: Policy
    @Autowired lateinit var transactions: PlatformTransactionManager

    private class Seeded(val entrance: UUID, val manager: UUID, val mandate: UUID, val agreement: UUID)

    /** An entrance with a row in each of identity_org's tables that a fixture can fill: a manager paid by the GA, a refusal, house rules, a firm's registration, an association. */
    private fun seeded(): Seeded {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Граница 1')", it) }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
        val manager = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, 'Иван Петров')", it, entrance) }
        val mandate = UUID.randomUUID().also {
            jdbc.update(
                """INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref,
                     remuneration_minor, remuneration_currency, remuneration_period, remuneration_decision_ref)
                   VALUES (?, ?, 'BM', ?, '2026-01-01', '2027-12-31', 'Протокол № 1', 5000, 'EUR', 'MONTH', 'Решение 3')""",
                it, entrance, manager,
            )
        }
        val firm = UUID.randomUUID().also {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, valid_from, valid_to, delegation_decision_id) VALUES (?, ?, 'PMC', '2026-01-01', '2027-01-01', 'decision')", it, entrance)
        }
        jdbc.update("INSERT INTO identity_org.pm_registration (id, entrance_id, mandate_id, trader_eik, register_no, valid_until, at) VALUES (gen_random_uuid(), ?, ?, '131234567', 'ПУ-1', '2027-01-01', now())", entrance, firm)
        jdbc.update(
            """INSERT INTO identity_org.service_level (id, entrance_id, mandate_id, in_force_from, tier, service, item_kind, item_class, target, amount, unit, by_issuer, by_subject, recorded_at)
               VALUES (gen_random_uuid(), ?, ?, '2026-01-01', 'Стандарт', 'Авария', 'DEFECT_REPORT', 'EMERGENCY', 'RESPONSE', 4, 'HOURS', 'iss', 'sub', now())""",
            entrance, firm,
        )
        jdbc.update("INSERT INTO identity_org.board_service_refusal (id, entrance_id, party_id, on_day, protocol_ref, reason, at) VALUES (gen_random_uuid(), ?, ?, '2026-02-01', 'Протокол № 1', 'LASTING_ILLNESS', now())", entrance, manager)
        jdbc.update(
            """INSERT INTO identity_org.house_rules_version (id, entrance_id, number, text, text_sha256, protocol_ref, adopted_on, in_force_from, recorded_at)
               VALUES (gen_random_uuid(), ?, 1, 'Чл. 1. Тишина', encode(sha256(convert_to('Чл. 1. Тишина', 'UTF8')), 'hex'), 'Протокол № 1', '2026-01-10', '2026-02-01', now())""",
            entrance,
        )
        val agreement = UUID.randomUUID().also {
            jdbc.update(
                """INSERT INTO identity_org.association_agreement (id, entrance_id, name, seat, purpose, decision_order, agreed_on, founders_pct, threshold_pct,
                     basis, basis_hash, law_version, engine_version, at)
                   VALUES (?, ?, 'Сдружение', 'София', 'обновяване', 'с мнозинство', '2026-03-01', 70, 67, '{}', 'h', 'l', 'e', now())""",
                it, entrance,
            )
        }
        jdbc.update("INSERT INTO identity_org.association_body (agreement_id, ordinal, name, composition, mandate) VALUES (?, 1, 'Общо събрание', 'всички', 'решава')", agreement)
        jdbc.update("INSERT INTO identity_org.association_founder (agreement_id, party_id, ideal_parts_pct) VALUES (?, ?, 70)", agreement, manager)
        return Seeded(entrance, manager, mandate, agreement)
    }

    /** Every identity_org table that carries entrance_id — read from the catalogue, so a table added later is in. */
    private fun entranceTables(): List<String> = jdbc.queryForList(
        """SELECT format('%I.%I', c.table_schema, c.table_name) FROM information_schema.columns c
             JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = 'identity_org' AND c.column_name = 'entrance_id' AND t.table_type = 'BASE TABLE'""",
        String::class.java,
    )

    private val parts = listOf("identity_org.association_body", "identity_org.association_founder")

    private fun count(table: String) = jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)!!

    @Test
    fun `PM-PMC-007 every identity_org table is under a forced policy but the sign-in's, and A's scope reads none of B's rows - zero, not filtered in code`() {
        val a = seeded()
        val b = seeded()
        val bare = jdbc.queryForList(
            """SELECT format('identity_org.%I', c.relname) FROM pg_class c WHERE c.relnamespace = 'identity_org'::regnamespace AND c.relkind = 'r'
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        assertThat(bare).containsExactlyInAnyOrderElementsOf(OUTSIDE_ENTRANCES)
        val tables = entranceTables()
        assertThat(tables).contains("identity_org.management_mandate", "identity_org.house_rules_version", "identity_org.association_agreement")

        EntranceScope.within(EntranceScope.of(a.entrance)) {
            tables.forEach { table ->
                val seen = jdbc.queryForList("SELECT DISTINCT entrance_id FROM $table", UUID::class.java)   // no WHERE: the database chooses
                assertThat(seen).describedAs(table).allMatch { it == a.entrance }
            }
            parts.forEach { table ->
                assertThat(jdbc.queryForList("SELECT DISTINCT agreement_id FROM $table", UUID::class.java)).describedAs(table).containsExactly(a.agreement)
            }
            assertThat(count("identity_org.management_mandate")).isEqualTo(2)
            assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE id = ?", Long::class.java, b.mandate)).isZero()
        }
    }

    @Test
    fun `PM-PMC-008 a founder of B's association, or B's firm registration, written under A's scope is refused by the database`() {
        val a = seeded()
        val b = seeded()
        val inB = { EntranceScope.within(EntranceScope.System("test: B's rows as they stand")) {
            jdbc.queryForObject("SELECT count(*) FROM identity_org.association_founder WHERE agreement_id = ?", Long::class.java, b.agreement)!! +
                jdbc.queryForObject("SELECT count(*) FROM identity_org.pm_registration WHERE entrance_id = ?", Long::class.java, b.entrance)!!
        } }
        val before = inB()
        EntranceScope.within(EntranceScope.of(a.entrance)) {
            assertThatThrownBy {
                jdbc.update("INSERT INTO identity_org.association_founder (agreement_id, party_id, ideal_parts_pct) VALUES (?, ?, 10)", b.agreement, a.manager)
            }.hasStackTraceContaining("violates row-level security policy")
            assertThatThrownBy {   // A's firm mandate, entered as B's
                jdbc.update(
                    "INSERT INTO identity_org.pm_registration (id, entrance_id, mandate_id, trader_eik, register_no, valid_until, at) " +
                        "SELECT gen_random_uuid(), ?, id, '131234567', 'ПУ-2', '2027-01-01', now() FROM identity_org.management_mandate WHERE body = 'PMC'",
                    b.entrance,
                )
            }.hasStackTraceContaining("violates row-level security policy")
        }
        assertThat(inB()).isEqualTo(before).isPositive()
    }

    @Test
    fun `PM-FUND-005 a remuneration the fund pays, written for entrance B under A's scope, is refused - one fund per entrance`() {
        val a = seeded()
        val b = seeded()
        val paidInB = { EntranceScope.within(EntranceScope.System("test: B's paid mandates")) {
            jdbc.queryForObject("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = ? AND remuneration_minor IS NOT NULL", Long::class.java, b.entrance)!!
        } }
        val before = paidInB()
        EntranceScope.within(EntranceScope.of(a.entrance)) {
            assertThatThrownBy {
                jdbc.update(
                    """INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, remuneration_minor, remuneration_currency, remuneration_period, remuneration_decision_ref)
                       VALUES (gen_random_uuid(), ?, 'CSH', ?, '2026-01-01', '2027-01-01', 9000, 'EUR', 'MONTH', 'Решение 4')""",
                    b.entrance, a.manager,
                )
            }.hasStackTraceContaining("violates row-level security policy")
        }
        assertThat(paidInB()).isEqualTo(before).isEqualTo(1)
    }

    @Test
    fun `PM-SEC-001 a connection that names no entrance sees no identity_org row - and the policy still derives the manager's role for the entrance asked about, and no other`() {
        val a = seeded()
        val b = seeded()
        val manager = Asking(null, a.manager)
        val on = LocalDate.parse("2026-06-01")
        EntranceScope.within(EntranceScope.None) {
            (entranceTables() + parts).forEach { table -> assertThat(count(table)).describedAs(table).isZero() }
            // A request whose path names no entrance — an entrance named in a body, an import found by its id — asks the
            // policy about A: the roles are read in A's scope alone, inside the request's transaction or outside it.
            assertThat(policy.decide(manager, Action.READ_BOOK, Resource.OfEntrance(a.entrance), on).allowed).isTrue()
            TransactionTemplate(transactions).execute {
                assertThat(policy.decide(manager, Action.READ_BOOK, Resource.OfEntrance(a.entrance), on).allowed).isTrue()
                assertThat(count("identity_org.management_mandate")).isZero()                 // and the request's own connection still sees nothing
            }
            assertThat(policy.decide(manager, Action.READ_BOOK, Resource.OfEntrance(b.entrance), on).allowed).isFalse()
        }
        // In B's own scope A's manager holds nothing in B, and B's two mandates are what that scope reads
        EntranceScope.within(EntranceScope.of(b.entrance)) {
            assertThat(policy.decide(manager, Action.READ_BOOK, Resource.OfEntrance(b.entrance), on).allowed).isFalse()
            assertThat(count("identity_org.management_mandate")).isEqualTo(2)
        }
        EntranceScope.within(EntranceScope.System("test: the rows are there")) {
            assertThat(count("identity_org.management_mandate")).isGreaterThanOrEqualTo(4)
        }
    }
}
