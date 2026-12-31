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
        CatalogueRelease(version, SignOff.APPROVED, "2027-02-01", "a test change", sources, "A. Counsel", "a test bar registration", "2027-01-31", "a test approval")

    @Test
    fun `PM-LAW-006 the published catalogue version passes the sign-off gate, approved or released without sign-off by the owner's decision`() {
        assertNull(releaseRefusal(CATALOGUE_VERSION), "the catalogue cannot be published so")
    }

    @Test
    fun `PM-LAW-006 v1_3 to v1_9 stand as released without legal sign-off, never as approved, and the screen can flag it`() {
        val historical = CATALOGUE_RELEASES.filter { VERSION_ORDER.compare(it.version, "1.9") <= 0 }
        assertEquals(listOf("1.3", "1.4", "1.5", "1.6", "1.7", "1.8", "1.9"), historical.map { it.version })
        historical.forEach {
            assertEquals(SignOff.RELEASED_WITHOUT_SIGN_OFF, it.signOff, "v${it.version} has no legal sign-off")
            assertNull(it.approvedBy)
            assertTrue(it.record.contains(WITHOUT_SIGN_OFF_DECISION), "v${it.version} cites the owner's decision")
            assertNull(releaseRefusal(it.version), "v${it.version} stands as history")
        }
        val shown = catalogueSignOff("1.9")
        assertEquals(SignOff.RELEASED_WITHOUT_SIGN_OFF, shown.signOff)
        assertNull(shown.approvedBy)
    }

    @Test
    fun `PM-LAW-006 v1_10 stands as released without legal sign-off under the owner's decision of 2026-12-31, never as approved`() {
        val v110 = CATALOGUE_RELEASES.single { it.version == "1.10" }
        assertEquals(SignOff.RELEASED_WITHOUT_SIGN_OFF, v110.signOff)
        assertNull(v110.approvedBy)
        assertNull(v110.legalCapacity)
        assertTrue(v110.record.contains(V1_10_WITHOUT_SIGN_OFF_DECISION), "v1.10 cites its own decision")
        assertTrue(v110.record.contains("not counsel's answer"), "v1.10 says it is the owner's assumption")
        assertNull(releaseRefusal("1.10"))
        val shown = catalogueSignOff("1.10")
        assertEquals(SignOff.RELEASED_WITHOUT_SIGN_OFF, shown.signOff, "the screen flags v1.10 as the others")
        assertNull(shown.approvedBy)
    }

    @Test
    fun `PM-LAW-006 each decision covers only its own versions — v1_10 cannot cite the 2026-12-25 decision, nor v1_9 the 2026-12-31 one`() {
        val v110 = CATALOGUE_RELEASES.single { it.version == "1.10" }
        val v19 = CATALOGUE_RELEASES.single { it.version == "1.9" }
        assertTrue(releaseRefusal("1.10", listOf(v110.copy(record = "$NO_SIGN_OFF stands under $WITHOUT_SIGN_OFF_DECISION")))!!.contains("cite the owner's decision for it"))
        assertTrue(releaseRefusal("1.9", listOf(v19.copy(record = "$NO_SIGN_OFF stands under $V1_10_WITHOUT_SIGN_OFF_DECISION")))!!.contains("cite the owner's decision for it"))
        assertEquals(WITHOUT_SIGN_OFF_DECISION, WITHOUT_SIGN_OFF_DECISIONS["1.9"])
        assertEquals(V1_10_WITHOUT_SIGN_OFF_DECISION, WITHOUT_SIGN_OFF_DECISIONS["1.10"])
    }

    @Test
    fun `PM-LAW-006 v1_11 without a named approver and the ДВ reference is still refused, even citing an owner's decision`() {
        assertTrue(releaseRefusal("1.11")!!.contains("0 release rows"), "bumping to 1.11 with no row is refused")
        val v110 = CATALOGUE_RELEASES.single { it.version == "1.10" }
        listOf(V1_10_WITHOUT_SIGN_OFF_DECISION, WITHOUT_SIGN_OFF_DECISION).forEach { decision ->
            val unsigned = v110.copy(version = "1.11", publishedOn = "2027-01-15", record = "$NO_SIGN_OFF stands under $decision")
            assertTrue(releaseRefusal("1.11", CATALOGUE_RELEASES + unsigned)!!.contains("has no owner's decision to stand without sign-off"))
        }
        assertTrue(releaseRefusal("1.11", CATALOGUE_RELEASES + approved("1.11").copy(sources = listOf(source.copy(issue = null))))!!.contains("ДВ issue"))
        assertNull(releaseRefusal("1.11", CATALOGUE_RELEASES + approved("1.11")), "approved by a named counsel with the ДВ reference, it ships")
    }

    @Test
    fun `PM-LAW-006 v2_0 with no row, or released without sign-off, is refused, and with a full approval row passes`() {
        assertTrue(releaseRefusal("2.0")!!.contains("0 release rows"), "bumping to 2.0 with no row is refused")
        val unsigned = CATALOGUE_RELEASES.last().copy(version = "2.0", publishedOn = "2027-02-01")
        assertTrue(releaseRefusal("2.0", CATALOGUE_RELEASES + unsigned)!!.contains("has no owner's decision to stand without sign-off"))
        assertTrue(releaseRefusal("2.0", CATALOGUE_RELEASES + approved("2.0").copy(approvedBy = null))!!.contains("no named approver"))
        val full = CATALOGUE_RELEASES + approved("2.0")
        assertNull(releaseRefusal("2.0", full))
        assertEquals(SignOff.APPROVED, catalogueSignOff("2.0", full).signOff)
        assertEquals("A. Counsel", catalogueSignOff("2.0", full).approvedBy)
    }

    @Test
    fun `PM-LAW-006 a historical row naming an approver or not citing the owner's decision is refused`() {
        val v19 = CATALOGUE_RELEASES.last { it.version == "1.9" }
        assertTrue(releaseRefusal("1.9", listOf(v19.copy(approvedBy = "someone")))!!.contains("names an approval"))
        assertTrue(releaseRefusal("1.9", listOf(v19.copy(record = "$NO_SIGN_OFF nothing decided")))!!.contains("cite the owner's decision for it"))
        assertTrue(releaseRefusal("1.9", listOf(v19.copy(record = WITHOUT_SIGN_OFF_DECISION)))!!.contains("cite the owner's decision"))
    }

    @Test
    fun `PM-LAW-006 every published version has one row, oldest first, and a row with no approver says it has none`() {
        val versions = CATALOGUE_RELEASES.map { it.version }
        assertEquals(versions.distinct().sortedWith(VERSION_ORDER), versions, "rows are appended, one per version, oldest first")
        assertEquals(CATALOGUE_VERSION, versions.last(), "the published version is the newest row")
        CATALOGUE_RELEASES.filter { it.approvedBy == null }.forEach {
            assertTrue(it.record.startsWith("unapproved — no legal sign-off;"), "v${it.version} must say it is unapproved")
            assertEquals(SignOff.RELEASED_WITHOUT_SIGN_OFF, it.signOff, "v${it.version} with no approver is not approved")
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
