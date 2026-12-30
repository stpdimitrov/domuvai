package zues.app.intake

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.law.numberOn
import zues.charges.requireBusinessMultiple

class IntakeDryRunTest {

    private val period = "2026-05"
    private val on = "2026-05-01"

    // a 10000-minor maintenance pot split by ideal parts: 60/40 -> 6000 / 4000
    private fun maintenance() = listOf(TariffInput("MAINTENANCE", "BY_IDEAL_PARTS", "GA-2026-1", totalMinor = 10_000))

    private fun sheet(feeA: Long, feeB: Long) = FeeSheet.parse(
        """
        designation,ideal_parts,occupants,fee_minor
        ап. 1,60.0000,2,$feeA
        ап. 2,40.0000,1,$feeB
        """.trimIndent(),
    )

    @Test
    fun `PM-FEE-014 the engine reproduces the sheet to the cent`() {
        val report = IntakeDryRun.of("e1", period, on, null, maintenance(), sheet(6000, 4000))
        assertThat(report.reproduced).isTrue()
        assertThat(report.matched).isEqualTo(2)
        assertThat(report.differing).isEqualTo(0)
    }

    @Test
    fun `a one-cent difference is named, not hidden`() {
        val report = IntakeDryRun.of("e1", period, on, null, maintenance(), sheet(6001, 4000))
        assertThat(report.reproduced).isFalse()
        assertThat(report.differing).isEqualTo(1)
        val diff = report.differences.single()
        assertThat(diff.designation).isEqualTo("ап. 1")
        assertThat(diff.theirMinor).isEqualTo(6001)
        assertThat(diff.ourMinor).isEqualTo(6000)
        assertThat(diff.deltaMinor).isEqualTo(-1)   // ours − theirs
    }

    @Test
    fun `PM-ORG-002 ideal parts that do not sum to 100 percent are a violation`() {
        val badSheet = FeeSheet.parse(
            """
            designation,ideal_parts,occupants,fee_minor
            ап. 1,60.0000,2,6000
            ап. 2,30.0000,1,4000
            """.trimIndent(),
        )
        val report = IntakeDryRun.of("e1", period, on, null, maintenance(), badSheet)
        assertThat(report.reproduced).isFalse()
        assertThat(report.violations).isNotEmpty()
    }

    private fun concierge(stream: String = "MAINTENANCE", key: String, rateMinor: Long? = null, totalMinor: Long? = null) =
        TariffInput(stream, key, "GA-2026-2", rateMinor, totalMinor, item = "CONCIERGE")

    @Test
    fun `PM-FEE-011 a concierge line on another key than maintenance's is a violation — the sheet is not reproduced`() {
        // The firm bills a concierge 500 a unit beside maintenance by ideal parts. The figures add up — unnamed,
        // the line would pass as maintenance on a second key — but a concierge cost follows maintenance's key.
        val perUnit = maintenance() + concierge(key = "PER_UNIT", rateMinor = 500)
        val report = IntakeDryRun.of("e1", period, on, null, perUnit, sheet(6500, 4500))
        assertThat(report.reproduced).isFalse()
        assertThat(report.violations.single()).contains("CONCIERGE").contains("PM-FEE-011")
        assertThat(report.matched).isEqualTo(0)

        // the same figures with the line left unnamed are plain maintenance on two keys: nothing to report
        val unnamed = maintenance() + TariffInput("MAINTENANCE", "PER_UNIT", "GA-2026-2", rateMinor = 500)
        assertThat(IntakeDryRun.of("e1", period, on, null, unnamed, sheet(6500, 4500)).reproduced).isTrue()
    }

    @Test
    fun `PM-FEE-011 a concierge line in another stream, or named twice, is a violation`() {
        val otherStream = maintenance() + concierge(stream = "MANAGEMENT", key = "BY_IDEAL_PARTS", totalMinor = 3_000)
        val twice = maintenance() + concierge(key = "BY_IDEAL_PARTS", totalMinor = 1_000) + concierge(key = "BY_IDEAL_PARTS", totalMinor = 2_000)
        for (lines in listOf(otherStream, twice)) {
            val report = IntakeDryRun.of("e1", period, on, null, lines, sheet(7800, 5200))
            assertThat(report.reproduced).isFalse()
            assertThat(report.violations.single()).contains("CONCIERGE").contains("PM-FEE-011")
        }
    }

