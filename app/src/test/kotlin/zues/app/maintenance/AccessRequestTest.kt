package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.law.ACCESS_NOTICE_PERIOD_DAYS
import zues.law.constantInForce
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class AccessRequestTest {

    private val at = Instant.parse("2026-03-02T10:00:00Z")
    private val noticed = LocalDate.of(2026, 3, 2)
    private val due = LocalDate.of(2026, 3, 9)
    private val request = AccessRequest(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), AccessPurpose.MEASUREMENT, noticed, null, due, due.plusDays(1), null, at)

    @Test
    fun `PM-MNT-004 access request workflow with notice period, refusal reason and escalation`() {
        // the notice period is the law's and none is sourced: the due day is the one stated, never a typed default
        assertThat(constantInForce(ACCESS_NOTICE_PERIOD_DAYS, "2026-12-23")).isNull()
        assertThat(answerDue(noticed, null)).isEqualTo(null to null)
        assertThat(answerDue(noticed, due)).isEqualTo(due to null)
        // unanswered: awaiting through the due day, then for escalation
        assertThat(accessStatus(request, due)).isEqualTo(AccessStatus.AWAITING_ANSWER)
        assertThat(accessStatus(request, due.plusDays(1))).isEqualTo(AccessStatus.UNANSWERED)
        // an answer decides from its day; a refusal carries its reason
        val refused = request.copy(answer = AccessAnswered(AccessAnswer.REFUSED, "няма да съм в страната", noticed.plusDays(3), at))
        assertThat(accessStatus(refused, noticed.plusDays(2))).isEqualTo(AccessStatus.AWAITING_ANSWER)
        assertThat(accessStatus(refused, noticed.plusDays(3))).isEqualTo(AccessStatus.REFUSED)
        assertThat(accessStatus(request.copy(answer = AccessAnswered(AccessAnswer.GRANTED, null, due.plusDays(2), at)), due.plusDays(2))).isEqualTo(AccessStatus.GRANTED)
        // an escalation closes a refused or unanswered request
        val escalated = refused.copy(escalation = AccessEscalated(due, "към общото събрание", null, at))
        assertThat(accessStatus(escalated, due)).isEqualTo(AccessStatus.ESCALATED)
        assertThat(AccessPurpose.entries.map { it.name }).containsExactly("SURVEY", "DESIGN", "MEASUREMENT", "CONSTRUCTION", "INSTALLATION")
    }

    @Test
    fun `PM-MNT-004 a refusal of approved works goes to the mayor, whose order is due a month on and overdue after`() {
        // one month from the request, rolled off a non-working day: 2027-01-04 + 1 month = 2027-02-04 (Thursday)
        val asked = LocalDate.of(2027, 1, 4)
        assertThat(mayorOrderDue(asked)).isEqualTo(LocalDate.of(2027, 2, 4))
        // 2027-01-06 + 1 month = Saturday 2027-02-06: rolled to Monday 2027-02-08
        assertThat(mayorOrderDue(LocalDate.of(2027, 1, 6))).isEqualTo(LocalDate.of(2027, 2, 8))
        // before the law holds the term, no due day is invented
        assertThat(mayorOrderDue(LocalDate.of(2026, 1, 5))).isNull()
        val refused = request.copy(answer = AccessAnswered(AccessAnswer.REFUSED, "не", noticed.plusDays(1), at), escalation = AccessEscalated(noticed.plusDays(2), "x", null, at))
        val toMayor = refused.copy(mayorRequest = MayorRequested(UUID.randomUUID(), asked, listOf(UUID.randomUUID(), UUID.randomUUID()), asked, null, mayorOrderDue(asked), at))
        assertThat(accessStatus(toMayor, asked.minusDays(1))).isEqualTo(AccessStatus.ESCALATED)
        assertThat(accessStatus(toMayor, LocalDate.of(2027, 2, 4))).isEqualTo(AccessStatus.MAYOR_ORDER_DUE)
        assertThat(accessStatus(toMayor, LocalDate.of(2027, 2, 5))).isEqualTo(AccessStatus.MAYOR_ORDER_OVERDUE)
        val ordered = toMayor.copy(mayorOrder = MayorOrdered(LocalDate.of(2027, 2, 10), UUID.randomUUID(), at))
        assertThat(accessStatus(ordered, LocalDate.of(2027, 2, 10))).isEqualTo(AccessStatus.MAYOR_ORDERED)
    }
}
