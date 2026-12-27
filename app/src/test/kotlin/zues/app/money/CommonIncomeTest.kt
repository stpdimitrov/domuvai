package zues.app.money

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.assembly.GaDecisions
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * The common parts' income is the condominium's, and is spent only as a GA decision decides (PM-FEE-020). No database —
 * the journal against PostgreSQL is in `CommonIncomeIT`.
 */
class CommonIncomeTest {

    private val entranceId = UUID.randomUUID()
    private val postings: PostingRepository = mock()
    private val decisions: GaDecisions = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    private val incomes: CommonIncomeRepository = mock()
    private val uses: CommonIncomeUseRepository = mock()
    private val service = CommonIncomeService(
        incomes, uses, postings, decisions, aggregates, mock(), Clock.fixed(Instant.parse("2026-06-10T08:00:00Z"), ZoneOffset.UTC),
    )
    private val by = PostingActor("https://idp", "manager")

    private fun posted(account: String, amountMinor: Long, on: String) =
        PostingRow(UUID.randomUUID(), entranceId, UUID.randomUUID(), account, null, amountMinor, "EUR", LocalDate.parse(on))

    private fun held(income: List<PostingRow>, spent: List<PostingRow> = emptyList()) {
        whenever(postings.findByEntranceIdAndAccount(entranceId, "INCOME:COMMON_PARTS")).thenReturn(income)
        whenever(postings.findByEntranceIdAndAccount(entranceId, "EXPENSE:COMMON_PARTS")).thenReturn(spent)
    }

    private fun inserted(): List<Any> = argumentCaptor<Any>().also { verify(aggregates, atLeast(0)).insert(it.capture()) }.allValues

    @Test
    fun `PM-FEE-020 income is posted to the condominium's ledger, never the manager's`() {
        held(emptyList())
        val view = service.record(
            entranceId, "k1", RecordCommonIncome("LETTING", 12_000, "2026-06-01", "OPERATING", contractRef = "Договор 4/2026 — мазе"), null, by,
        )
        val rows = inserted()
        val income = rows.filterIsInstance<CommonIncomeRow>().single()
        assertEquals(listOf("PM-FEE-020", ENGINE_VERSION), listOf(income.basis.json.substringAfter("\"rule\":\"").substringBefore('"'), income.engineVersion))
        assertEquals(BasisJson.hash(income.basis.json), income.basisHash)
        val journal = rows.filterIsInstance<PostingRow>()
        assertEquals(mapOf("BANK:OPERATING" to 12_000L, "INCOME:COMMON_PARTS" to -12_000L), journal.associate { it.account to it.amountMinor })
        assertTrue(journal.all { it.entranceId == entranceId && it.journalId == income.id && it.unitId == null && it.actingUserId == "manager" })
        assertEquals(income.id, view.id)
    }

