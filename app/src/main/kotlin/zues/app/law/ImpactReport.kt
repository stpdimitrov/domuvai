package zues.app.law

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue

/** One rule as the build found it: its citation, the files tagged `Rule:` with its ID, and the tests named after it. */
data class RuleImpact(val id: String, val source: String, val files: List<String>, val tests: List<String>)

/**
 * What a detected change touches (PM-LAW-005): the changed articles of [law] → the rules citing them → their files and
 * tests. [articles] is null when the change could not be placed in an article; [rules] is then every rule citing [law]
 * at all, so a human still searches nothing — they read a longer list.
 */
data class ImpactReport(val law: String, val articles: List<String>?, val catalogue: String, val rules: List<RuleImpact>) {
    val articleKnown: Boolean get() = articles != null
}

/**
 * The impact index the build writes (`:app:impactIndex`, from docs/rules.json and the repo's `Rule:` tags and
 * rule-named tests) and ships as the resource `law/impact-index.json`. Generated, never edited.
 */
class ImpactIndex(val catalogue: String, val rules: List<RuleImpact>) {

    // Rule: PM-LAW-005
    fun report(law: String, changed: Set<String>?): ImpactReport {
        val citing = rules.filter { law in it.source }
        val hit = if (changed == null) citing else citing.filter { (articlesCited(it.source) intersect changed).isNotEmpty() }
        return ImpactReport(law, changed?.sortedWith(ARTICLE_ORDER), catalogue, hit)
    }

    private class Stored(val catalogue: String, val rules: List<RuleImpact>)

    companion object {
        const val RESOURCE = "law/impact-index.json"

        /** The index the build shipped; a build without one is a broken build, never an empty report. */
        val shipped: ImpactIndex by lazy {
            val stream = checkNotNull(ImpactIndex::class.java.classLoader.getResourceAsStream(RESOURCE)) { "$RESOURCE is missing: the build writes it (:app:impactIndex)" }
            val stored = stream.use { jacksonObjectMapper().readValue<Stored>(it) }
            check(stored.rules.isNotEmpty()) { "$RESOURCE lists no rule" }
            ImpactIndex(stored.catalogue, stored.rules)
        }

        private val ARTICLE_ORDER = compareBy<String>({ it.takeWhile(Char::isDigit).toInt() }, { it.dropWhile(Char::isDigit) })

        // "чл. 51", "чл. 46б", "чл. 48–50", "чл. 50, 51", "чл. 19, 23, 38" — never the numbers of an ал. or т. after them
        private const val ONE = """\d+[а-я]?(?![а-я\d])(?:\s*[–—-]\s*\d+)?"""
        private val CITED = Regex("""чл\.\s*($ONE(?:\s*(?:,|и)\s*(?!ал\.|т\.)$ONE)*)""")
        private val ITEM = Regex("""(\d+)([а-я]?)(?:\s*[–—-]\s*(\d+))?""")

        /** Every article a rule's `source` cites, by number and letter ("51", "46б"). */
        // Rule: PM-LAW-005
        fun articlesCited(source: String): Set<String> = CITED.findAll(source).flatMap { list ->
            ITEM.findAll(list.groupValues[1]).flatMap { m ->
                val (from, letter, to) = m.destructured
                if (to.isEmpty()) sequenceOf(from + letter) else (from.toInt()..to.toInt()).asSequence().map(Int::toString)
            }
        }.toSet()

        // An article of a published statute opens "Чл. 51."; a transitional or final provision "§ 3." — the end of the
        // article before it, and a part no rule's citation maps to
        private val ARTICLE = Regex("""(?:^|[\s>])(?:Чл\.\s*(\d+[а-я]?)|(§)\s*(\d+[а-я]?))\.""")
        private val MARKUP = Regex("""<[^>]*>""")
        private val SPACE = Regex("""\s+""")

        /**
         * The articles whose text differs between two retrievals of a statute, or null when the change cannot be placed
         * in one: a page with no articles (an index of ДВ issues), or a change outside every article (a § provision —
         * the strict reading: it may amend any article, so the report names every rule citing the law).
         */
        // Rule: PM-LAW-005
        fun changedArticles(previous: ByteArray, current: ByteArray): Set<String>? {
            val before = articlesOf(previous)
            val after = articlesOf(current)
            if (before.isEmpty() || after.isEmpty()) return null
            val changed = (before.keys + after.keys).filter { before[it] != after[it] }.toSet()
            return changed.takeIf { it.isNotEmpty() && it.none { key -> key.startsWith("§") } }
        }

        private fun articlesOf(bytes: ByteArray): Map<String, String> {
            val text = bytes.toString(Charsets.UTF_8).replace(MARKUP, " ")
            val heads = ARTICLE.findAll(text).toList()
            return heads.mapIndexed { i, m ->
                val end = heads.getOrNull(i + 1)?.range?.first ?: text.length
                (m.groupValues[1].ifEmpty { m.groupValues[2] + m.groupValues[3] }) to text.substring(m.range.last + 1, end).replace(SPACE, " ").trim()
            }.toMap()
        }
    }
}
