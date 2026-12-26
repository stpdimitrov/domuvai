package zues.app.money

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.HouseRulesReading
import zues.app.identity_org.HouseRulesVersion
import zues.app.registry.UnitForCharging
import zues.app.registry.Units
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

class ArrearsNoticeTest {

    private val entrance = UUID.randomUUID()
    private val unitA = UUID.randomUUID()
    private val unitB = UUID.randomUUID()
    private val day = LocalDate.parse("2026-12-01")

    private val arrears: ArrearsService = mock()
    private val units: Units = mock()
    private val houseRules: HouseRulesReading = mock()
    private val clock = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC)
    private val service = ArrearsNoticeService(arrears, units, houseRules, clock)

    private fun owing() {
        val buckets = listOf(AgeingBucket("90+", 123_456))
        whenever(arrears.forEntrance(entrance, day)).thenReturn(
            EntranceArrears(entrance, day.toString(), 130_000, listOf(UnitArrears(unitA, day.toString(), 123_456, buckets), UnitArrears(unitB, day.toString(), 6_544, buckets))),
        )
        whenever(units.forEntrance(entrance, day)).thenReturn(
            listOf(UnitForCharging(unitA, "Ап. 7", "50.0000", false), UnitForCharging(unitB, "Ап. 3", "50.0000", false)),
        )
    }

    private fun rules(permit: Boolean) = whenever(houseRules.inForceOn(entrance, day)).thenReturn(
        HouseRulesVersion(UUID.randomUUID(), 2, "Правилник", "x", "Протокол 1", day.minusYears(1), day.minusYears(1), Instant.EPOCH, debtorUnitsMayBePosted = permit),
    )

    @Test
    fun `PM-DEBT-011 a notice about arrears carries the owing units by designation only - no name, no amount`() {
        owing()
        rules(permit = true)

        val notice = service.notice(entrance, null)                                       // no day: the Sofia today
        val json = jacksonObjectMapper().readTree(jacksonObjectMapper().writeValueAsString(notice))

        assertThat(notice.units).containsExactly("Ап. 3", "Ап. 7")
        assertThat(notice.houseRulesVersion).isEqualTo(2)
        assertThat(json.fieldNames().asSequence().toSet()).containsExactlyInAnyOrder("entranceId", "on", "houseRulesVersion", "unitsPermitted", "units", "rule")
        assertThat(json.toString()).doesNotContain("123456", "6544", "130000", unitA.toString(), unitB.toString())
        assertThat(ArrearsNotice::class.java.declaredFields.map { it.type }).doesNotContain(Long::class.javaPrimitiveType, java.lang.Long::class.java)
    }

    @Test
    fun `PM-DEBT-011 with the internal rules silent or not permitting it, the notice names no unit either`() {
        owing()
        rules(permit = false)
        assertThat(service.notice(entrance, day).let { it.unitsPermitted to it.units }).isEqualTo(false to emptyList<String>())

        whenever(houseRules.inForceOn(entrance, day)).thenReturn(null)                    // no internal rules in force: nothing permits it
        val none = service.notice(entrance, day)
        assertThat(none.units).isEmpty()
        assertThat(none.houseRulesVersion).isNull()
        verify(units, never()).forEntrance(any(), any())                                  // not permitted: the designations are never read
    }

    /**
     * Rule: PM-DEBT-011 — a money read that serves units by name (a unit id or a designation) is one of these, each read
     * as a unit's charges are (its owner and the keepers) or as the entrance's arrears are (the keepers only). Every
     * other read — the fund, the reports posted at the entrance, the accounts an owner reads — names no unit, so no other
     * unit's debt reaches an owner's view of the building. A new read that names units must be added here, with its guard.
     */
    private val readsNamingUnits = setOf(
        // a unit's own: read as its charges are — its owner (own unit only) and the keepers
        "/api/money/units/{unitId}/arrears", "/api/money/units/{unitId}/arrears-by-owner", "/api/money/units/{unitId}/default-interest",
        "/api/money/units/{unitId}/statement", "/api/money/entrances/{entranceId}/payments/{paymentId}",
        "/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates",
        "/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates/{certificateId}",
        // the entrance's arrears and what is made from them: READ_ENTRANCE_ARREARS — the manager, the board, the controller
        "/api/money/entrances/{entranceId}/arrears", "/api/money/entrances/{entranceId}/journal", "/api/money/entrances/{entranceId}/arrears-notice",
        "/api/money/entrances/{entranceId}/units/{unitId}/dunning-steps",
        "/api/money/entrances/{entranceId}/units/{unitId}/enforcement-packets",
        "/api/money/entrances/{entranceId}/units/{unitId}/enforcement-packets/{packetId}",
        // the book's headcount against the run, no amount: READ_BOOK — the keepers (PM-BOOK-006)
        "/api/money/entrances/{entranceId}/charge-runs/{period}/headcount",
        // the tariff's versions, each business unit's multiple by its id and no debt (PM-FEE-010): keep — who keeps the accounts
        "/api/money/entrances/{entranceId}/tariff-versions",
    )

    @Test
    fun `PM-DEBT-011 the reads an owner makes of the building name no unit, so no other unit's debt`() {
        val scan = ClassPathScanningCandidateComponentProvider(false).apply { addIncludeFilter(AnnotationTypeFilter(RestController::class.java)) }
        val naming = scan.findCandidateComponents("zues.app.money").map { Class.forName(it.beanClassName) }.flatMap { controller ->
            val base = controller.getAnnotation(RequestMapping::class.java)?.value?.firstOrNull().orEmpty()
            controller.declaredMethods.mapNotNull { m -> m.getAnnotation(GetMapping::class.java)?.let { base + (it.value.firstOrNull().orEmpty()) to m.genericReturnType } }
        }.filter { (_, type) -> namesUnits(type, mutableSetOf()) }.map { it.first }.toSet()

        assertThat(naming).describedAs("the money reads that name units, each listed with its guard").isEqualTo(readsNamingUnits)
    }

    private fun namesUnits(type: Type, seen: MutableSet<Type>): Boolean {
        if (!seen.add(type)) return false
        return when (type) {
            is ParameterizedType -> type.actualTypeArguments.any { namesUnits(it, seen) } || namesUnits(type.rawType, seen)
            is WildcardType -> type.upperBounds.any { namesUnits(it, seen) }
            is Class<*> -> !type.isPrimitive && type.name.startsWith("zues.") && !type.isEnum && type.declaredFields.any { f ->
                f.name in UNIT_NAMES || namesUnits(f.genericType, seen)
            }
            else -> false
        }
    }

    private companion object {
        val UNIT_NAMES = setOf("unitId", "unitIds", "designation", "units")
    }
}