    @Test
    fun `PM-FEE-020 an income cites its source contract or a passed GA decision`() {
        held(emptyList())
        assertThrows<IllegalArgumentException> { service.record(entranceId, "k2", RecordCommonIncome("ADVERTISING", 5_000, "2026-06-01", "OPERATING"), null, by) }
        assertThrows<IllegalArgumentException> {
            service.record(entranceId, "k3", RecordCommonIncome("ADVERTISING", 5_000, "2026-06-01", "OPERATING", decisionId = "GA-9"), null, by)
        }
        assertThrows<IllegalArgumentException> {
            service.record(entranceId, "k4", RecordCommonIncome("SALE", 5_000, "2026-06-01", "OPERATING", contractRef = "Д-1"), null, by)
        }
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-FEE-020 a use of the income without a passed GA decision is refused`() {
        held(listOf(posted("INCOME:COMMON_PARTS", -12_000, "2026-06-01")))
        assertThrows<IllegalArgumentException> { service.use(entranceId, "u1", RecordCommonIncomeUse(3_000, "2026-06-05", "OPERATING", "GA-9", "боя на входа"), null, by) }
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-FEE-020 a decided use is posted, and never spends more than the income unspent by its day`() {
        whenever(decisions.passed(entranceId, "GA-7")).thenReturn(true)
        held(
            listOf(posted("INCOME:COMMON_PARTS", -12_000, "2026-06-01"), posted("INCOME:COMMON_PARTS", -9_000, "2026-06-08")),
            listOf(posted("EXPENSE:COMMON_PARTS", 4_000, "2026-06-02")),
        )
        // on 06-05 only the first income had arrived: 12 000 less the 4 000 already spent
        assertThrows<CommonIncomeExceeded> { service.use(entranceId, "u2", RecordCommonIncomeUse(8_001, "2026-06-05", "OPERATING", "GA-7", "боя"), null, by) }
        val view = service.use(entranceId, "u3", RecordCommonIncomeUse(8_000, "2026-06-05", "CASH", "GA-7", "боя на входа"), null, by)
        assertEquals(0L, view.unspentMinor)
        val journal = inserted().filterIsInstance<PostingRow>()
        assertEquals(mapOf("CASH" to -8_000L, "EXPENSE:COMMON_PARTS" to 8_000L), journal.associate { it.account to it.amountMinor })
        assertEquals("GA-7", inserted().filterIsInstance<CommonIncomeUseRow>().single().decisionId)
    }

    @Test
    fun `PM-FEE-020 the common income and its uses are listed with their decision basis`() {
        whenever(decisions.passed(entranceId, "GA-7")).thenReturn(true)
        held(listOf(posted("INCOME:COMMON_PARTS", -12_000, "2026-06-01")))
        service.record(entranceId, "k1", RecordCommonIncome("LETTING", 12_000, "2026-06-01", "OPERATING", contractRef = "Д-1", decisionId = "GA-7"), null, by)
        service.use(entranceId, "u1", RecordCommonIncomeUse(3_000, "2026-06-05", "CASH", "GA-7", "боя на входа"), UUID.randomUUID(), by)
        val income = inserted().filterIsInstance<CommonIncomeRow>().single()
        val used = inserted().filterIsInstance<CommonIncomeUseRow>().single()
        whenever(incomes.findByEntranceId(entranceId)).thenReturn(listOf(income))
        whenever(uses.findByEntranceId(entranceId)).thenReturn(listOf(used))

        val (first, second) = service.list(entranceId).entries                                  // newest first

        assertEquals(
            listOf<Any?>(used.id, CommonIncomeEntryType.USE, 3_000L, "2026-06-05", "CASH", "GA-7", "боя на входа", used.basis.json, used.basisHash),
            with(first) { listOf<Any?>(id, type, amountMinor, valueDate, account, decisionId, purpose, basis, basisHash) },
        )
        assertEquals(
            listOf<Any?>(income.id, CommonIncomeEntryType.INCOME, 12_000L, "LETTING", "Д-1", "GA-7", income.basis.json, income.basisHash),
            with(second) { listOf<Any?>(id, type, amountMinor, kind, contractRef, decisionId, basis, basisHash) },
        )
        assertEquals(listOf(income.lawVersion, ENGINE_VERSION), listOf(second.lawVersion, second.engineVersion))
    }

    @Test
    fun `PM-FEE-020 the year's accounts carry the common parts' income and its uses`() {
        val lines = annualAccounts(
            listOf(posted("BANK:OPERATING", 12_000, "2026-06-01"), posted("INCOME:COMMON_PARTS", -12_000, "2026-06-01"),
                posted("CASH", -8_000, "2026-06-05"), posted("EXPENSE:COMMON_PARTS", 8_000, "2026-06-05")),
            null,
        )
        val common = lines.single { it.kind == "COMMON_PARTS" }
        assertEquals(listOf(12_000L, 8_000L), listOf(common.incomeMinor, common.expenseMinor))
        assertTrue(annualAccounts(emptyList(), null).none { it.kind == "COMMON_PARTS" })
    }
}
