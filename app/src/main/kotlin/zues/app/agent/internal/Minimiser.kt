package zues.app.agent.internal

import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Minimisation before the port (ADR-016 §2.9). Within one interaction, each personal value becomes one stable token,
 * the same each time it recurs. A personal value is a value the handler named (names, addresses), matched in any case,
 * with the surname alone after an honorific; or any ЕГН, IBAN, phone number or e-mail address the patterns find.
 * [refill] puts each value back into the model's reply, locally, exactly as it was written. The map never leaves this
 * object: the interaction log keeps the minimised text and [mapHash] only. Dates, amounts and percentages are not
 * personal and stay as written, so the output guard can still trace them (PM-AI-004).
 */
// Rule: PM-AI-013
class Minimiser(named: Collection<String> = emptyList()) {
    private val tokens = linkedMapOf<String, String>()   // value as written -> token
    private val names: List<Regex> = named.map(String::trim).filter { it.length > 1 }.distinct().sortedByDescending { it.length }.flatMap { name ->
        val surname = name.split(Regex("\\s+")).takeIf { it.size > 1 }?.last()
        listOfNotNull(
            Regex("(?iu)$NOT_IN_WORD${Regex.escape(name).replace(" ", "\\E\\s+\\Q")}$NOT_AFTER_WORD"),
            surname?.let { Regex("(?iu)(?<=(?:$HONORIFICS)\\.?\\s{1,3})${Regex.escape(it)}$NOT_AFTER_WORD") },
        )
    }

    /**
     * A key of this interaction alone, never stored: [mapHash] is an HMAC under it. Once the interaction is kept the key
     * is gone, so the hash shows that a map was made and differs per interaction, and no one can test a guessed ЕГН
     * against it — a plain hash of ten digits could be reversed by trying them all.
     */
    private val key = ByteArray(32).also(SecureRandom()::nextBytes)

    /** [text] with every personal value replaced by its token; a value seen first here is given the next one. */
    fun minimise(text: String): String {
        val named = names.fold(text) { acc, name -> name.replace(acc) { token("NAME", it.value) } }
        // a record's id is no personal value, and its hex would read as a lowercase IBAN: the patterns run between ids
        var at = 0
        return buildString {
            for (id in RECORD_ID.findAll(named)) { append(patterns(named.substring(at, id.range.first))); append(id.value); at = id.range.last + 1 }
            append(patterns(named.substring(at)))
        }
    }

    private fun patterns(text: String): String = PATTERNS.fold(text) { out, (kind, pattern) ->
        pattern.replace(out) { if (DATE.containsMatchIn(it.value)) it.value else token(kind, it.value) }
    }

    /** The model's [reply] with each token back as its value. */
    fun refill(reply: String): String = tokens.entries.fold(reply) { acc, (value, token) -> acc.replace(token, value) }

    /** The token map's HMAC under this interaction's discarded key, or null when nothing was replaced. */
    fun mapHash(): String? = tokens.takeIf { it.isNotEmpty() }?.entries?.joinToString("\n") { (v, t) -> "$t=$v" }?.let { map ->
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(map.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun token(kind: String, value: String): String = tokens.getOrPut(value) { "⟦$kind-${tokens.size + 1}⟧" }

    private companion object {
        const val NOT_IN_WORD = "(?<![\\p{L}\\p{N}])"
        const val NOT_AFTER_WORD = "(?![\\p{L}\\p{N}])"
        const val HONORIFICS = "г-н|г-жа|г-ца|господин|госпожа|госпожица|инж|д-р|проф"
        const val SEP = "[ \\u00A0./-]"

        val RECORD_ID = Regex("""(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""")

        /** A day written as a date is no phone number, whatever its separators. */
        val DATE = Regex("""\d{1,2}[./-]\d{1,2}[./-]\d{2,4}""")

        /** In this order: an e-mail address may hold digits, an IBAN digit runs, a phone number ten digits like an ЕГН. */
        val PATTERNS = listOf(
            "EMAIL" to Regex("""[\p{L}\d._%+-]+@[\p{L}\d-]+(?:\.[\p{L}\d-]+)+"""),
            "IBAN" to Regex("""(?i)(?<![\p{L}\d-])[A-Z]{2}\d{2}(?:$SEP?[A-Z\d]{4}){3,7}(?:$SEP?[A-Z\d]{1,3})?(?![\p{L}\d])"""),
            "EGN" to Regex("""(?<![\d+])\d{6}[ \u00A0]?\d{4}(?![\d,.]\d)(?!\d)"""),
            // +359 / 00359 / 359, an optional (0), or a leading 0 or (0: then eight or nine digits, any separators between
            "PHONE" to Regex("""(?<![\w+])(?:(?:\+|00)?359(?:$SEP*\(0\))?|\(0|0)(?:[ \u00A0./()-]{0,2}\d){8,9}(?!\d)"""),
        )
    }
}
