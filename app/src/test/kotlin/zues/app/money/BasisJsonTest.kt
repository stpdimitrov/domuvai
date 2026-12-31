package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.charges.PropertyUnit
import zues.charges.Tariff
import zues.charges.TariffLine
import zues.charges.computeChargeRun
import zues.charges.ConsumptionLine
import zues.kernel.IdealParts
import zues.law.AllocationKey
import zues.law.CostItem
import zues.law.CostStream
import zues.law.constantInForce
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Pure tests of the basis serializer — the reproducibility half of PM-FEE-014: the same run
 * yields byte-identical JSON and the same hash, a different run a different hash. No Spring,
 * no database, so they run in the gate pack everywhere.
 */
class BasisJsonTest {

    private fun run(totalMinor: Long) = computeChargeRun(
        "entrance-1",
        listOf(
            PropertyUnit("u1", "ап. 1", IdealParts.of("60.0000"), occupants = 0),
            PropertyUnit("u2", "ап. 2", IdealParts.of("40.0000"), occupants = 0),
        ),
        Tariff(
            "entrance-1", "2026-05", "2026-05-01",
            listOf(TariffLine(CostStream.MAINTENANCE, AllocationKey.BY_IDEAL_PARTS, "GA-2026-1", totalMinor = totalMinor)),
        ),
    )

    @Test
    fun `PM-FEE-014 the same run produces byte-identical basis JSON and hash`() {
        val first = BasisJson.of(run(10_000))
        val second = BasisJson.of(run(10_000))
        assertThat(second).isEqualTo(first)
        assertThat(BasisJson.hash(second)).isEqualTo(BasisJson.hash(first))
    }

    @Test
    fun `PM-FEE-014 a basis with no named line serializes as it did before lines could be named`() {
        assertThat(BasisJson.of(run(10_000))).doesNotContain("item")   // so a past run's hash is reproduced unchanged
        val named = computeChargeRun(
            "entrance-1", listOf(PropertyUnit("u1", "ап. 1", IdealParts.of("100.0000"), occupants = 1)),
            Tariff("entrance-1", "2026-05", "2026-05-01", listOf(
                TariffLine(CostStream.MAINTENANCE, AllocationKey.PER_PERSON, "GA-2026-1", rateMinor = 300L),
                TariffLine(CostStream.MAINTENANCE, AllocationKey.PER_PERSON, "GA-2026-2", rateMinor = 200L, item = CostItem.CONCIERGE),
            )),
        )
        assertThat(BasisJson.of(named)).contains("CONCIERGE")
    }

    @Test
    fun `PM-FEE-014 an unnamed basis hashes as the format of engine 0_28_0 pins it`() {
        // Pinned when the constants became dated rows (engine 0.28.0; before it the pin was 4c0a3997…, the object of
        // numbers a stored basis of then still holds): any further change to the format fails here.
        assertThat(BasisJson.hash(BasisJson.of(run(10_000)))).isEqualTo("5917fc1414908b115a4d3f132a6ae3bb565573d38c52ae6fa9534e4d52b23652")
    }

    @Test
    fun `PM-LAW-002 the basis keeps each constant it read as the law's dated row, its value as text`() {
        val json = ObjectMapper().readTree(BasisJson.of(run(10_000)))
        val constants = json.get("constants")
        assertThat(constants.isArray).isTrue()                                         // a basis before 0.28.0 holds an object here
        val regime = constants.single { it.get("code").asText() == "ABSENCE_REGIME" }
        val row = constantInForce("ABSENCE_REGIME", "2026-05-01")!!
        assertThat(regime.get("value").isTextual).isTrue()
        assertThat(regime.get("value").asText()).isEqualTo(row.value)
        assertThat(regime.get("inForceFrom").asText()).isEqualTo(row.inForceFrom)
        assertThat(regime.get("source").asText()).isEqualTo(row.source)
        assertThat(regime.get("verified").asBoolean()).isEqualTo(row.verified)
        constants.forEach { assertThat(it.get("value").isTextual).describedAs(it.toString()).isTrue() }   // never a float
    }

    @Test
    fun `PM-FEE-006 a stored charge's basis names the reduced share and the decision that set it`() {
        val june = computeChargeRun(
            "entrance-1", listOf(PropertyUnit("u1", "ап. 1", IdealParts.of("100.0000"), occupants = 1, absentDays = 200)),
            Tariff(
                "entrance-1", "2023-06", "2023-06-01", listOf(TariffLine(CostStream.MANAGEMENT, AllocationKey.PER_PERSON, "GA-2023-1", rateMinor = 500L)),
                absentShare = java.math.BigDecimal("0.5"), absentShareDecisionId = "GA-2023-1",
            ),
        )
        assertThat(BasisJson.of(june)).contains("\"absentShare\":\"0.5\"", "\"absentShareDecisionId\":\"GA-2023-1\"")
    }

    @Test
    fun `PM-FEE-012 a charge priced on a closed complex's contract clause keeps the clause and the contract's hash in its basis`() {
        val clause = ContractClauseBasis("чл. 7", java.util.UUID.randomUUID(), "cd".repeat(32))
        val json = ObjectMapper().readTree(BasisJson.of(run(10_000), contractClause = clause))
        assertThat(json.get("contractClause").get("contractHash").asText()).isEqualTo("cd".repeat(32))
        assertThat(json.get("contractClause").get("clauseRef").asText()).isEqualTo("чл. 7")
        assertThat(BasisJson.of(run(10_000))).doesNotContain("contractClause")             // a GA-decided run hashes as before
    }

    @Test
    fun `a different tariff produces a different basis hash`() {
        assertThat(BasisJson.hash(BasisJson.of(run(20_000))))
            .isNotEqualTo(BasisJson.hash(BasisJson.of(run(10_000))))
    }

    @Test
    fun `PM-FEE-017 a metered run carries its readings and prices in its basis`() {
        val metered = computeChargeRun(
            "entrance-1",
            listOf(
                PropertyUnit("u1", "ап. 1", IdealParts.of("60.0000"), occupants = 0, readings = mapOf(CostItem.WATER to 12_345L)),
                PropertyUnit("u2", "ап. 2", IdealParts.of("40.0000"), occupants = 0),
            ),
            Tariff(
                "entrance-1", "2026-05", "2026-05-01",
                listOf(TariffLine(CostStream.MAINTENANCE, AllocationKey.BY_IDEAL_PARTS, "GA-2026-1", totalMinor = 10_000)),
                consumption = listOf(ConsumptionLine(CostItem.WATER, 230, "GA-2026-9")),
            ),
        )
        val json = BasisJson.of(metered)
        assertThat(json).contains("\"consumption\":[{\"decisionId\":\"GA-2026-9\",\"item\":\"WATER\",\"priceMinor\":230}]")
        assertThat(json).contains("\"readingsThousandths\":{\"WATER\":12345}")
        assertThat(json.split("\"readingsThousandths\"")).hasSize(2)                     // only the unit that has readings
        assertThat(BasisJson.hash(json)).isNotEqualTo(BasisJson.hash(BasisJson.of(run(10_000))))
    }
}
