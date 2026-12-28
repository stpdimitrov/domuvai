package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.PartyNames
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.registry.HeldOn
import zues.app.registry.Holdings
import zues.app.registry.TitleRole
import zues.kernel.CivilDate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The six things the minutes must record (Rule: PM-GA-021). */
enum class MinutesPart { DATE, PLACE, AGENDA, ATTENDANCE, VOTES, DECISIONS }

/** A line of the sitting's register and the ideal parts it brought: none where they cannot be weighed; zero for a line that brings nobody. */
data class MinutesAttendance(val present: Present, val idealParts: BigDecimal?)

/** An item of the agenda and the decision stored when it was closed at the sitting — none while it is not closed. */
data class MinutesItem(val item: AgendaItem, val decision: Decision?)

/** What the minutes of a sitting record; [representedPct] is the sitting's own weighing, as stored. */
data class MinutesContent(
    val sessionNo: Int,
    val date: CivilDate,
    val place: String,
    val representedPct: BigDecimal?,
    val attendance: List<MinutesAttendance>,
    val agenda: List<MinutesItem>,
    /** The body whose protocol these minutes are (PM-GOV-014): the assembly's, so one protocol never holds two bodies' decisions. */
    val decidingBody: String = DecidingBody.GENERAL_ASSEMBLY.name,
    /** The date and hour the assembly was convened for, as its notice states them (PM-GA-026): none where not gathered. */
    val scheduledAt: Instant? = null,
    /** No record says where the paper original is kept (PM-GA-022): flagged on read, not one of the six the minutes record. */
    val archiveMissing: Boolean = false,
) {
    /**
     * Which of the six are not there: the attendance without every line's ideal parts and the represented share, the votes
     * and the decisions without every item's. Whatever draws the minutes up refuses them on this same answer.
     */
    // Rule: PM-GA-021
    val missing: List<MinutesPart>
        get() {
            val undecided = agenda.isEmpty() || agenda.any { it.decision == null }              // a decision is stored with its tally, or not at all
            return MinutesPart.entries.filter {
                when (it) {
                    MinutesPart.DATE -> date.isBlank()
                    MinutesPart.PLACE -> place.isBlank()
                    MinutesPart.AGENDA -> agenda.isEmpty() || agenda.any { line -> line.item.words.isBlank() }
                    MinutesPart.ATTENDANCE -> representedPct == null || attendance.isEmpty() || attendance.any { line -> line.idealParts == null }
                    MinutesPart.VOTES, MinutesPart.DECISIONS -> undecided
                }
            }
        }
    val complete: Boolean get() = missing.isEmpty()
}

/**
 * The ideal parts each line of [register] brought, by title share in the book of the sitting's day ([owned]; [used] is
 * its rights of use), by the quorum's own weighing. An owner brought by two lines counts once, at the first — as the
 * quorum names them. None for a line that counts and brings no owner the book has, or brings a unit the quorum does not
 * weigh: owned for more than the whole of it (PM-ORG-005), or with a holder of a right of use beside its owner.
 */
// Rule: PM-GA-021
// Rule: PM-ORG-005
// TODO(legal): PM-GA-012 — whose ideal parts count for a unit with both an owner and a holder of a right of use
fun broughtParts(register: List<Present>, owned: HeldOn, used: HeldOn): List<MinutesAttendance> {
    val notWeighed = owned.overHeldUnitIds.toSet() + used.holdings.map { it.unitId }
    val byOwner = owned.holdings.groupBy { it.partyId }
    val counted = mutableSetOf<UUID>()
    return register.map { line ->
        val titles = line.represented.filter { counted.add(it) }.flatMap { byOwner[it].orEmpty() }
        val unknown = (line.counted && line.represented.none { it in byOwner }) || titles.any { it.unitId in notWeighed }
        MinutesAttendance(line, if (unknown) null else represented(titles.map(::part), owned.holdings).total)
    }
}

