package zues.app.assembly

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonProperty.Access
import com.fasterxml.jackson.databind.JsonNode
import zues.law.Comparison
import zues.law.Denominator
import zues.law.MajorityNotInForce
import zues.law.majorityRuleOn
import java.math.BigDecimal
import java.time.LocalDate

/** What an idempotency hash names a stated item type by, apart from any other field (PM-SYS-014). */
internal const val ITEM_MARK = "item"

/**
 * The item type a paper decision states (Rule: PM-FEE-002, PM-FEE-003, PM-VOTE-004), one of an agenda item's types, and
 * [forParts] — the ideal parts in favour, in percent of all of them, where the protocol states them. Kept with
 * [majorityRuleId], the law's majority for the type on the protocol's date. Never edited; a record that states no type
 * is of an unknown one.
 */
data class ItemMark(
    /** The item type, as an agenda item names it, such as `RUNNING_COST_SPLIT`. */
    val itemType: String,
    /** The ideal parts in favour, in percent of all of them: a plain decimal string such as `51.5`; none where the protocol states none. */
    val forParts: String? = null,
    /** The law's majority for the type on the protocol's date (e.g. `RUNNING_COST_SPLIT@2023-09-29`); set as it is recorded, never sent. */
    @get:JsonProperty(access = Access.READ_ONLY) val majorityRuleId: String? = null,
) {
    /** [forParts] as the exact decimal it names — from the string, never through a double (ADR-006). */
    @get:JsonIgnore
    internal val parts: BigDecimal? = forParts?.let { stated ->
        requireNotNull(stated.takeIf { PLAIN_DECIMAL.matches(it) }?.let(::BigDecimal)?.takeIf { it.signum() > 0 && it <= ALL_PARTS }) {
            "the ideal parts in favour are a plain decimal string, more than nothing and at most 100, such as \"51.5\" (ADR-006)"
        }
    }

    /** As an idempotency hash takes the parts: the same number however many trailing zeros it is sent with. */
    internal fun hashedParts(): String? = parts?.stripTrailingZeros()?.toPlainString()

    /**
     * The mark as it is kept: the type has a majority in force on [protocolDate] and needs no respondent, which a paper
     * record does not name. Parts stated must meet a majority counted of all the ideal parts (PM-VOTE-004: 100%), or the
     * record is an [ItemNotCarried] and nothing is stored; a majority of those represented cannot be told from parts of
     * all, so it is not judged.
     */
    // Rule: PM-FEE-002
    // Rule: PM-FEE-003
    // Rule: PM-VOTE-004
    internal fun met(protocolDate: LocalDate): ItemMark {
        val rule = try {
            majorityRuleOn(itemType, protocolDate.toString())
        } catch (e: MajorityNotInForce) {
            if (e.known || e.pending != null) throw ItemNotCarried(e.message.orEmpty(), "PM-SYS-002")
            throw IllegalArgumentException("unknown agenda item type $itemType")
        }
        require(!rule.excludesRespondent) { "a paper decision names no respondent: it states no item of type $itemType (${rule.rule})" }
        val share = parts?.compareTo(BigDecimal(rule.thresholdPct))
        if (share != null && rule.denominator == Denominator.TOTAL && (if (rule.comparison == Comparison.MORE_THAN) share <= 0 else share < 0)) {
            val how = if (rule.comparison == Comparison.MORE_THAN) "more than" else "at least"
            throw ItemNotCarried("$forParts% of the ideal parts in favour does not carry $itemType: the law asks $how ${rule.thresholdPct}% of all of them (${rule.id}, ${rule.rule})", rule.rule)
        }
        return copy(majorityRuleId = rule.id)
    }

    companion object {
        @JvmStatic
        @JsonCreator
        fun of(@JsonProperty("itemType") itemType: JsonNode?, @JsonProperty("forParts") forParts: JsonNode?): ItemMark {
            require(itemType != null && itemType.isTextual) { "a stated item names its type" }
            val stated = forParts?.takeUnless { it.isNull }
            require(stated == null || stated.isTextual) { "the ideal parts in favour are a plain decimal string, never a JSON number (ADR-006)" }
            return ItemMark(itemType.textValue(), stated?.textValue())
        }
    }
}

/** A stated item the law does not let be recorded as said: understood, and not recorded — a 422 naming [rule]. */
class ItemNotCarried(message: String, val rule: String) : RuntimeException(message)

/** A stated item as its three columns keep it; none where none is kept. */
internal fun itemOf(itemType: String?, forParts: BigDecimal?, majorityRuleId: String?): ItemMark? =
    itemType?.let { ItemMark(it, forParts?.toPlainString(), majorityRuleId) }
