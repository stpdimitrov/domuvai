package zues.app.agent.internal

import zues.app.agent.Output
import zues.law.Constant
import zues.law.LegalDate
import zues.law.constantInForce

/** The guard's finding: the text as it may leave the module, slots filled — or why it may not. */
sealed interface Guarded {
    data class Passed(val text: String) : Guarded
    data class Blocked(val reason: String) : Guarded
}

/**
 * The output guard (ADR-016 §2.5), run on every answer and draft before it leaves the module. A numeral may stand only
 * inside a slot, as one of the output's figures from the entrance's records, or inside a citation (a rule id or a
 * source id it grounds on); anything else blocks it — strictest reading: a number the guard cannot trace is legal. A
 * slot is filled from zues.law for the legal date (PM-SYS-002), its rule id appended; a slot that does not resolve to
 * one confirmed constant of a rule the output cites blocks it too: an unconfirmed number is never stated to a person.
 */
// Rule: PM-AI-004
class OutputGuard(private val law: (String, LegalDate) -> Constant? = { code, on -> constantInForce(code, on) }) {

    // Rule: PM-AI-004, PM-SYS-002
    fun guard(output: Output, on: LegalDate): Guarded {
        val cited = output.grounding.ruleIds.toSet()
        val fills = HashMap<String, String>()
        for (slot in ANY_SLOT.findAll(output.text).map { it.value }.distinct()) {
            val (rule, code) = SLOT.matchEntire(slot)?.destructured ?: return Guarded.Blocked("not a slot: $slot")
            if (rule !in cited) return Guarded.Blocked("a slot of $rule, which the output does not cite")
            val row = law(code, on)
            if (row == null || row.rule != rule) return Guarded.Blocked("no constant $code of $rule in force on $on")
            if (!row.verified) return Guarded.Blocked("$code of $rule is unconfirmed on $on: never stated to a person")
            fills[slot] = "${row.value} ($rule)"
        }
        var bare = ANY_SLOT.replace(output.text, " ")
        (cited + output.grounding.sourceIds.map { it.toString() }).forEach { bare = bare.replace(it, " ", ignoreCase = true) }
        val traced = output.figures.flatMap { f -> NUMERAL.findAll(f).map { it.value } }.toSet()
        val stray = NUMERAL.findAll(bare).map { it.value }.filterNot { it in traced }.toList()
        if (stray.isNotEmpty()) return Guarded.Blocked("numerals traced to no slot, record or citation: $stray")
        return Guarded.Passed(ANY_SLOT.replace(output.text) { fills.getValue(it.value) })
    }

    private companion object {
        val ANY_SLOT = Regex("""\{\{.*?}}""")
        val SLOT = Regex("""\{\{rule:(PM-[A-Z]+-\d{3}):([A-Z][A-Z0-9_]*)}}""")
        /** Any decimal digit of any script, with the separators a date, time or amount is written with. */
        val NUMERAL = Regex("""\p{Nd}+(?:[.,:/-]\p{Nd}+)*""")
    }
}
