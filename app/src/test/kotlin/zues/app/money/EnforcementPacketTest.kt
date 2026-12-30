package zues.app.money

import zues.app.FieldCipher
import org.springframework.jdbc.core.JdbcTemplate
import org.mockito.Mockito.mockingDetails
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.assembly.DecisionAnnouncement
import zues.app.assembly.GaDecisions
import zues.app.assembly.PostingAct
import zues.app.assembly.RecordedTally
import zues.app.identity_org.PartyNames
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.app.registry.HeldOn
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.OwnershipChanges
import zues.app.registry.TitleRole
import zues.app.registry.UnitForCharging
import zues.app.registry.Units
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * чл. 410 ГПК packets (PM-DEBT-003, PM-DEBT-004): the decision, its tally and announcement, the debtors and the itemised
 * claim, frozen at issue; refused without the announcement act. No database — the table and its log are in `EnforcementPacketIT`.
 */
class EnforcementPacketTest {

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val owner = UUID.randomUUID()
    private val decisionId = UUID.randomUUID().toString()
    private val manager = Asking(Login("https://id.example.test", "manager"), UUID.randomUUID())
    // 2026-09-09T22:30Z is already 10 September in Sofia (PM-SYS-004)
    private val clock = Clock.fixed(Instant.parse("2026-09-09T22:30:00Z"), ZoneOffset.UTC)

    private val ledger = mutableListOf<PostingRow>()
    private val postings: PostingRepository = mock { on { findByUnitIdAndAccount(any(), any()) } doReturn emptyList() }
    private val stored = mutableListOf<EnforcementPacketRow>()
    private val packets: EnforcementPacketRepository = mock { on { findById(any()) } doReturn Optional.empty() }
    private val inserted = mutableListOf<Any>()
    private val aggregates: JdbcAggregateTemplate = mock { on { insert(any<Any>()) } doAnswer { inserted += it.arguments[0]; it.arguments[0] } }
    private val units: Units = mock { on { forEntrance(any(), any()) } doReturn listOf(UnitForCharging(unitId, "ап. 1", "100.0000", false)) }
    private val tally = RecordedTally("PM-VOTE-002", "TOTAL", "GT", BigDecimal("50"), BigDecimal("80.5"), BigDecimal("70.25"), BigDecimal("10.25"), BigDecimal.ZERO, false, "abc")
    private val act = PostingAct(LocalDate.parse("2026-04-05"), "входа", UUID.randomUUID(), Instant.parse("2026-04-05T08:00:00Z"))
    private var announced: DecisionAnnouncement? = DecisionAnnouncement(decisionId, "Месечна вноска за управление", LocalDate.parse("2026-04-01"), tally, null, act)
    private val decisions: GaDecisions = mock { on { announcement(any(), any()) } doAnswer { announced } }
    private val holdings: Holdings = mock {
        on { inForce(any(), any(), any()) } doAnswer {
            HeldOn(listOf(Holding(owner, unitId, "OWN", "1", "100", "100", "DECLARED"), Holding(UUID.randomUUID(), UUID.randomUUID(), "OWN", "1", "0", "0", "DECLARED")), emptyList())
        }
    }
    /** Each party its own name: the owner Иван Петров, any other its id's first letters. */
    private fun nameOf(party: UUID) = if (party == owner) "Иван Петров" else "Страна ${party.toString().take(8)}"
    private val names = PartyNames { _, _, ids, _ -> ids.associateWith(::nameOf) }
    private val cipher: FieldCipher = mock {
        on { seal(any(), any(), any()) } doAnswer { it.getArgument<String>(2).reversed().toByteArray() }
        on { open(any(), any(), any()) } doAnswer { String(it.getArgument<ByteArray>(2)).reversed() }
    }
    private val jdbc: JdbcTemplate = mock()
    private val writer = EnforcementPacketWriter(jdbc, cipher)
    private val changes: OwnershipChanges = mock { on { changedOn(any(), any()) } doReturn emptyList() }
    private val runs: ChargeRunRepository = mock { on { findById(any()) } doReturn Optional.empty() }
    private val attribution = OwnerAttribution(holdings, changes, runs, mock(), mock(), TermStarts.OwnDate, SaleSplit.BY_DUE_DAY) { 30L }
    private val service = EnforcementPacketService(
        packets, ArrearsService(postings) { 30L }, decisions, postings, attribution, names, units, aggregates, jdbc, clock, writer,
    )

