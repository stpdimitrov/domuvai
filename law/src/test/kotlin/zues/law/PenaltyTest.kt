package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import zues.law.PenaltyProvision.ART_55_1_ENTITY
import zues.law.PenaltyProvision.ART_55_1_PERSON
import zues.law.PenaltyProvision.ART_55_2_ENTITY
import zues.law.PenaltyProvision.ART_55_2_PERSON
import zues.law.PenaltyProvision.ART_55_3_ENTITY
import zues.law.PenaltyProvision.ART_55_3_PERSON
import zues.law.PenaltyProvision.ART_55_4
import zues.law.PenaltyProvision.ART_55_4_REPEAT
import zues.law.PenaltyProvision.ART_56_1
import zues.law.PenaltyProvision.ART_56_2
import zues.law.PenaltyProvision.ART_56_3
import zues.law.PenaltyProvision.ART_56_4
import zues.law.PenaltyProvision.ART_56_5
import zues.law.PenaltyProvision.ART_56V
import java.time.LocalDate

/** The fines of чл. 55–56в ЗУЕС per paragraph — the recommended answer of 2026-12-24, 5.3 (PM-SYS-009). */
class PenaltyTest {

    /** paragraph → EUR minor units (min, max) and the day the present wording is in force, as the answer's table gives them. */
    private val table = mapOf(
        ART_55_1_PERSON to Triple(1023L, 5113L, "2009-05-01"),
        ART_55_1_ENTITY to Triple(7669L, 17895L, "2009-05-01"),
        ART_55_2_PERSON to Triple(2556L, 7669L, "2009-05-01"),
        ART_55_2_ENTITY to Triple(10226L, 25565L, "2009-05-01"),
        ART_55_3_PERSON to Triple(2556L, 12782L, "2023-09-29"),
        ART_55_3_ENTITY to Triple(5113L, 25565L, "2023-09-29"),
        ART_55_4 to Triple(25565L, 51129L, "2024-12-31"),
        ART_55_4_REPEAT to Triple(76694L, 102258L, "2024-12-31"),
        ART_56_1 to Triple(15339L, 51129L, "2009-05-01"),
        ART_56_2 to Triple(5113L, 25565L, "2024-12-31"),
        ART_56_3 to Triple(2556L, 20452L, "2024-12-31"),
        ART_56_4 to Triple(25565L, 51129L, "2009-05-01"),
        ART_56_5 to Triple(51129L, 102258L, "2024-12-31"),
        ART_56V to Triple(76694L, 102258L, "2024-12-31"),
    )

    @Test
    fun `PM-SYS-009 every paragraph of чл 55 to 56в has its own EUR range in force from its day, and none the day before`() {
        assertEquals(PenaltyProvision.entries.toSet(), table.keys)
        table.forEach { (p, expected) ->
            val (min, max, from) = expected
            assertNotNull(fineRangeOn(p, from), p.label)
            val range = fineRangeOn(p, from)!!
            assertEquals(min, range.min.value.toLong(), p.label)
            assertEquals(max, range.max.value.toLong(), p.label)
            assertTrue(min < max, p.label)
            assertNull(fineRangeOn(p, LocalDate.parse(from).minusDays(1).toString()), p.label)
            assertEquals(from, fineRangeOn(p, "2026-12-24")!!.min.inForceFrom, p.label)
        }
    }

    @Test
    fun `PM-SYS-009 every fine is a recommended answer - unverified, with its paragraph and a TODO for counsel`() {
        PenaltyProvision.entries.flatMap { listOf(it.minCode, it.maxCode) }.forEach { code ->
            val c = constantInForce(code, "2026-12-24")!!
            assertFalse(c.verified, code)
            assertEquals("PM-SYS-009", c.rule, code)
            assertTrue(c.todoLegal!!.contains("not confirmed by counsel"), code)
            assertTrue(c.source.contains("recommended answer 2026-12-24, 5.3"), code)
            assertTrue(c in unverified(), code)
        }
    }

    @Test
    fun `PM-SYS-009 the paragraph names who it falls on, and чл 55 ал 4 alone has a repeat tier`() {
        assertEquals(listOf(ART_55_4_REPEAT), PenaltyProvision.entries.filter { it.repeat })
        assertEquals("чл. 55 ал. 1 ЗУЕС (физическо лице)", ART_55_1_PERSON.label)
        assertEquals("чл. 55 ал. 3 ЗУЕС (юридическо лице)", ART_55_3_ENTITY.label)
        assertEquals("чл. 55 ал. 4 ЗУЕС (повторно нарушение)", ART_55_4_REPEAT.label)
        assertEquals("чл. 56в ЗУЕС", ART_56V.label)
        val codes = PenaltyProvision.entries.flatMap { listOf(it.minCode, it.maxCode) }
        assertEquals(codes.size, codes.toSet().size)
    }
}
