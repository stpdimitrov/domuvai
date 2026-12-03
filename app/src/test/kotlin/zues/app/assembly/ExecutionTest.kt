package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.constantOn
import zues.law.statutoryDeadline
import java.security.MessageDigest

/** The day a decision must be executed by: the term it states, or the law's days from its announcement. */
class ExecutionTest {

    @Test
    fun `PM-GA-025 the term the decision states wins, as the calendar date it states`() {
        assertThat(executionDue("2026-10-01", "2027-01-30")!!.dueOn).isEqualTo("2027-01-30")    // later than the 14 days, and a Saturday: as stated
        assertThat(executionDue("2026-10-01", "2026-10-05")!!.dueOn).isEqualTo("2026-10-05")    // sooner than the 14 days
        assertThat(executionDue("2026-10-01", "2026-09-30")!!.dueOn).isEqualTo("2026-09-30")    // even a term before the announcement: as stated, never moved
        assertThat(executionDue("2026-10-01", "2027-01-30")!!.basis).contains("the term the decision states: 2027-01-30")
    }

    @Test
    fun `PM-GA-025 with no term stated the decision is due 14 calendar days after the protocol was posted, through the one deadline utility`() {
        assertThat(executionDue("2026-10-01", null)!!.dueOn).isEqualTo("2026-10-15")            // a Thursday: day 14
        assertThat(executionDue("2026-10-03", null)!!.dueOn).isEqualTo("2026-10-19")            // day 14 a Saturday: the next working day
        for (posted in listOf("2026-09-03", "2026-10-01", "2026-10-03", "2026-12-10", "2027-03-01")) {
            assertThat(executionDue(posted, null)!!.dueOn)
                .isEqualTo(statutoryDeadline(posted, constantOn("GA_EXECUTION_DAYS", posted).value.toInt(), posted))
        }
    }

    @Test
    fun `PM-GA-025 the number is the law's in force on the announcement day, and the answer carries its basis and versions`() {
        assertThat(executionDue("2026-09-03", null)!!.dueOn).isEqualTo("2026-09-17")            // the first day the law holds the number
        assertThat(executionDue("2026-09-02", null)).isNull()                                    // a day before it: no number, so no day is invented
        val due = executionDue("2026-10-01", null)!!
        assertThat(due.basis).isEqualTo("announced 2026-10-01; no term stated: GA_EXECUTION_DAYS 14 in force from 2026-09-03 (чл. 38 ал. 1 ЗУЕС); due 2026-10-15")
        assertThat(due.basisHash).isEqualTo(MessageDigest.getInstance("SHA-256").digest(due.basis.toByteArray()).joinToString("") { "%02x".format(it) })
        assertThat(due.lawVersion).isEqualTo(CATALOGUE_VERSION)
        assertThat(due.engineVersion).isEqualTo(ENGINE_VERSION)
    }

    @Test
    fun `PM-GA-025 a decision not yet announced has no due day, whether or not it states a term`() {
        assertThat(executionDue(null, null)).isNull()
        assertThat(executionDue(null, "2027-01-30")).isNull()
    }
}