    /** The packets written, rebuilt from what the insert bound, in its column order. */
    private fun rows(): List<EnforcementPacketRow> = mockingDetails(jdbc).invocations
        .filter { it.method.name == "update" }
        .map { call ->
            val a = call.arguments.drop(1).flatMap { if (it is Array<*>) it.toList() else listOf(it) }
            EnforcementPacketRow(
                a[0] as UUID, a[1] as UUID, a[2] as UUID, a[3] as String, a[4] as LocalDate, a[5] as Long,
                JsonbValue(a[6] as String), a[7] as String, a[8] as String, a[9] as String, a[10] as String, a[11] as UUID?,
            )
        }

    private fun posted(date: String, amountMinor: Long, journal: UUID = UUID.randomUUID()) {
        ledger += PostingRow(UUID.randomUUID(), entranceId, journal, Ledger.RECEIVABLE, unitId, amountMinor, "EUR", LocalDate.parse(date), null)
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(ledger.toList())
    }

    private fun issue(key: String, debtor: UUID? = null): EnforcementPacketView {
        val view = service.issue(entranceId, unitId, decisionId, key, manager, "PM-SEC-001", debtor)
        stored += rows().last()
        whenever(packets.findById(stored.last().id)).thenReturn(Optional.of(stored.last()))
        whenever(packets.findByUnitId(unitId)).thenReturn(stored.toList())
        return view
    }

    @Test
    fun `PM-DEBT-003 one call issues the packet with the decision, its tally and the arrears statement, frozen at issue`() {
        posted("2026-07-01", 10_000)              // due 31 July: past due on 10 September
        posted("2026-09-01", 5_000)               // due 1 October: not yet claimed
        val issued = issue("k-1")
        val c = issued.contents
        assertThat(c.issuedOn).isEqualTo("2026-09-10")
        assertThat(c.decision.decisionId to c.decision.text).isEqualTo(decisionId to "Месечна вноска за управление")
        assertThat(c.tally!!.forParts to c.tally!!.represented).isEqualTo("70.25" to "80.5")
        assertThat(c.items).containsExactly(PacketClaimItem("2026-07-01", "2026-07-31", 10_000))
        assertThat(c.claimMinor).isEqualTo(10_000L)
        assertThat(stored.single().lawVersion to stored.single().engineVersion).isEqualTo(CATALOGUE_VERSION to ENGINE_VERSION)
        assertThat(stored.single().basisHash).isEqualTo(BasisJson.hash(stored.single().basis.json))
        assertThat(inserted.filterIsInstance<EnforcementPacketLogRow>().map { it.act to it.packetId }).containsExactly("ISSUE" to stored.single().id)

        posted("2026-09-10", -10_000)             // paid in full after the issue
        val read = service.read(entranceId, unitId, issued.packetId, manager, "PM-SEC-002")
        assertThat(read.contents.claimMinor).isEqualTo(10_000L)
        assertThat(read.contents.items).isEqualTo(c.items)
        assertThat(read.basisHash).isEqualTo(issued.basisHash)
        assertThat(service.list(entranceId, unitId, manager, "PM-SEC-002").single().packetId).isEqualTo(issued.packetId)
        assertThat(inserted.filterIsInstance<EnforcementPacketLogRow>().map { it.act }).containsExactly("ISSUE", "READ", "READ")
    }

    @Test
    fun `PM-DEBT-004 the packet names the debtor and the announcement act, and refuses to export when the act is missing`() {
        posted("2026-07-01", 10_000)
        val c = issue("k-1").contents
        assertThat(c.debtors).containsExactly(PacketDebtor(owner, "1", "Иван Петров"))
        assertThat(c.announcement).isEqualTo(PacketAnnouncement("2026-04-05", "входа", act.recordedBy, "2026-04-05T08:00:00Z"))
        assertThat(stored.single().basis.json).doesNotContain("Иван Петров")   // the name is served from the book, never copied
        // Rule: PM-SEC-010 — the decision's words are not in the basis
        assertThat(stored.single().basis.json).contains("textSealed").doesNotContain("Месечна вноска")

        announced = announced!!.copy(posting = null, tally = null, protocolRef = "Протокол 3")   // a paper decision records no act
        assertThatThrownBy { issue("k-2") }.isInstanceOf(PacketRefused::class.java).hasMessageContaining("announcement")
        announced = null                                                                          // not passed, or not this entrance's
        assertThatThrownBy { issue("k-3") }.isInstanceOf(PacketRefused::class.java)
        assertThat(rows()).hasSize(1)
    }