    @Test
    fun `PM-FEE-014 a sheet billed with a concierge line on maintenance's key is reproduced to the cent`() {
        // 10000 maintenance + 3000 concierge, both by ideal parts: 60/40 -> 7800 / 5200
        val lines = maintenance() + concierge(key = "BY_IDEAL_PARTS", totalMinor = 3_000)
        val report = IntakeDryRun.of("e1", period, on, null, lines, sheet(7800, 5200))
        assertThat(report.violations).isEmpty()
        assertThat(report.reproduced).isTrue()
        assertThat(report.matched).isEqualTo(2)
    }

    @Test
    fun `PM-FEE-017 a metered cost named on a keyed line is a violation — it is not billed as maintenance`() {
        val lines = maintenance() + TariffInput("MAINTENANCE", "BY_IDEAL_PARTS", "GA-2026-2", totalMinor = 3_000, item = "WATER")
        val report = IntakeDryRun.of("e1", period, on, null, lines, sheet(7800, 5200))   // unnamed, these figures reproduce
        assertThat(report.reproduced).isFalse()
        assertThat(report.violations.single()).contains("PM-FEE-017")
    }

    @Test
    fun `a cost the law does not name is the caller's error, not a finding about the sheet — whatever the sheet holds`() {
        val empty = FeeSheet.parse("designation,ideal_parts,occupants,fee_minor")
        for ((item, sheet) in listOf("DOORBELL" to sheet(7800, 5200), "concierge" to sheet(7800, 5200), "" to sheet(7800, 5200), "DOORBELL" to empty)) {
            val lines = maintenance() + TariffInput("MAINTENANCE", "BY_IDEAL_PARTS", "GA-2026-2", totalMinor = 3_000, item = item)
            assertThatThrownBy { IntakeDryRun.of("e1", period, on, null, lines, sheet) }
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("CostItem")
        }
    }

    @Test
    fun `PM-FEE-008 PM-FEE-005 the sheet's occupants are the persons charged — its children, animal and absence cells change no recomputed fee`() {
        // 500 a person. ап. 1 was charged on 3 persons; the sheet also says a child lives there, two animals
        // and a long absence. The 3 already is what those came to (D1 on #31, #86): none is applied again.
        val perPerson = listOf(TariffInput("MAINTENANCE", "PER_PERSON", "GA-2026-1", rateMinor = 500))
        val stated = FeeSheet.parse(
            "designation,ideal_parts,occupants,fee_minor,children,animals,absent_days\n" +
                "ап. 1,60.0000,3,1500,1,2,45\nап. 2,40.0000,1,500,,,",
        )
        assertThat(stated.rows.first().optional.keys).containsExactlyInAnyOrder(      // the three cells were read, not dropped
            IntakeField.CHILDREN_UNDER_6, IntakeField.ANIMALS, IntakeField.ABSENT_DAYS,
        )
        val report = IntakeDryRun.of("e1", period, on, null, perPerson, stated)
        assertThat(report.violations).isEmpty()
        assertThat(report.differences).isEmpty()
        assertThat(report.reproduced).isTrue()
    }

    // --- PM-FEE-010: the sheet's business use (#91) ---

    private val multiple = numberOn("BUSINESS_USE_MULTIPLIER_MAX", on).toInt()        // read, never typed
    private fun perUnit(stream: String = "MAINTENANCE") = listOf(TariffInput(stream, "PER_UNIT", "GA-2026-1", rateMinor = 1_000))
    private fun withShop(feeFlat: Long, feeShop: Long) = FeeSheet.parse(
        "designation,ideal_parts,occupants,fee_minor,business\nап. 1,60.0000,2,$feeFlat,не\nмагазин,40.0000,0,$feeShop,да",
    )

