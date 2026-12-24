package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.kernel.eur
import zues.law.jointMeetingMajorityOn
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The share agreement's checks and the split of a facility's cost (MNT-12, ADR-004 §2 and §7). */
class SharedFacilityTest {

    private val today = LocalDate.of(2026, 12, 24)
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val law = { d: LocalDate -> jointMeetingMajorityOn(d.toString()) }

    private fun rep(vote: RepresentativeVote?, name: String = "Представител") = RecordRepresentative(name, vote != null, vote)

    private fun joint(aVotes: List<RepresentativeVote?>, bVotes: List<RepresentativeVote?>, held: LocalDate = today, shares: Pair<String, String> = "60" to "40") = RecordShareAgreement(
        SharePurpose.SHARED_PART_REPAIR, true, ShareBasis.JOINT_MEETING, held,
        listOf(RecordParticipant(a, shares.first, "ОС-А-7", aVotes.map { rep(it) }), RecordParticipant(b, shares.second, "ОС-Б-3", bVotes.map { rep(it) })),
    )

    @Test
    fun `PM-ORG-010 a repair of a shared part between separate condominiums is decided by their joint meeting`() {
        val separately = RecordShareAgreement(SharePurpose.SHARED_PART_REPAIR, true, ShareBasis.SEPARATE, null, listOf(RecordParticipant(a, "60", "ОС-А-7"), RecordParticipant(b, "40", "ОС-Б-3")))
        assertThatThrownBy { shareAgreement(separately, law, today) }.hasMessageContaining("joint meeting")
        // the manager states the entrances are not separate condominiums: each assembly may decide on its own
        assertThat(shareAgreement(separately.copy(separateCondominiums = false), law, today).basis).isEqualTo(ShareBasis.SEPARATE)
        // shares sum to exactly 100, between two or more entrances
        assertThatThrownBy { shareAgreement(separately.copy(separateCondominiums = false, participants = listOf(RecordParticipant(a, "60", "x"), RecordParticipant(b, "39.9999", "y"))), law, today) }.hasMessageContaining("100%")
        assertThatThrownBy { shareAgreement(separately.copy(separateCondominiums = false, participants = listOf(RecordParticipant(a, "100", "x"))), law, today) }.hasMessageContaining("two or more")
    }

    @Test
    fun `PM-ORG-010 a joint meeting seats equal representatives and stands on the law's majority of those present`() {
        val f = RepresentativeVote.FOR
        val x = RepresentativeVote.AGAINST
        assertThatThrownBy { shareAgreement(joint(listOf(f, f), listOf(f)), law, today) }.hasMessageContaining("equal number")
        // two of three present for: two thirds reached; one of the absent counts for nothing
        val passed = shareAgreement(joint(listOf(f, f), listOf(x, null)), law, today)
        assertThat(passed.majority).contains("2 of 3 for").contains("JOINT_MEETING_MAJORITY@2026-12-24")
        assertThat(passed.participants.map { it.bindingEffect }).containsExactly(null, VOTED_AGAINST_UNCONFIRMED)
        assertThatThrownBy { shareAgreement(joint(listOf(f, f), listOf(x, x)), law, today) }.hasMessageContaining("below")
        // the row is not in force before its day, and no meeting is recorded before it is held
        assertThatThrownBy { shareAgreement(joint(listOf(f, f), listOf(f, f), held = today.minusDays(1)), law, today) }.hasMessageContaining("no joint-meeting majority")
        assertThatThrownBy { shareAgreement(joint(listOf(f), listOf(f)), law, today.minusDays(1)) }.hasMessageContaining("not after today")
    }

    @Test
    fun `PM-ORG-010 shared asset costs allocate across participating entrances before per-unit split`() {
        val d = shareAgreement(joint(listOf(RepresentativeVote.FOR), listOf(RepresentativeVote.FOR), shares = "33.3333" to "66.6667"), law, today)
        val agreement = ShareAgreement(UUID.randomUUID(), d.purpose, d.separateCondominiums, d.basis, d.meetingHeldOn, d.majority, d.participants, "PM-ORG-010", "h", "v", "e", Instant.EPOCH)
        val split = allocateAcrossEntrances(eur(10001), agreement)
        assertThat(split.values.sumOf { it.amountMinor }).isEqualTo(10001L)
        assertThat(split.mapValues { it.value.amountMinor }).containsEntry(a, 3334L).containsEntry(b, 6667L)
    }
}