    @Test
    fun `PM-DEBT-004 with no sale the packet is as before, one group naming the owner of every item`() {
        posted("2026-06-01", 4_000)
        posted("2026-07-01", 10_000)
        val c = issue("k-1").contents
        assertThat(c.debtors).containsExactly(PacketDebtor(owner, "1", "Иван Петров"))
        assertThat(c.items).containsExactly(PacketClaimItem("2026-06-01", "2026-07-01", 4_000), PacketClaimItem("2026-07-01", "2026-07-31", 10_000))
        assertThat(c.claimMinor).isEqualTo(14_000L)
        val group = c.groups.single()
        assertThat(group.from to group.until).isEqualTo(null to null)
        assertThat(group.debtors to group.items).isEqualTo(c.debtors to c.items)
        assertThat(group.claimMinor).isEqualTo(c.claimMinor)
        assertThat(c.debtorSource).isEqualTo(PacketDebtorSource(emptyList(), emptyList()))
    }

    @Test
    fun `PM-DEBT-012 a unit sold mid-year makes a packet with the seller's months under the seller and the buyer's under the buyer`() {
        val seller = owner
        val buyer = UUID.randomUUID()
        val sale = LocalDate.parse("2026-06-14")
        whenever(holdings.inForce(any(), any(), any())).thenAnswer { call ->
            HeldOn(listOf(Holding(if (call.getArgument<LocalDate>(1) < sale) seller else buyer, unitId, "OWN", "1", "100", "100", "DECLARED")), emptyList())
        }
        whenever(changes.changedOn(any(), any())).thenReturn(listOf(sale))
        val june = UUID.randomUUID()
        // June's run recorded TO_SELLER: due 1 July, after the sale, yet the seller's — the deployment now says BY_DUE_DAY
        whenever(runs.findById(june)).thenReturn(
            Optional.of(ChargeRunRow(june, entranceId, "2026-06", LocalDate.parse("2026-06-01"), JsonbValue("""{"saleSplit":"TO_SELLER"}"""), "h", "l", "e", RUN_ISSUED)),
        )
        posted("2026-05-01", 3_000)               // May ended before the sale: the seller's
        posted("2026-06-01", 4_000, june)
        posted("2026-07-01", 10_000)              // the buyer's
        posted("2026-09-01", 5_000)               // not yet due

        val c = issue("k-1").contents
        assertThat(c.groups.map { it.debtors.map(PacketDebtor::partyId) }).containsExactly(listOf(seller), listOf(buyer))
        assertThat(c.groups[0].items.map { it.debtDate }).containsExactly("2026-05-01", "2026-06-01")
        assertThat(c.groups[0].until to c.groups[1].from).isEqualTo("2026-06-14" to "2026-06-14")
        assertThat(c.groups[1].items).containsExactly(PacketClaimItem("2026-07-01", "2026-07-31", 10_000))
        assertThat(c.groups.map { it.claimMinor }).containsExactly(7_000L, 10_000L)
        assertThat(c.claimMinor).isEqualTo(17_000L)
        assertThat(c.groups.map { g -> g.debtors.single().name }).containsExactly(nameOf(seller), nameOf(buyer))   // each group identified
        assertThat(c.debtorSource!!.ownershipChangedOn).containsExactly("2026-06-14")
        assertThat(c.debtorSource!!.charges.single { it.journalId == june }).isEqualTo(PacketAttributionSource(june, june, "TO_SELLER"))

        // asked for one debtor, the packet is that debtor's claim alone
        val bought = issue("k-2", buyer).contents
        assertThat(bought.debtors.map { it.partyId }).containsExactly(buyer)
        assertThat(bought.groups.single().items).isEqualTo(c.groups[1].items)
        assertThat(bought.claimMinor to bought.items).isEqualTo(10_000L to c.groups[1].items)
        assertThatThrownBy { issue("k-3", UUID.randomUUID()) }.isInstanceOf(PacketRefused::class.java).hasMessageContaining("owes nothing")
    }

    /** The unit's owners: [before] until [sale], [after] from it. */
    private fun sold(sale: LocalDate, before: List<Holding>, after: List<Holding>) {
        whenever(holdings.inForce(any(), any(), any())).thenAnswer { call -> HeldOn(if (call.getArgument<LocalDate>(1) < sale) before else after, emptyList()) }
        whenever(changes.changedOn(any(), any())).thenReturn(listOf(sale))
    }

    private fun own(party: UUID, share: String = "1") = Holding(party, unitId, "OWN", share, "100", "100", "DECLARED")