    @Test
    fun `PM-FEE-010 a unit the sheet marks as business use pays the assembly's multiple — a sheet that charged it the standard rate is named`() {
        val report = IntakeDryRun.of("e1", period, on, multiple, perUnit(), withShop(1_000, 1_000L * multiple), "GA-2026-7")
        assertThat(report.violations).isEmpty()
        assertThat(report.reproduced).isTrue()

        val standard = IntakeDryRun.of("e1", period, on, multiple, perUnit(), withShop(1_000, 1_000), "GA-2026-7")
        assertThat(standard.differences.single())
            .isEqualTo(UnitDiff("магазин", theirMinor = 1_000, ourMinor = 1_000L * multiple, deltaMinor = 1_000L * multiple - 1_000))
    }

    @Test
    fun `PM-FEE-010 a sheet with a business unit and no multiple in the request is a violation — never the law's minimum`() {
        val minimum = numberOn("BUSINESS_USE_MULTIPLIER_MIN", on).toInt()
        val report = IntakeDryRun.of("e1", period, on, null, perUnit(), withShop(1_000, 1_000L * minimum))   // what a default would reproduce
        assertThat(report.reproduced).isFalse()
        assertThat(report.matched).isEqualTo(0)
        assertThat(report.violations.single()).contains("PM-FEE-010").contains("магазин").doesNotContain("ап. 1")

        // one multiplied line among the repair fund's is enough to need the figure
        val mixed = perUnit() + TariffInput("REPAIR_FUND", "BY_IDEAL_PARTS", "GA-2026-1", totalMinor = 10_000)
        val both = IntakeDryRun.of("e1", period, on, null, mixed, withShop(7_000, 4_000 + 1_000L * minimum))
        assertThat(both.reproduced).isFalse()
        assertThat(both.violations.single()).contains("PM-FEE-010")
    }

    @Test
    fun `PM-FEE-010 a sheet that charges the multiple with no decision named for it is a violation, not reproduced`() {
        for (none in listOf(null, " ")) {
            val report = IntakeDryRun.of("e1", period, on, multiple, perUnit(), withShop(1_000, 1_000L * multiple), none)
            assertThat(report.reproduced).isFalse()
            assertThat(report.violations.single()).contains("businessMultiplierDecisionId").contains("PM-FEE-010").contains("магазин").doesNotContain("ап. 1")
        }
        val fund = listOf(TariffInput("REPAIR_FUND", "BY_IDEAL_PARTS", "GA-2026-1", totalMinor = 10_000))   // charged to no one: none needed
        assertThat(IntakeDryRun.of("e1", period, on, multiple, fund, withShop(6_000, 4_000)).reproduced).isTrue()
    }

    @Test
    fun `PM-FEE-010 a multiple outside the law's range is the caller's error, whether or not a unit pays it`() {
        val tooMany = numberOn("BUSINESS_USE_MULTIPLIER_MAX", on).toInt() + 1
        val tooFew = numberOn("BUSINESS_USE_MULTIPLIER_MIN", on).toInt() - 1
        for (figure in listOf(tooMany, tooFew)) {
            for (sheet in listOf(withShop(1_000, 1_000L * figure), sheet(1_000, 1_000))) {
                assertThatThrownBy { IntakeDryRun.of("e1", period, on, figure, perUnit(), sheet) }
                    .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-FEE-010")
            }
        }
    }

    @Test
    fun `PM-FEE-010 a sheet whose only lines are the repair fund's needs no multiple — it is never multiplied`() {
        val fund = listOf(TariffInput("REPAIR_FUND", "BY_IDEAL_PARTS", "GA-2026-1", totalMinor = 10_000))
        val report = IntakeDryRun.of("e1", period, on, null, fund, withShop(6_000, 4_000))
        assertThat(report.violations).isEmpty()
        assertThat(report.reproduced).isTrue()
    }

    private fun withOwn(vararg rows: String) = FeeSheet.parse("designation,ideal_parts,occupants,fee_minor,business,кратност\n" + rows.joinToString("\n"))

