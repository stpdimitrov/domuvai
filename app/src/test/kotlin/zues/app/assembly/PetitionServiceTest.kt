package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.registry.HeldOn
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.Resident
import zues.app.registry.TitleRole
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.constantOn
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.HexFormat
import java.util.Optional
import java.util.UUID

/**
 * The owners' petition with the repositories mocked and the registry's port faked: the "tables" are lists,
 * and the book is whatever the test says is held on a day.
 */
class PetitionServiceTest {

    private val now = Instant.parse("2026-10-09T21:30:00Z")                  // 00:30 on 10 October in Sofia
    private val today = LocalDate.parse("2026-10-10")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val entranceId = UUID.randomUUID()

    /** The book as the port answers it: titles with the day they begin and, for a sale, the day they end. */
    private data class Titled(val party: UUID, val unit: UUID, val role: TitleRole, val parts: String, val share: String, val from: LocalDate, val to: LocalDate?, val derived: Boolean)
    private val book = mutableListOf<Titled>()
    private val overHeld = mutableSetOf<UUID>()
    private val holdings = object : Holdings {
        override fun inForce(entranceId: UUID, on: LocalDate, role: TitleRole): HeldOn {
            val held = book.filter { it.role == role && it.from <= on && (it.to == null || on < it.to) }
                .map { Holding(it.party, it.unit, role.name, it.share, it.parts, (BigDecimal(it.parts) * BigDecimal(it.share)).stripTrailingZeros().toPlainString(), if (it.derived) "DERIVED" else "DECLARED") }
            return HeldOn(held, if (role == TitleRole.OWN) overHeld.toList() else emptyList())
        }
        override fun residents(entranceId: UUID, on: LocalDate): List<Resident> = emptyList()
    }

    private val petitionsStored = mutableListOf<Petition>()
    private val signed = mutableListOf<PetitionSignature>()
    private val convened = mutableListOf<Assembly>()
    private val unlocks = mutableListOf<PetitionUnlock>()
    private val aggregates: JdbcAggregateTemplate = mock {
        on { insert(any<Any>()) } doAnswer {
            when (val row = it.arguments[0]) {
                is Petition -> petitionsStored += row
                is PetitionSignature -> signed += row
                is Assembly -> convened += row
                is PetitionUnlock -> unlocks += row
            }
            it.arguments[0]
        }
    }
    private val petitions: PetitionRepository = mock {
        on { lock(any(), any()) } doAnswer { call -> petitionsStored.firstOrNull { it.id == call.arguments[0] && it.entranceId == call.arguments[1] } }
        on { findById(any<UUID>()) } doAnswer { call -> Optional.ofNullable(petitionsStored.firstOrNull { it.id == call.arguments[0] }) }
    }
    private val signatures: PetitionSignatureRepository = mock {
        on { findByPetitionIdOrderBySignedAt(any()) } doAnswer { call -> signed.filter { it.petitionId == call.arguments[0] } }
    }
    private val assemblies: AssemblyRepository = mock {
        on { findByPetitionId(any()) } doAnswer { call -> convened.firstOrNull { it.petitionId == call.arguments[0] } }
    }
    private val convening = AssemblyService(aggregates, assemblies, mock(), LawMajorities(), clock, { "GA" }, RowsOnAggregates(aggregates))
    private val template: AgendaTemplate = mock()
    private val service = PetitionService(aggregates, petitions, signatures, assemblies, convening, holdings, clock, template)

    private fun owner(parts: String, role: TitleRole = TitleRole.OWN, unit: UUID = UUID.randomUUID(), from: String = "2026-01-01",
                      to: String? = null, derived: Boolean = false, share: String = "1"): UUID =
        UUID.randomUUID().also { book += Titled(it, unit, role, parts, share, LocalDate.parse(from), to?.let(LocalDate::parse), derived) }

    private fun unitOf(party: UUID) = book.first { it.party == party }.unit