    private fun advance(amountMinor: Long) = whenever(postings.findByUnitIdAndAccount(unitId, Ledger.ADVANCE)).thenReturn(
        listOf(PostingRow(UUID.randomUUID(), entranceId, UUID.randomUUID(), Ledger.ADVANCE, unitId, -amountMinor, "EUR", LocalDate.parse("2026-08-01"), null)),
    )

    private fun recorded(journal: UUID, period: String, split: SaleSplit) = whenever(runs.findById(journal)).thenReturn(
        Optional.of(ChargeRunRow(journal, entranceId, period, LocalDate.parse("$period-01"), JsonbValue("""{"saleSplit":"${split.name}"}"""), "h", "l", "e", RUN_ISSUED)),
    )

    @Test
    fun `PM-DEBT-012 the advance is applied once, oldest debt first, and a debtor it covers in full is not named`() {
        val buyer = UUID.randomUUID()
        sold(LocalDate.parse("2026-06-14"), listOf(own(owner)), listOf(own(buyer)))
        posted("2026-05-01", 3_000)               // the seller's
        posted("2026-07-01", 10_000)              // the buyer's
        advance(4_000)                            // Rule: PM-DEBT-008 — covers May, then 1 000 of July

        val c = issue("k-1").contents
        assertThat(c.debtors.map { it.partyId }).containsExactly(buyer)
        val group = c.groups.single()
        assertThat(Triple(group.overdueMinor, group.advanceMinor, group.claimMinor)).isEqualTo(Triple(10_000L, 1_000L, 9_000L))
        assertThat(Triple(c.overdueMinor, c.advanceMinor, c.claimMinor)).isEqualTo(Triple(10_000L, 1_000L, 9_000L))
        assertThat(c.items).containsExactly(PacketClaimItem("2026-07-01", "2026-07-31", 10_000))
        assertThatThrownBy { issue("k-2", owner) }.isInstanceOf(PacketRefused::class.java).hasMessageContaining("owes nothing")
    }

    @Test
    fun `PM-DEBT-012 a debt its run split by days is claimed in part from each owner`() {
        val buyer = UUID.randomUUID()
        sold(LocalDate.parse("2026-06-14"), listOf(own(owner)), listOf(own(buyer)))
        val june = UUID.randomUUID()
        recorded(june, "2026-06", SaleSplit.BY_DAYS)
        posted("2026-06-01", 3_000, june)         // 13 of June's 30 days the seller's: 1 300, the buyer 1 700

        val c = issue("k-1").contents
        assertThat(c.groups.map { it.debtors.single().partyId to it.items.single().outstandingMinor }).containsExactly(owner to 1_300L, buyer to 1_700L)
        assertThat(c.items.map { it.debtDate }).containsExactly("2026-06-01", "2026-06-01")
        assertThat(c.claimMinor).isEqualTo(3_000L)
        assertThat(c.debtorSource!!.charges.single()).isEqualTo(PacketAttributionSource(june, june, "BY_DAYS"))
    }

    @Test
    fun `PM-DEBT-012 a party in two owner periods is in both groups, the advance deducted once`() {
        val partner = UUID.randomUUID()
        sold(LocalDate.parse("2026-06-14"), listOf(own(owner)), listOf(own(owner, "0.5"), own(partner, "0.5")))
        posted("2026-05-01", 3_000)
        posted("2026-07-01", 10_000)
        advance(1_000)

        val both = issue("k-1", owner).contents
        assertThat(both.groups.map { g -> g.debtors.map { it.partyId }.toSet() }).containsExactly(setOf(owner), setOf(owner, partner))
        assertThat(both.groups.map { it.claimMinor }).containsExactly(2_000L, 10_000L)
        assertThat(Triple(both.overdueMinor, both.advanceMinor, both.claimMinor)).isEqualTo(Triple(13_000L, 1_000L, 12_000L))
        assertThat(both.debtors.map { it.partyId }).containsExactlyInAnyOrder(owner, partner)

        // the partner is jointly the debtor of the later period only
        val joint = issue("k-2", partner).contents
        assertThat(joint.groups.single().from).isEqualTo("2026-06-14")
        assertThat(Triple(joint.overdueMinor, joint.advanceMinor, joint.claimMinor)).isEqualTo(Triple(10_000L, 0L, 10_000L))
    }