    @Test
    fun `PM-FEE-010 each business unit pays its own multiple from the sheet, and a blank cell takes the request's`() {
        val low = numberOn("BUSINESS_USE_MULTIPLIER_MIN", on).toInt()
        val sheet = withOwn(
            "ап. 1,40.0000,2,1000,не,1",                     // no business unit: its cell is not read
            "магазин,30.0000,0,${1_000L * low},да,$low",
            "кантора,30.0000,0,${1_000L * multiple},да,",
        )
        val report = IntakeDryRun.of("e1", period, on, multiple, perUnit(), sheet, "GA-2026-7")
        assertThat(report.violations).isEmpty()
        assertThat(report.differences).isEmpty()
        assertThat(report.reproduced).isTrue()

        // every business unit with a figure of its own: the request needs none
        val own = withOwn("магазин,100.0000,0,${1_000L * low},да,$low")
        assertThat(IntakeDryRun.of("e1", period, on, null, perUnit(), own, "GA-2026-7").reproduced).isTrue()

        val unset = IntakeDryRun.of("e1", period, on, null, perUnit(), sheet, "GA-2026-7")
        assertThat(unset.violations.single()).contains("PM-FEE-010").contains("кантора").doesNotContain("магазин")
    }

    @Test
    fun `PM-FEE-010 a unit's own multiple outside the range is a violation with the shared message, naming the unit`() {
        val tooMany = numberOn("BUSINESS_USE_MULTIPLIER_MAX", on).toInt() + 1
        val shared = runCatching { requireBusinessMultiple(tooMany, on) }.exceptionOrNull()!!.message
        val report = IntakeDryRun.of("e1", period, on, multiple, perUnit(), withOwn("магазин,100.0000,0,1000,да,$tooMany"), "GA-2026-7")
        assertThat(report.reproduced).isFalse()
        assertThat(report.violations.single()).isEqualTo("магазин: $shared")
        assertThatThrownBy { IntakeDryRun.of("e1", period, on, tooMany, perUnit(), sheet(1_000, 1_000)) }.hasMessage(shared)

        val unread = withOwn("магазин,100.0000,0,1000,да,много")          // not a number: the row is not read, never guessed
        assertThat(unread.rows).isEmpty()
        assertThat(unread.violations.single()).contains("row 2")
    }

    // --- PM-ORG-009: the sheet's separate street entrance ---

    @Test
    fun `PM-ORG-009 a sheet's separate-entrance column sets the flag and the unit pays the standard rate`() {
        val sheet = FeeSheet.parse(
            "designation,ideal_parts,occupants,fee_minor,business,самостоятелен вход,кратност\n" +
                "ап. 1,60.0000,2,1000,не,,\nмагазин,40.0000,0,1000,да,да,$multiple",
        )
        assertThat(sheet.rows.map { it.separateEntrance }).containsExactly(false, true)

        // no multiple and no decision named: none is charged, so none is asked for
        val report = IntakeDryRun.of("e1", period, on, null, perUnit(), sheet)
        assertThat(report.violations).isEmpty()
        assertThat(report.reproduced).isTrue()
        assertThat(report.warnings.single()).contains("магазин").contains("PM-FEE-010")

        // a sheet that charged it the multiple is named
        val multiplied = FeeSheet.parse("designation,ideal_parts,occupants,fee_minor,business,separate_entrance\nмагазин,100.0000,0,${1_000L * multiple},да,да")
        assertThat(IntakeDryRun.of("e1", period, on, multiple, perUnit(), multiplied, "GA-2026-7").differences.single().ourMinor).isEqualTo(1_000)

        // no column: unset and no warning; a cell that is neither yes nor no is not guessed
        assertThat(withShop(1_000, 1_000).rows.map { it.separateEntrance }).containsOnly(false)
        assertThat(IntakeDryRun.of("e1", period, on, multiple, perUnit(), withShop(1_000, 1_000L * multiple), "GA-2026-7").warnings).isEmpty()
        val unread = FeeSheet.parse("designation,ideal_parts,occupants,fee_minor,separate_entrance\nмагазин,100.0000,0,1000,може би")
        assertThat(unread.rows).isEmpty()
        assertThat(unread.violations.single()).contains("row 2")
    }
}