/**
 * One read of an assembly's minutes (Rule: PM-SEC-004), as a read of the votes is entered: who asked — the sign-in's
 * party and login, either may be missing on a refusal — which assembly, when, and how it was decided ([VoteReadOutcome]).
 * Insert-only: the table refuses to change.
 */
@Table("minutes_read")
data class MinutesRead(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val actor: UUID?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val at: Instant,
    val outcome: String,            // VoteReadOutcome
    val ruleId: String?,
)

/**
 * What an assembly's minutes must record, gathered from what is stored and derived when read (ADR-001). Each person's
 * holding is in it, so it is the votes' readers' — the manager, the board, the controller — asked before anything is read.
 * Every answer is entered (Rule: PM-SEC-004): a refusal, kept though the read fails; a served read, in the same
 * transaction as the minutes — no entry, no minutes; with sign-in switched off, as given to nobody. An assembly that is
 * not there, or did not meet, serves nothing and enters nothing.
 */
@Service
class MinutesRecord(
    private val reads: AssemblyReads,
    private val assemblies: AssemblyRepository,
    private val sittings: SittingRepository,
    private val attendance: AttendanceService,
    private val agenda: AgendaItemRepository,
    private val rows: AssemblyRows,
    private val decisions: DecisionRepository,
    private val holdings: Holdings,
    private val archive: ProtocolArchiveRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {
    /** A [NoSuchElementException] while no sitting of the assembly opened: it did not meet, so there are no minutes. */
    // Rule: PM-GA-021
    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    // Rule: PM-SEC-004
    // Rule: PM-GA-022
    @Transactional(noRollbackFor = [ActRefused::class])
    fun read(who: Asking, entranceId: UUID, assemblyId: UUID): MinutesContent {
        val decision = reads.decided(entranceId, who, Action.READ_VOTES)
        if (decision != null && !decision.allowed) {
            entered(entranceId, assemblyId, who, VoteReadOutcome.REFUSED, decision.ruleId)
            throw ActRefused(decision.ruleId)
        }
        val assembly = assemblies.findById(assemblyId).filter { it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no assembly $assemblyId in entrance $entranceId") }
        val sitting = sittings.findByAssemblyIdOrderBySessionNo(assemblyId).firstOrNull { it.quorumMet }
            ?: throw NoSuchElementException("no sitting of assembly $assemblyId opened: there are no minutes")
        entered(entranceId, assemblyId, who, if (decision == null) VoteReadOutcome.OPEN else VoteReadOutcome.SERVED, decision?.ruleId)
        fun held(role: TitleRole) = holdings.inForce(entranceId, sitting.weighedOn, role)
        return MinutesContent(
            sitting.sessionNo, sitting.weighedOn.toString(), assembly.place, sitting.represented,
            broughtParts(attendance.register(entranceId, assemblyId, sitting.sessionNo), held(TitleRole.OWN), held(TitleRole.USR)),
            agenda.findByAssemblyIdOrderByOrdinal(assemblyId).map(rows::opened).map { MinutesItem(it, decisions.findByAgendaItemId(it.id)) },
            assembly.decidingBody,
            assembly.scheduledAt,
            archiveMissing = !archive.existsByAssemblyId(assemblyId),
        )
    }

    // Rule: PM-SEC-004
    private fun entered(entranceId: UUID, assemblyId: UUID, who: Asking, outcome: VoteReadOutcome, ruleId: String?) {
        aggregates.insert(
            MinutesRead(UUID.randomUUID(), entranceId, assemblyId, who.party, who.login?.issuer, who.login?.subject, clock.instant().truncatedTo(ChronoUnit.MICROS), outcome.name, ruleId),
        )
    }
}

/** A line of the register: who was present and how, whom they represented, and the ideal parts they brought — none where they cannot be weighed. */
data class MinutesAttendanceView(
    val attendanceId: UUID,
    val attendeePartyId: UUID,
    val channel: String,
    val counted: Boolean,
    val represents: List<UUID>,
    val idealParts: String?,
)

/** How the sitting voted on an item, on ideal parts, and the represented share it was counted against. */
data class MinutesVotesView(val represented: String, val tallyFor: String, val tallyAgainst: String, val tallyAbstain: String)

/**
 * What the sitting decided on an item: the majority applied, the result line and the outcome, and whether it decided to
 * hold absentee voting on it (PM-GA-017). Where it stands since is the decision's own read.
 */
data class MinutesDecisionView(val id: UUID, val majorityRuleId: String, val result: String, val outcome: String, val absenteeHeld: Boolean)

data class MinutesItemView(val agendaItemId: UUID, val ordinal: Int, val text: String, val votes: MinutesVotesView?, val decision: MinutesDecisionView?)

/** The six the minutes record, which of them are [missing], and whether none is. */
data class MinutesView(
    val assemblyId: UUID,
    val sessionNo: Int,
    val date: String,
    val place: String,
    val representedPct: String?,
    val attendance: List<MinutesAttendanceView>,
    val agenda: List<MinutesItemView>,
    val missing: List<MinutesPart>,
    val complete: Boolean,
    /** The body whose protocol this is, GENERAL_ASSEMBLY or ASSOCIATION (PM-GOV-014). */
    val decidingBody: String,
    /** No record says where the paper original of this protocol is kept (PM-GA-022). */
    val archiveMissing: Boolean,
)

/** What an assembly's minutes must record (PM-GA-021), to the manager, the board and the controller only; anybody else is a 403 naming PM-SEC-002. */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/minutes")
class MinutesController(private val minutes: MinutesRecord, private val who: WhoAsks, private val names: PartyNames) {

    // Rule: PM-GA-021
    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    // Rule: PM-GOV-014
    // Rule: PM-GA-017
    @GetMapping
    fun read(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, signedIn: JwtAuthenticationToken?): MinutesView =
        minutes.read(who.of(signedIn), entranceId, assemblyId).let { m ->
            MinutesView(assemblyId, m.sessionNo, m.date, m.place, m.representedPct?.percent(), m.attendance.map(::view), m.agenda.map(::view), m.missing, m.complete, m.decidingBody, m.archiveMissing)
        }

    /**
     * The notice, attendance sheet, ballots, protocol and decision extracts, all rendered from the one dataset the minutes
     * are read from (PM-GA-026) — read and entered as the minutes are, by the same readers. Nothing is accepted to write them.
     * They name people, not ids: the names are the book's, asked of it once and entered in its access log (PM-BOOK-007).
     */
    // Rule: PM-GA-026
    // Rule: PM-SEC-002
    // Rule: PM-SEC-004
    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    @GetMapping("/documents")
    fun documents(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, signedIn: JwtAuthenticationToken?): AssemblyDocuments {
        val asking = who.of(signedIn)
        val m = minutes.read(asking, entranceId, assemblyId)
        val named = names.beside(entranceId, asking, namedOnPapers(m), NamedRead.PAPERS)
        return renderDocuments(checkNotNull(m.scheduledAt) { "the assembly's date is gathered" }, m, named)
    }

    private fun view(line: MinutesAttendance) = line.present.let { p ->
        MinutesAttendanceView(p.attendance.id, p.attendance.attendeePartyId, p.attendance.channel, p.counted, p.represented.sortedBy { it.toString() }, line.idealParts?.percent())
    }

    private fun view(line: MinutesItem) = MinutesItemView(
        line.item.id, line.item.ordinal, line.item.words,
        line.decision?.let { MinutesVotesView(it.represented.percent(), it.tallyFor.percent(), it.tallyAgainst.percent(), it.tallyAbstain.percent()) },
        line.decision?.let { MinutesDecisionView(it.id, it.majorityRuleId, resultOf(it), it.outcome, it.absenteeHeld) },
    )

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))
}
