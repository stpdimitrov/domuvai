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
 * The output guard (ADR-016 §2.5), run on every answer and draft before it leaves the module. A number — a digit of any
 * script, a fraction sign, a Roman numeral, a Bulgarian number or fraction word — may stand only inside a slot, as one
 * of the output's figures from the entrance's records, exactly as fetched, or inside a citation (a rule id or a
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
            val (rule, code) = SLOT.matchEntire(slot)?.destructured ?: return Guarded.Blocked("not a slot")   // the slot is the model's text: never quoted in a plaintext reason (PM-SEC-010)
            if (rule !in cited) return Guarded.Blocked("a slot of $rule, which the output does not cite")
            val row = law(code, on)
            if (row == null || row.rule != rule) return Guarded.Blocked("no constant $code of $rule in force on $on")
            if (!row.verified) return Guarded.Blocked("$code of $rule is unconfirmed on $on: never stated to a person")
            fills[slot] = "${row.value} ($rule)"
        }
        var bare = ANY_SLOT.replace(output.text, " ")
        (cited + output.grounding.sourceIds.map { it.toString() }).forEach { bare = bare.replace(it, " ", ignoreCase = true) }
        // a record figure licenses itself only, exactly as fetched — "12 януари", never a bare 12 elsewhere
        output.figures.filter { it.isNotBlank() }.sortedByDescending { it.length }.forEach { figure ->
            bare = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(figure) + "(?![\\p{L}\\p{N}])").replace(bare, " ")
        }
        val stray = (NUMERAL.findAll(bare) + ROMAN.findAll(bare) + WORDS.findAll(bare)).map { it.value }.toList()
        if (stray.isNotEmpty()) return Guarded.Blocked("numbers traced to no slot, record or citation: $stray")
        val rendered = ANY_SLOT.replace(output.text) { fills.getValue(it.value) }
        if ("{{" in rendered || "}}" in rendered) return Guarded.Blocked("an unfinished slot is left in the text")
        return Guarded.Passed(rendered)
    }

    private companion object {
        val ANY_SLOT = Regex("""\{\{.*?}}""")
        val SLOT = Regex("""\{\{rule:(PM-[A-Z]+-\d{3}):([A-Z][A-Z0-9_]*)}}""")
        /** A digit of any script, a vulgar fraction (⅔, ½) or a number letter (Ⅻ), with the separators of a date, time or amount. */
        val NUMERAL = Regex("""[\p{Nd}\p{No}\p{Nl}]+(?:[.,:/-][\p{Nd}\p{No}\p{Nl}]+)*""")
        /** A Roman numeral standing as a word of its own. */
        val ROMAN = Regex("""(?<![\p{L}\p{N}])(?=[MDCLXVI])M{0,3}(?:CM|CD|D?C{0,3})(?:XC|XL|L?X{0,3})(?:IX|IV|V?I{0,3})(?![\p{L}\p{N}])""")
        /**
         * Bulgarian number and fraction words — a closed list, with their articled forms. "Мнозинство" is not one: a
         * majority named without its figure states no number.
         */
        val WORDS = Regex(
            "(?<![\\p{L}])(?:" + listOf(
                "нула", "един", "една", "едно", "два", "две", "двама", "три", "трима", "четири", "четирима", "пет", "петима", "шест",
                "седем", "осем", "девет", "десет", "единадесет", "единайсет", "дванадесет", "дванайсет", "тринадесет", "тринайсет",
                "четиринадесет", "четиринайсет", "петнадесет", "петнайсет", "шестнадесет", "шестнайсет", "седемнадесет", "седемнайсет",
                "осемнадесет", "осемнайсет", "деветнадесет", "деветнайсет", "двадесет", "двайсет", "тридесет", "трийсет", "четиридесет",
                "петдесет", "шестдесет", "седемдесет", "осемдесет", "деветдесет", "сто", "двеста", "триста", "четиристотин",
                "петстотин", "хиляда", "хиляди", "милион", "милиона", "половин", "половина", "трета", "трети", "третина", "четвърт",
                "четвърта", "четвърти", "четвъртина",
            ).sortedByDescending { it.length }.joinToString("|") + ")(?:та|те|то|ия|ят|ът|а)?(?![\\p{L}])",
            RegexOption.IGNORE_CASE,
        )
    }
}
