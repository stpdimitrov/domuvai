package zues.law

/**
 * Rule: PM-LAW-002, PM-FEE-014 — the law as one computation reads it. Every row it hands out is kept, so the basis the
 * computation stores names each dated constant version it used — code, value as text, in-force-from, source, verified —
 * taken from the reads themselves, never from a hand-kept list that could drift from them.
 *
 * [live] reads the law's own table (or a test's); [replaying] reads only the rows a stored basis froze, so a past run is
 * recomputed from what it used, whatever rows were added to the law since. Not thread-safe: one per computation.
 */
// Rule: PM-LAW-002, PM-FEE-014
class LawReads private constructor(private val table: List<Constant>, private val replay: Boolean) {

    private val used = LinkedHashMap<Pair<String, LegalDate>, Constant>()

    /** The row in force on [on], or none — as [constantInForce] answers. Rule: PM-SYS-002 */
    fun inForce(code: String, on: LegalDate): Constant? {
        val row = if (replay) {
            table.filter { it.code == code && it.inForceFrom <= on }.maxByOrNull { it.inForceFrom }   // a code the run never found stays none
        } else {
            constantInForce(code, on, table)
        }
        row?.let { used[it.code to it.inForceFrom] = it }
        return row
    }

    /** The row in force on [on]; none is an error — stop and ask (PM-SYS-001). */
    fun on(code: String, on: LegalDate): Constant =
        inForce(code, on) ?: throw NoSuchElementException("no constant $code in force on $on — stop and ask (PM-SYS-001)")

    /** A whole-number constant, exactly: "2" and never 2.0. */
    fun intOn(code: String, on: LegalDate): Int = on(code, on).value.toBigDecimal().intValueExact()

    /** Every row read so far, once each, by code then in-force date — the stored basis's constants. */
    val rows: List<Constant> get() = used.values.sortedWith(compareBy({ it.code }, { it.inForceFrom }))

    companion object {
        /** The law's table in force, or [table] in a test. */
        fun live(table: List<Constant> = CONSTANTS): LawReads = LawReads(table, replay = false)

        /** Only the rows a stored basis froze: a later row of the law cannot reach the recomputation. */
        fun replaying(rows: List<Constant>): LawReads = LawReads(rows, replay = true)
    }
}
