package zues.app.identity_org

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The association's BULSTAT registration as the administrator enters it (Rule: PM-REG-005): every field is required. */
data class RecordAssociationBulstat(val code: String? = null, val registeredOn: LocalDate? = null, val authorityRef: String? = null)

/**
 * The association's BULSTAT registration as stored (Rule: PM-REG-005): its ЕИК/BULSTAT [code], the day it was registered
 * and the registering authority's reference. Added, never changed — a correction is a new entry that supersedes it.
 */
data class AssociationBulstat(val entryId: UUID, val agreementId: UUID, val code: String, val registeredOn: LocalDate, val authorityRef: String, val recordedAt: Instant)

/**
 * The published BULSTAT/ЕИК check digit (Registry Agency): a format check on the code, not a legal number. Nine digits:
 * the ninth is the weighted sum of the first eight (weights 1–8) mod 11, retried with weights 3–10 on a remainder of 10,
 * 0 if 10 again. Thirteen digits: the first nine are a valid code, and the thirteenth is digits 9–12 weighted 2, 7, 3, 5
 * mod 11, retried with 4, 9, 5, 7, 0 if 10 again.
 */
// Rule: PM-REG-005
object BulstatCode {
    private val NINE = Regex("[0-9]{9}")
    private val THIRTEEN = Regex("[0-9]{13}")

    fun valid(code: String): Boolean = when {
        NINE.matches(code) -> check(code, 0, intArrayOf(1, 2, 3, 4, 5, 6, 7, 8), intArrayOf(3, 4, 5, 6, 7, 8, 9, 10)) == code[8].digitToInt()
        THIRTEEN.matches(code) -> valid(code.substring(0, 9)) &&
            check(code, 8, intArrayOf(2, 7, 3, 5), intArrayOf(4, 9, 5, 7)) == code[12].digitToInt()
        else -> false
    }

    private fun check(code: String, from: Int, first: IntArray, second: IntArray): Int {
        fun rest(weights: IntArray) = weights.indices.sumOf { code[from + it].digitToInt() * weights[it] } % 11
        val r = rest(first).takeIf { it != 10 } ?: rest(second)
        return if (r == 10) 0 else r   // not-legal: the BULSTAT check-digit arithmetic (mod 11), not a statutory number
    }
}