    @Test
    fun `PM-DEBT-012 a key reused for another debtor, or for none, is refused`() {
        val buyer = UUID.randomUUID()
        sold(LocalDate.parse("2026-06-14"), listOf(own(owner)), listOf(own(buyer)))
        posted("2026-05-01", 3_000)
        posted("2026-07-01", 10_000)
        val first = issue("k-1", buyer)
        assertThat(first.contents.debtorPartyId).isEqualTo(buyer)
        whenever(packets.findByEntranceIdAndIdempotencyKey(entranceId, "k-1")).thenReturn(stored.single())

        assertThat(issue("k-1", buyer).packetId).isEqualTo(first.packetId)    // the same ask: served again
        for (other in listOf(owner, null)) {
            assertThatThrownBy { issue("k-1", other) }.isInstanceOf(IdempotencyKeyReused::class.java).hasMessageContaining("another debtor")
        }
        assertThat(rows()).hasSize(1)
    }

    @Test
    fun `PM-DEBT-004 a unit whose first owner's title began in its history still issues, naming that owner`() {
        sold(LocalDate.parse("2026-03-01"), emptyList(), listOf(own(owner)))   // no owner before: a first title, not a sale
        posted("2026-06-01", 4_000)
        posted("2026-07-01", 10_000)

        val c = issue("k-1").contents
        assertThat(c.groups.single().debtors).containsExactly(PacketDebtor(owner, "1", "Иван Петров"))
        assertThat(c.claimMinor).isEqualTo(14_000L)
    }

    @Test
    fun `PM-DEBT-004 a packet is refused with no owner to name or nothing past due to claim`() {
        posted("2026-09-01", 5_000)               // not yet due
        assertThatThrownBy { issue("k-1") }.isInstanceOf(PacketRefused::class.java).hasMessageContaining("owes nothing")
        posted("2026-07-01", 10_000)
        whenever(holdings.inForce(entranceId, LocalDate.parse("2026-09-10"), TitleRole.OWN)).thenReturn(HeldOn(emptyList(), emptyList()))
        assertThatThrownBy { issue("k-2") }.isInstanceOf(PacketRefused::class.java).hasMessageContaining("no owner")
        assertThat(rows()).isEmpty()
    }

    @Test
    fun `PM-DEBT-003 the manager and the board issue it, the controller reads it, an owner does neither`() {
        val held = mutableMapOf<UUID, Set<Held>>()
        val policy = Policy(listOf(RoleSource { who, e, _ -> held[who.party].orEmpty().filter { it.entranceId == e }.toSet() }))
        val access = MoneyAccess(policy, units, clock, mock())
        fun person(role: Role) = Asking(Login("https://id.example.test", "$role"), UUID.randomUUID()).also { held[it.party!!] = setOf(Held(role, entranceId, setOf(unitId))) }

        for (office in listOf(Role.BM, Role.MB)) assertThat(access.claimant(entranceId, person(office))).isEqualTo("PM-SEC-001")
        for (office in listOf(Role.BM, Role.MB, Role.CTL)) assertThat(access.arrearsReader(entranceId, person(office))).isNotBlank()
        assertThatThrownBy { access.claimant(entranceId, person(Role.CTL)) }.isInstanceOf(MoneyWriteForbidden::class.java)
        assertThatThrownBy { access.arrearsReader(entranceId, person(Role.OWN)) }.isInstanceOf(MoneyReadForbidden::class.java)
    }

    // Rule: PM-PMC-017
    @Test
    fun `PM-PMC-017 whoever issued the packet before still issues it`() {
        val held = mutableMapOf<UUID, Set<Held>>()
        val policy = Policy(listOf(RoleSource { who, e, _ -> held[who.party].orEmpty().filter { it.entranceId == e }.toSet() }))
        val access = MoneyAccess(policy, units, clock, mock())
        fun person(vararg roles: Held) = Asking(Login("https://id.example.test", "p"), UUID.randomUUID()).also { held[it.party!!] = roles.toSet() }

        // the manager and the board, as before the split; every other role is refused — what a firm's checklist can give staff is DelegatedPowersTest's
        for (role in Role.entries) {
            val asking = person(Held(role, entranceId, setOf(unitId), Action.entries.mapTo(mutableSetOf()) { it.name }.takeIf { role == Role.PMC_STAFF }.orEmpty() - "ISSUE_ENFORCEMENT_PACKET"))
            if (role == Role.BM || role == Role.MB) assertThat(access.claimant(entranceId, asking)).isEqualTo("PM-SEC-001")
            else assertThatThrownBy { access.claimant(entranceId, asking) }.describedAs("$role")
                .isInstanceOfSatisfying(MoneyWriteForbidden::class.java) { assertThat(it.ruleId).isEqualTo("PM-PMC-017") }
        }
    }
}