    private fun meeting(demandUnmet: String = "Искането е връчено на управителя на 1 септември; събрание не е свикано.", served: String? = "2026-09-01") =
        ConveneOnPetition(Instant.parse("2026-11-20T16:00:00Z"), "фоайето на вх. А", "IN_PERSON", demandUnmet, demandServedOn = served?.let(LocalDate::parse))

    private fun actor(party: UUID) = Actor(party, "https://id.example.test/realms/domuvai", "login-$party")

    private val threshold = constantOn("GA_PETITION_MIN_PCT", "2026-10-10")

    @Test
    fun `PM-GA-003 signatures accumulate until the threshold, then self-convening unlocks`() {
        assertThat(threshold.verified).isFalse()                                     // TODO(legal): PM-GA-003
        assertThat(threshold.value).isEqualTo("20")
        val (a, b, c) = listOf(owner("8.5"), owner("7.25"), owner("4.25"))           // 8.5 → 15.75 → 20 exactly
        owner("80")                                                                  // the rest of the entrance, not signing

        val petition = service.open(entranceId, actor(a), "  Ремонт на покрива  ")
        assertThat(petition.subject).isEqualTo("Ремонт на покрива")
        fun weight() = service.read(entranceId, petition.id).weight
        assertThat(weight().heldPct).isEqualByComparingTo("8.5")                     // who opens it signs it
        assertThat(weight().unlocked).isFalse()
        assertThatThrownBy { service.convene(entranceId, petition.id, actor(a), meeting()) }
            .isInstanceOf(PetitionLocked::class.java).hasMessageContaining("8.5%").hasMessageContaining("20%").hasMessageContaining("чл. 12 ЗУЕС")

        service.sign(entranceId, petition.id, actor(b))
        assertThat(weight().heldPct).isEqualByComparingTo("15.75")
        assertThat(weight().unlocked).isFalse()                                      // 15.75 is not 20

        service.sign(entranceId, petition.id, actor(c))
        val reached = weight()
        assertThat(reached.heldPct).isEqualByComparingTo("20")
        assertThat(reached.thresholdPct).isEqualByComparingTo(threshold.value)
        assertThat(reached.on).isEqualTo(today)                                      // a Sofia day: still the 9th in UTC
        assertThat(reached.unlocked).isTrue()                                        // "at least": exactly the threshold unlocks
        assertThat(service.read(entranceId, petition.id).signatories).containsExactly(a, b, c)

        val (assembly, unlock) = service.convene(entranceId, petition.id, actor(b), meeting())
        assertThat(assembly.status).isEqualTo("DRAFT")
        assertThat(assembly.convenedAs).isEqualTo("OWNERS")
        assertThat(assembly.convenedBy).isEqualTo(b)
        assertThat(assembly.petitionId).isEqualTo(petition.id)
        assertThat(unlock.petitionId).isEqualTo(petition.id)
        assertThat(unlock.convenedBy).isEqualTo(b)
        assertThat(unlock.loginSubject).isEqualTo("login-$b")
        assertThat(assembly.convenedLoginSubject).isEqualTo("login-$b")                         // the sign-in that convened, on the record
        assertThat(signed.map { it.partyId to it.loginSubject }).containsExactly(a to "login-$a", b to "login-$b", c to "login-$c")
        assertThat(unlock.demandUnmetNote).startsWith("Искането е връчено")
        assertThat(unlock.demandServedOn).isEqualTo(LocalDate.parse("2026-09-01"))
        assertThat(unlock.heldPct).isEqualByComparingTo("20")
        assertThat(unlock.thresholdPct).isEqualByComparingTo("20")
        assertThat(unlock.weighedOn).isEqualTo(today)
        assertThat(listOf(unlock.lawVersion, unlock.engineVersion)).containsExactly(CATALOGUE_VERSION, ENGINE_VERSION)
        assertThat(unlock.thresholdConstant).isEqualTo("GA_PETITION_MIN_PCT@${threshold.inForceFrom}")
        assertThat(unlock.thresholdVerified).isFalse()                               // convened on a number counsel had not confirmed
        assertThat(service.read(entranceId, petition.id).assemblyId).isEqualTo(assembly.id)
    }

