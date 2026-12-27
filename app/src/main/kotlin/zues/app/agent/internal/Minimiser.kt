package zues.app.agent.internal

/**
 * Minimisation before the port (ADR-016 §2.9): within one interaction each personal value — a value the handler named
 * (names, addresses), and every ЕГН, IBAN, phone number and e-mail address the patterns find — becomes one stable
 * token, the same each time it recurs; [refill] puts the values back into the model's reply, locally. The map never
 * leaves this object: the interaction log keeps the minimised text and [mapHash] only.
 */
// Rule: PM-AI-013
class Minimiser(named: Collection<String> = emptyList()) {
    private val tokens = linkedMapOf<String, String>()   // value -> token
    private val named = named.map(String::trim).filter { it.length > 1 }.distinct().sortedByDescending { it.length }

    /** [text] with every personal value replaced by its token; a value seen first here is given the next one. */
    fun minimise(text: String): String {
        var out = named.fold(text) { acc, value -> acc.replace(value, token("NAME", value)) }
        for ((kind, pattern) in PATTERNS) out = pattern.replace(out) { token(kind, it.value) }
        return out
    }

    /** The model's [reply] with each token back as its value. */
    fun refill(reply: String): String = tokens.entries.fold(reply) { acc, (value, token) -> acc.replace(token, value) }

    /** The token map's hash, or null when nothing was replaced. */
    fun mapHash(): String? = tokens.takeIf { it.isNotEmpty() }?.entries?.joinToString("\n") { (v, t) -> "$t=$v" }?.let(::sha256Hex)

    private fun token(kind: String, value: String): String = tokens.getOrPut(value) { "⟦$kind-${tokens.size + 1}⟧" }

    private companion object {
        /** In this order: an IBAN holds digit runs, and an e-mail address may hold a name's letters. */
        val PATTERNS = listOf(
            "EMAIL" to Regex("""[\p{L}\d._%+-]+@[\p{L}\d-]+(?:\.[\p{L}\d-]+)+"""),
            "IBAN" to Regex("""\b[A-Z]{2}\d{2}(?: ?[A-Z\d]{4}){3,7}(?: ?[A-Z\d]{1,3})?\b"""),
            "EGN" to Regex("""(?<![\d+])\d{10}(?!\d)"""),
            "PHONE" to Regex("""(?<![\w+])(?:\+359|00359|0)(?:[ -]?\d){8,9}(?!\d)"""),
        )
    }
}
