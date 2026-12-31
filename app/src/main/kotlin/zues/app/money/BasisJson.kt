package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import zues.charges.Basis
import zues.charges.ChargeRun
import java.security.MessageDigest
import java.util.UUID

/**
 * Serializes a run's frozen [Basis] to canonical JSON and hashes it (Rule: PM-FEE-014). The
 * representation is built from primitives with sorted keys, so the same run always yields
 * byte-identical JSON and the same hash — the property that makes a past bill reproducible.
 * Pure: no clock, no I/O.
 */
object BasisJson {

    private val mapper = ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)

    /**
     * [tariffVersionId] names the version in force the run billed (PM-FEE-012); [counting], who the period counted and
     * from what (PM-FEE-005); [saleSplit], the convention that says whose the charge is if the unit is sold (PM-ORG-011).
     * Each absent, or no resident counted, the basis hashes as before it. [fundFloor] is what [runFloorBasis] says the
     * run was judged by (PM-FUND-002).
     */
    fun of(
        run: ChargeRun,
        tariffVersionId: UUID? = null,
        counting: HouseholdCountingBasis? = null,
        saleSplit: SaleSplit? = null,
        fundFloor: Map<String, Any?>? = null,
        contractClause: ContractClauseBasis? = null,
    ): String =
        mapper.writeValueAsString(
            basisMap(run.basis, tariffVersionId).apply {
                contractClause?.let { put("contractClause", it) }   // Rule: PM-FEE-012 — the clause and the contract's hash, a closed complex only
                fundFloor?.let { put("fundFloor", it) }        // Rule: PM-FUND-002
                saleSplit?.let { put("saleSplit", it.name) }   // Rule: PM-ORG-011
                counting?.takeIf { it.members.isNotEmpty() }?.let { put("householdCounting", countingMap(it)) }
            },
        )

    /**
     * Rule: PM-FEE-005, PM-FEE-014 — per resident, counted or not and on what: `BIRTH_MONTH`, the month of birth on
     * record, or `HAND_SET_FLAG`, the flag kept where none is. The age is the law row registry read, as the constants are.
     */
    private fun countingMap(c: HouseholdCountingBasis): Map<String, Any?> = sortedMapOf(
        "childAgeNotCounted" to sortedMapOf<String, Any?>(
            "code" to c.childAge.code, "value" to c.childAge.value, "inForceFrom" to c.childAge.inForceFrom,
            "source" to c.childAge.source, "verified" to c.childAge.verified,
        ),
        "members" to c.members.sortedWith(compareBy({ it.unitId.toString() }, { it.memberId.toString() })).map {
            sortedMapOf<String, Any?>(
                "memberId" to it.memberId.toString(), "unitId" to it.unitId.toString(), "counted" to it.counted, "basis" to it.basis.name,
            )
        },
    )

    /** Any basis built from primitives, as canonical JSON — keys sorted, byte-stable. */
    fun canonical(basis: Map<String, Any?>): String = mapper.writeValueAsString(basis)

    fun hash(json: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(json.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun basisMap(basis: Basis, tariffVersionId: UUID?): MutableMap<String, Any?> = sortedMapOf(
        "legalDate" to basis.legalDate,
        // Rule: PM-LAW-002, PM-FEE-014 — every dated law row the run read, its value as the law's text. A basis stored
        // before engine 0.28.0 holds an object of code → number here instead; a reader tells the two by that shape.
        "constants" to basis.constants.map {
            sortedMapOf<String, Any?>(
                "code" to it.code, "value" to it.value, "inForceFrom" to it.inForceFrom, "source" to it.source, "verified" to it.verified,
            )
        },
        "units" to basis.units.map {
            sortedMapOf<String, Any?>(
                "unitId" to it.unitId,
                "designation" to it.designation,
                "idealPartsPpm" to it.idealParts.ppmPct,
                "occupants" to it.occupants,
                "childrenUnder6" to it.childrenUnder6,
                "animals" to it.animals,
                "absentDays" to it.absentDays,
                "businessUse" to it.businessUse,
            ).apply {                                                       // absent when empty: older bases hash as before
                it.businessMultiple?.let { m -> put("businessMultiple", m) }   // Rule: PM-FEE-010, PM-FEE-014 — the unit's own, as adopted
                if (it.readings.isNotEmpty()) {                             // the unit is in the name, as with idealPartsPpm
                    put("readingsThousandths", it.readings.entries.associate { (item, q) -> item.name to q }.toSortedMap())
                }
            }
        },
        "tariff" to sortedMapOf<String, Any?>(
            "entranceId" to basis.tariff.entranceId,
            "period" to basis.tariff.period,
            "legalDate" to basis.tariff.legalDate,
            "businessMultiplier" to basis.tariff.businessMultiplier,
            "lines" to basis.tariff.lines.map {
                sortedMapOf(
                    "stream" to it.stream.name,
                    "key" to it.key.name,
                    "decisionId" to it.decisionId,
                    "rateMinor" to it.rateMinor,
                    "totalMinor" to it.totalMinor,
                ).apply { it.item?.let { item -> put("item", item.name) } }   // absent, not null: older bases hash as before
            },
        ).apply {
            // Rule: PM-FEE-010 — the decision that chose the multiple; absent when none, so older bases hash as before
            basis.tariff.businessMultiplierDecisionId?.let { put("businessMultiplierDecisionId", it) }
            // Rule: PM-FEE-006, PM-FEE-014 — the assembly's reduced share, as text; absent when none
            basis.tariff.absentShare?.let { put("absentShare", it.toPlainString()) }
            basis.tariff.absentShareDecisionId?.let { put("absentShareDecisionId", it) }
            if (basis.tariff.consumption.isNotEmpty()) {
                put("consumption", basis.tariff.consumption.map {
                    sortedMapOf("item" to it.item.name, "priceMinor" to it.priceMinor, "decisionId" to it.decisionId)
                })
            }
            tariffVersionId?.let { put("versionId", it.toString()) }                   // absent, not null: older bases hash as before
        },
    )
}
