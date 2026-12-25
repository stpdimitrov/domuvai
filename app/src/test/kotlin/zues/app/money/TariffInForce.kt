package zues.app.money

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.assembly.GaDecisions
import zues.law.majorityRuleOn
import java.time.YearMonth
import java.util.UUID

/**
 * Test-only: a run bills the tariff version in force for its period (PM-FEE-012), so a test that runs one first
 * adopts a version. Unit tests hold the rows ([versionRow], [tariffVersionsOver]); ITs record one through the real
 * service ([adopt]), whose `GaDecisions` they answer as passed.
 */
fun versionRow(
    entranceId: UUID,
    from: String,
    to: String? = null,
    decisionId: String = "GA-2026-1",
    lines: List<AdoptedLine> = emptyList(),
    consumption: List<MeteredPrice> = emptyList(),
    businessMultiples: List<UnitMultiple> = emptyList(),
) = TariffVersionRow(
    UUID.randomUUID(), entranceId, decisionId, YearMonth.parse(from).atDay(1), to?.let { YearMonth.parse(it).atEndOfMonth() },
    JsonbValue(jacksonObjectMapper().writeValueAsString(AdoptedTariff(lines, consumption, businessMultiples))),
)

/** The real [TariffVersions] over whatever [rows] answers when asked; every entrance sees the same rows. */
fun tariffVersionsOver(rows: () -> List<TariffVersionRow>): TariffVersions {
    val repository: TariffVersionRepository = mock { on { findByEntranceId(any()) } doAnswer { rows() } }
    return TariffVersions(repository, mock(), mock(), jacksonObjectMapper(), mock(), mock())
}

/**
 * An IT's run of [period]: unless a version is already in force then, records an open-ended one beginning [period]
 * that adopts [lines] and [consumption] under [decisionId]. Returns the run's request, which sends no amount.
 */
fun TariffVersions.adopted(
    entranceId: UUID,
    period: String,
    legalDate: String,
    businessMultiples: List<UnitMultiple> = emptyList(),
    lines: List<AdoptedLine> = emptyList(),
    consumption: List<MeteredPrice> = emptyList(),
    readings: List<ReadingRequest>? = null,
    decisionId: String = "GA-2026-1",
): StoredChargeRunRequest {
    if (list(entranceId, period).isEmpty()) {
        record(entranceId, RecordTariffVersion(decisionId, period, lines = lines, consumption = consumption, businessMultiples = businessMultiples))
    }
    return StoredChargeRunRequest(period, legalDate, readings = readings)
}

/**
 * An IT's mocked port: every decision it is asked about carried the running-cost split at the law's majority (PM-FEE-003),
 * so a version whose management or maintenance line keys other than per person is recorded. The majority's id is read
 * from the law row, never typed.
 */
fun GaDecisions.carriesSplitKeys() {
    whenever(itemType(any(), any())).thenReturn(RUNNING_COST_SPLIT)
    whenever(itemMajority(any(), any())).thenReturn(majorityRuleOn(RUNNING_COST_SPLIT, "2026-01-01").id)
}
