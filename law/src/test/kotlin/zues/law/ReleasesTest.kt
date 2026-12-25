package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Rule: PM-LAW-006 — "The catalogue version cannot be published without an approval row carrying a source reference."
 * The first test is the gate on the real table; the others pin what the gate refuses, on test-local rows.
 */
class ReleasesTest {

    private val source = GazetteSource("ЗУЕС", "ДВ бр. 82/2023", "чл. 17 ал. 2")
    private fun approved(version: String = "9.1", sources: List<GazetteSource> = listOf(source)) =
        CatalogueRelease(version, "2027-02-01", "a test change", sources, "A. Counsel", "a test bar registration", "2027-01-31", "a test approval")

    @Test
    fun `PM-LAW-006 the published catalogue version has an approval row with legal sign-off and a ДВ issue and article`() {
        assertNull(releaseRefusal(CATALOGUE_VERSION), "the catalogue cannot be published so")
    }

    @Test
    fun `PM-LAW-006 every published version has one row, oldest first, and a row with no approver says it has none`() {
        val versions = CATALOGUE_RELEASES.map { it.version }
        val order = compareBy<String>({ it.substringBefore('.').toInt() }, { it.substringAfter('.').toInt() })
        assertEquals(versions.distinct().sortedWith(order), versions, "rows are appended, one per version, oldest first")
        assertEquals(CATALOGUE_VERSION, versions.last(), "the published version is the newest row")
        CATALOGUE_RELEASES.filter { it.approvedBy == null }.forEach {
            assertTrue(it.record.startsWith("unapproved — no legal sign-off;"), "v${it.version} must say it is unapproved")
        }
    }

    @Test
    fun `PM-LAW-006 an approved row naming the act, the ДВ issue and the article may be published`() {
        assertNull(releaseRefusal("9.1", listOf(approved())))
        assertNull(releaseRefusal("9.1", listOf(approved(sources = listOf(GazetteSource("ЗУЕС", "ДВ бр. 6/2009", "§ 1 ДР"))))))
    }

    @Test
    fun `PM-LAW-006 a version with no row, two rows, no approver, no legal capacity or no approval day is refused`() {
        assertTrue(releaseRefusal("9.1", emptyList())!!.contains("0 release rows"))
        assertTrue(releaseRefusal("9.1", listOf(approved(), approved()))!!.contains("2 release rows"))
        assertTrue(releaseRefusal("9.1", listOf(approved().copy(approvedBy = null)))!!.contains("no named approver"))
        assertTrue(releaseRefusal("9.1", listOf(approved().copy(approvedBy = " ")))!!.contains("no named approver"))
        assertTrue(releaseRefusal("9.1", listOf(approved().copy(legalCapacity = null)))!!.contains("sign off legally"))
        assertTrue(releaseRefusal("9.1", listOf(approved().copy(approvedOn = null)))!!.contains("no approval day"))
    }

    @Test
    fun `PM-LAW-006 a release published before its approval is refused`() {
        assertTrue(releaseRefusal("9.1", listOf(approved().copy(approvedOn = "2027-02-02")))!!.contains("before its approval"))
        assertNull(releaseRefusal("9.1", listOf(approved().copy(approvedOn = "2027-02-01"))), "approved the day it was published")
    }

    @Test
    fun `PM-LAW-006 an approval with no source, no ДВ issue, no article or no act is refused`() {
        assertTrue(releaseRefusal("9.1", listOf(approved(sources = emptyList())))!!.contains("no ДВ issue and article"))
        listOf(
            source.copy(issue = null),
            source.copy(issue = "82/2023"),
            source.copy(issue = "ДВ бр. 82"),
            source.copy(article = "—"),
            source.copy(article = "article 17"),
            source.copy(act = ""),
        ).forEach { bad ->
            val refusal = releaseRefusal("9.1", listOf(approved(sources = listOf(source, bad))))
            assertTrue(refusal?.contains("does not name an act, a ДВ issue") == true, "$bad must be refused, was $refusal")
        }
    }
}
