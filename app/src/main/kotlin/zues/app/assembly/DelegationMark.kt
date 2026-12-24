package zues.app.assembly

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonProperty.Access
import com.fasterxml.jackson.databind.JsonNode
import zues.law.Comparison
import zues.law.MajorityNotInForce
import zues.law.majorityRuleOn
import java.math.BigDecimal
import java.time.LocalDate

/** What an idempotency hash names a delegation mark by, apart from any other field (PM-SYS-014). */
internal const val DELEGATION_MARK = "delegation"

/** The agenda item type the law's delegation majority is bound to (GOV-10a), and that a marked paper decision answers. */
internal const val DELEGATION_ITEM = "PM_DELEGATION"

/** A plain decimal as the wire carries ideal parts (ADR-006): digits, and a fraction only after a point — no sign, no exponent. */
internal val PLAIN_DECIMAL = Regex("""\d+(\.\d+)?""")

/** The whole of the ideal parts, in percent (ADR-006). */
internal val ALL_PARTS = BigDecimal(100)   // not-legal: the whole of the ideal parts, not a threshold

/**
 * A paper decision's delegation mark (Rule: PM-GOV-010, PM-PMC-004): the general assembly delegated the executive powers
 * to a professional manager, by [forParts] — the ideal parts in favour, in percent of all of them, as the protocol
 * states them: a plain decimal string both ways, never a JSON number, read exactly into [parts] (ADR-006). Checked
 * against the law's PM_DELEGATION majority on the protocol's date as it is recorded, and kept with [majorityRuleId],
 * the majority it met. Never edited.
 */
data class DelegationMark(
    /** The ideal parts in favour, in percent of all of them: a plain decimal string such as `50.0001` — digits, a point and digits, no sign or exponent. */
    val forParts: String,
    /** The law's majority the mark met (e.g. `PM_DELEGATION@2026-09-03`); set as it is recorded, never sent. */
    @get:JsonProperty(access = Access.READ_ONLY) val majorityRuleId: String? = null,
) {
    /** [forParts] as the exact decimal it names — from the string, never through a double. */
    @get:JsonIgnore
    internal val parts: BigDecimal = forParts.takeIf { PLAIN_DECIMAL.matches(it) }?.let(::BigDecimal)
        ?: throw IllegalArgumentException("a delegation mark's ideal parts in favour are a plain decimal string, such as \"50.0001\" (PM-GOV-010, ADR-006)")

    init {
        require(parts.signum() > 0 && parts <= ALL_PARTS) { "a delegation mark's ideal parts in favour are a percent of all of them, more than nothing and at most 100 (PM-GOV-010)" }
    }

    /** As an idempotency hash takes it: the same number however many trailing zeros it is sent with. */
    internal fun hashed(): String = parts.stripTrailingZeros().toPlainString()

    /**
     * The mark as it is kept, once it meets the PM_DELEGATION majority in force on [protocolDate]: more than the threshold
     * of all the ideal parts. A mark that falls short, or a protocol dated before any such majority is in force, is a
     * [DelegationShort] and nothing is stored. The majority's base is read as all the ideal parts (TOTAL); the parts in
     * favour as the protocol states them are of all of them, so were the base ever those represented, a mark meeting
     * it of all would meet it of fewer too — the strictest reading.
     */
    // Rule: PM-GOV-010
    // Rule: PM-PMC-004
    internal fun met(protocolDate: LocalDate): DelegationMark {
        val rule = try {
            majorityRuleOn(DELEGATION_ITEM, protocolDate.toString())
        } catch (e: MajorityNotInForce) {
            throw DelegationShort("no delegation majority is in force on the protocol's date $protocolDate (PM-GOV-010)")
        }
        val share = parts.compareTo(BigDecimal(rule.thresholdPct))
        val passes = if (rule.comparison == Comparison.MORE_THAN) share > 0 else share >= 0
        if (!passes) {
            val how = if (rule.comparison == Comparison.MORE_THAN) "more than" else "at least"
            throw DelegationShort("$forParts% of the ideal parts in favour does not delegate: the law asks $how ${rule.thresholdPct}% of all of them (${rule.id}, PM-GOV-010, PM-PMC-004)")
        }
        return copy(majorityRuleId = rule.id)
    }

    companion object {
        @JvmStatic
        @JsonCreator
        fun of(@JsonProperty("forParts") forParts: JsonNode?): DelegationMark {
            requireNotNull(forParts?.takeUnless { it.isNull }) { "a delegation mark names the ideal parts in favour (PM-GOV-010)" }
            require(forParts.isTextual) { "a delegation mark's ideal parts in favour are a plain decimal string, never a JSON number (PM-GOV-010, ADR-006)" }
            return DelegationMark(forParts.textValue())
        }
    }
}

/** A delegation mark short of the law's majority on the protocol's date: understood, and not recorded — a 422. */
class DelegationShort(message: String) : RuntimeException(message)

/** A delegation mark as its two columns keep it; none where none is kept. */
internal fun delegationOf(forParts: BigDecimal?, majorityRuleId: String?): DelegationMark? =
    forParts?.let { DelegationMark(it.toPlainString(), majorityRuleId) }