    @Test
    fun `PM-GA-003 a petition unlocks one assembly, convened by a signatory who says the demand was not met`() {
        val (a, b) = listOf(owner("15"), owner("10"))
        val outsider = owner("30")
        val petition = service.open(entranceId, actor(a), "Ремонт на покрива").also { service.sign(entranceId, it.id, actor(b)) }

        assertThatThrownBy { service.convene(entranceId, petition.id, actor(outsider), meeting()) }           // owns more than both, signed nothing
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("signatories")
        for (blank in listOf("", "   ")) {
            assertThatThrownBy { service.convene(entranceId, petition.id, actor(a), meeting(demandUnmet = blank)) }
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("not met")
        }
        assertThat(convened).isEmpty()
        assertThat(unlocks).isEmpty()

        service.convene(entranceId, petition.id, actor(a), meeting())
        assertThatThrownBy { service.convene(entranceId, petition.id, actor(b), meeting()) }.isInstanceOf(IllegalStateException::class.java)   // once
        assertThatThrownBy { service.sign(entranceId, petition.id, actor(outsider)) }.isInstanceOf(IllegalStateException::class.java)        // and it is closed
        assertThat(convened).hasSize(1)
    }

    @Test
    fun `PM-GA-003 the petitioners convene only after the board's 10 days from the demand's service have run`() {
        val term = constantOn("GA_PETITION_CONVENE_DAYS", "2026-09-30")
        assertThat(term.verified).isFalse()                                          // TODO(legal): PM-GA-003 — a recommended answer
        assertThat(term.value).isEqualTo("10")
        val (a, b) = listOf(owner("15"), owner("10"))
        val petition = service.open(entranceId, actor(a), "Ремонт на покрива").also { service.sign(entranceId, it.id, actor(b)) }

        assertThatThrownBy { service.convene(entranceId, petition.id, actor(a), meeting(served = null)) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("the day the demand reached it")
        assertThatThrownBy { service.convene(entranceId, petition.id, actor(a), meeting(served = "2026-10-11")) }   // tomorrow in Sofia
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("up to today")
        // served on 30 September: the 10 days end on Saturday 10 October, today, rolled to Monday the 12th (PM-SYS-005) — the board may still convene
        assertThatThrownBy { service.convene(entranceId, petition.id, actor(a), meeting(served = "2026-09-30")) }
            .isInstanceOf(PetitionLocked::class.java).hasMessageContaining("until 2026-10-12").hasMessageContaining("чл. 12 ал. 3 и 4 ЗУЕС")
        assertThat(unlocks).isEmpty()
        // served on 29 September: the 10 days ended on Friday the 9th — today, the day after, the petitioners convene
        val (_, unlock) = service.convene(entranceId, petition.id, actor(a), meeting(served = "2026-09-29"))
        assertThat(unlock.demandServedOn).isEqualTo(LocalDate.parse("2026-09-29"))
    }

    @Test
    fun `PM-GA-003 only an owner in the entrance signs, once - a holder of use, a stranger and a second signature are refused`() {
        val a = owner("25")
        val holderOfUse = owner("25", role = TitleRole.USR)
        val petition = service.open(entranceId, actor(a), "Ремонт на покрива")
        assertThatThrownBy { service.sign(entranceId, petition.id, actor(holderOfUse)) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-003")
        assertThatThrownBy { service.sign(entranceId, petition.id, actor(UUID.randomUUID())) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.sign(entranceId, petition.id, actor(a)) }.isInstanceOf(IllegalStateException::class.java)
        assertThatThrownBy { service.open(entranceId, actor(holderOfUse), "Друго") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.open(entranceId, actor(a), "  ") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(signed.map { it.partyId }).containsExactly(a)
        assertThat(service.read(entranceId, petition.id).weight.heldPct).isEqualByComparingTo("25")   // refused signatures weigh nothing
    }

    @Test
    fun `PM-GA-003 the weight is what the signatories own on the day it is weighed - a signatory who sold no longer counts`() {
        val staying = owner("12")
        val selling = owner("10", to = "2026-10-10")                                 // sells on the 10th: an owner on the 9th, not on the 10th
        val signedOnThe9th = PetitionService(
            aggregates, petitions, signatures, assemblies, convening, holdings, Clock.fixed(Instant.parse("2026-10-09T09:00:00Z"), ZoneOffset.UTC), template,
        )
        val petition = signedOnThe9th.open(entranceId, actor(staying), "Ремонт на покрива")
        signedOnThe9th.sign(entranceId, petition.id, actor(selling))
        assertThat(signedOnThe9th.read(entranceId, petition.id).weight.unlocked).isTrue()             // 22% on the 9th

        val weight = service.read(entranceId, petition.id).weight                    // read on the 10th
        assertThat(weight.heldPct).isEqualByComparingTo("12")
        assertThat(weight.unlocked).isFalse()
        assertThatThrownBy { service.convene(entranceId, petition.id, actor(staying), meeting()) }.isInstanceOf(PetitionLocked::class.java)
    }

    @Test
    fun `PM-GA-003 a signatory who has sold does not convene, even when the others still hold enough`() {
        val (a, b) = listOf(owner("15"), owner("10"))
        val sold = owner("5", to = "2026-10-10")
        val onThe9th = PetitionService(aggregates, petitions, signatures, assemblies, convening, holdings, Clock.fixed(Instant.parse("2026-10-09T09:00:00Z"), ZoneOffset.UTC), template)
        val petition = onThe9th.open(entranceId, actor(sold), "Ремонт на покрива")
        onThe9th.sign(entranceId, petition.id, actor(a))
        onThe9th.sign(entranceId, petition.id, actor(b))

        assertThat(service.read(entranceId, petition.id).weight.unlocked).isTrue()   // 25% without the seller
        assertThatThrownBy { service.convene(entranceId, petition.id, actor(sold), meeting()) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no longer owns")
        assertThat(service.convene(entranceId, petition.id, actor(a), meeting()).first.convenedBy).isEqualTo(a)
        verify(template).apply(org.mockito.kotlin.any())                             // PM-GOV-007: the owners' assembly gets the template too
    }

    @Test
    fun `PM-GA-003 a co-owner signs for their share of the unit - not for the unit, and not for the co-owner who did not sign`() {
        val unit = UUID.randomUUID()
        val (half, otherHalf) = listOf(owner("12.5", unit = unit, share = "0.5"), owner("12.5", unit = unit, share = "0.5"))
        val whole = owner("14")
        val petition = service.open(entranceId, actor(half), "Ремонт на покрива")
        fun weight() = service.read(entranceId, petition.id).weight
        assertThat(weight().heldPct).isEqualByComparingTo("6.25")                    // half of 12.5, never 12.5
        service.sign(entranceId, petition.id, actor(whole))
        assertThat(weight().heldPct).isEqualByComparingTo("20.25")
        assertThat(weight().unlocked).isTrue()
        service.sign(entranceId, petition.id, actor(otherHalf))
        assertThat(weight().heldPct).isEqualByComparingTo("26.5")                    // the two halves together are the unit, once
    }

    @Test
    fun `PM-GA-003 a unit all of whose owners signed counts whole, its thirds rounded - and the unlock's basis says so`() {
        val unit = UUID.randomUUID()
        val thirds = List(3) { owner("12.0000", share = "0.333333", unit = unit) }   // 11.999988 as stored: short of 12 by rounding alone
        val plain = owner("8")
        val petition = service.open(entranceId, actor(plain), "Ремонт на покрива")
        thirds.take(2).forEach { service.sign(entranceId, petition.id, actor(it)) }
        fun weight() = service.read(entranceId, petition.id).weight
        assertThat(weight().heldPct).isEqualByComparingTo("15.999992")               // the third owner has not signed: as stored
        assertThat(weight().basis.lines().drop(1)).hasSize(3).noneMatch { it.endsWith("whole") }

        service.sign(entranceId, petition.id, actor(thirds[2]))
        assertThat(weight().heldPct).isEqualByComparingTo("20")
        val unlock = service.convene(entranceId, petition.id, actor(thirds[2]), meeting()).second
        assertThat(unlock.heldPct).isEqualByComparingTo("20")
        assertThat(unlock.basis.lines()).containsExactly(
            "petition on 2026-10-10 against GA_PETITION_MIN_PCT@${threshold.inForceFrom} ${threshold.value}: 20",
            *(thirds.map { "$it $unit 3.999996 of 12.0000 whole" } + "$plain ${unitOf(plain)} 8 of 8").sorted().toTypedArray(),
        )
        assertThat(unlock.basisHash).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(unlock.basis.toByteArray())))
    }

    @Test
    fun `PM-GA-003 a co-owner in force that day who did not sign is never rounded in, and one whose title has ended is not waited for`() {
        val unit = UUID.randomUUID()
        val thirds = List(3) { owner("20", share = "0.333333", unit = unit) }        // 19.99998 as stored
        owner("20", share = "0.000001", unit = unit, to = "2026-10-10")              // an owner until the 10th: not one of them that day
        val petition = service.open(entranceId, actor(thirds[0]), "Ремонт на покрива")
        thirds.drop(1).forEach { service.sign(entranceId, petition.id, actor(it)) }
        assertThat(service.read(entranceId, petition.id).weight.unlocked).isTrue()

        owner("20", share = "0.000001", unit = unit)                                 // a fourth owner that day, not signing
        val weight = service.read(entranceId, petition.id).weight
        assertThat(weight.heldPct).isEqualByComparingTo("19.99998")
        assertThat(weight.unlocked).isFalse()
        assertThatThrownBy { service.convene(entranceId, petition.id, actor(thirds[0]), meeting()) }.isInstanceOf(PetitionLocked::class.java)
    }

    @Test
    fun `PM-GA-003 shares short of the unit by more than their rounding are weighed as stored`() {
        val unit = UUID.randomUUID()
        val (a, b) = listOf(owner("20", share = "0.5", unit = unit), owner("20", share = "0.499998", unit = unit))   // two shares round by 0.000001 at most
        val petition = service.open(entranceId, actor(a), "Ремонт на покрива").also { service.sign(entranceId, it.id, actor(b)) }
        assertThat(service.read(entranceId, petition.id).weight.heldPct).isEqualByComparingTo("19.99996")
        assertThat(service.read(entranceId, petition.id).weight.unlocked).isFalse()
    }

    @Test
    fun `PM-ORG-005 a petition's unit never counts more than its ideal parts, however its signatories' rounded shares add up`() {
        val unit = UUID.randomUUID()
        val sixths = List(6) { owner("19.99998", share = "0.166667", unit = unit) }  // 20.00001999996 as stored: past the threshold by rounding alone
        val petition = service.open(entranceId, actor(sixths[0]), "Ремонт на покрива")
        sixths.drop(1).forEach { service.sign(entranceId, petition.id, actor(it)) }
        val weight = service.read(entranceId, petition.id).weight
        assertThat(weight.cannotWeigh).isEmpty()                                     // an excess of rounding alone is no over-held unit
        assertThat(weight.heldPct).isEqualByComparingTo("19.99998")
        assertThat(weight.unlocked).isFalse()
        assertThat(weight.basis.lines().drop(1)).hasSize(6).noneMatch { it.endsWith("whole") }   // capped, not rounded up
    }

    @Test
    fun `PM-GA-003 a unit with both an owner and a holder of use is not weighed - the petition says why and does not unlock`() {
        val plain = owner("30")
        val shared = owner("25")
        val petition = service.open(entranceId, actor(plain), "Ремонт на покрива")
        service.sign(entranceId, petition.id, actor(shared))
        assertThat(service.read(entranceId, petition.id).weight.heldPct).isEqualByComparingTo("55")
        assertThat(service.read(entranceId, petition.id).weight.unlocked).isTrue()   // owners only: weighed in full

        owner("25", role = TitleRole.USR, unit = unitOf(shared))                     // a right of use over a signatory's unit
        val weight = service.read(entranceId, petition.id).weight
        assertThat(weight.heldPct).isEqualByComparingTo("30")                        // the unit is left out of the figure; past the threshold, and still
        assertThat(weight.unlocked).isFalse()
        assertThat(weight.cannotWeigh).singleElement().asString()
            .contains(unitOf(shared).toString()).contains("holder of a right of use").contains("TODO(legal): PM-GA-003")
        assertThatThrownBy { service.convene(entranceId, petition.id, actor(plain), meeting()) }
            .isInstanceOf(PetitionLocked::class.java).hasMessageContaining("cannot be weighed").hasMessageContaining(unitOf(shared).toString())
        assertThat(convened).isEmpty()
    }

    @Test
    fun `PM-GA-003 a petition in an entrance with such a unit cannot be weighed even when no signatory owns it, until the right of use ends`() {
        val signing = owner("25")
        val other = owner("25")
        owner("25", role = TitleRole.USR, unit = unitOf(other), to = "2026-10-11")   // a right of use that ends tomorrow
        val later = owner("10", role = TitleRole.USR, unit = unitOf(signing), from = "2026-12-01")   // and one that has not begun
        val petition = service.open(entranceId, actor(signing), "Ремонт на покрива")
        val weight = service.read(entranceId, petition.id).weight
        assertThat(weight.heldPct).isEqualByComparingTo("25")                        // the signatory's own unit is plain today
        assertThat(weight.cannotWeigh).singleElement().asString().contains(unitOf(other).toString())
        assertThat(weight.unlocked).isFalse()

        val tomorrow = PetitionService(aggregates, petitions, signatures, assemblies, convening, holdings, Clock.fixed(now.plusSeconds(86_400), ZoneOffset.UTC), template)
        assertThat(tomorrow.read(entranceId, petition.id).weight.cannotWeigh).isEmpty()              // owners only again: weighed in full
        assertThat(tomorrow.read(entranceId, petition.id).weight.unlocked).isTrue()
        assertThat(later).isNotNull()
    }

    @Test
    fun `PM-GA-003 a signatory's unit owned for more than the whole is not weighed, and a derived weight is flagged`() {
        val doubled = owner("30")
        overHeld += unitOf(doubled)
        val petition = service.open(entranceId, actor(doubled), "Ремонт на покрива")
        val weight = service.read(entranceId, petition.id).weight
        assertThat(weight.unlocked).isFalse()
        assertThat(weight.cannotWeigh).singleElement().asString().contains("PM-ORG-005")
        assertThat(weight.derivedParts).isFalse()

        overHeld.clear()
        val fromArea = owner("5", derived = true)
        service.sign(entranceId, petition.id, actor(fromArea))
        val warned = service.read(entranceId, petition.id).weight
        assertThat(warned.unlocked).isTrue()
        assertThat(warned.derivedParts).isTrue()
    }

    @Test
    fun `PM-GA-002 the owners' capacity cannot be claimed through the ordinary convene, and a petition of another entrance is not found`() {
        val a = owner("25")
        assertThatThrownBy { convening.convene(entranceId, Convene(a, "OWNERS", Instant.parse("2026-11-20T16:00:00Z"), "фоайето", "IN_PERSON"), actor(a)) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-002")
        val petition = service.open(entranceId, actor(a), "Ремонт на покрива")
        val elsewhere = UUID.randomUUID()
        assertThatThrownBy { service.read(elsewhere, petition.id) }.isInstanceOf(NoSuchElementException::class.java)
        assertThatThrownBy { service.sign(elsewhere, petition.id, actor(a)) }.isInstanceOf(NoSuchElementException::class.java)
        assertThatThrownBy { service.convene(elsewhere, petition.id, actor(a), meeting()) }.isInstanceOf(NoSuchElementException::class.java)
    }
}
