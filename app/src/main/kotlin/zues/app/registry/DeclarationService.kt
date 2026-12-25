package zues.app.registry

import org.springframework.dao.DuplicateKeyException
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.law.constantOn
import zues.law.numberOn
import zues.law.statutoryDeadline
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** A title holder past their declaration deadline — by name only, never an identity number (PM-BOOK-011). */
data class OverdueDeclaration(
    val unitId: UUID,
    val designation: String,
    val partyName: String,
    val titleRole: String,
    val acquiredOn: LocalDate,
    val dueOn: LocalDate,
    /** Rule: PM-BOOK-009 — a declaration of theirs awaits the manager's answer on that date: filed, not yet entered. */
    val pending: Boolean = false,
)

/** A declaration for the book and where it stands (PM-BOOK-009); the decision's who, when and why once it is answered. */
data class DeclarationView(
    val id: UUID,
    val unitId: UUID,
    val partyId: UUID,
    val kind: String,
    val filedOn: LocalDate,
    val templateVersion: String,
    val filedBy: UUID?,
    val state: String,             // DeclarationState
    val decidedOn: LocalDate? = null,
    val decidedBy: UUID? = null,
    val reason: String? = null,
)

/**
 * Declarations for entry in the book (Rule: PM-BOOK-003) and who owes one. Filing records the
 * template version in force that day (Rule: PM-BOOK-004). Overdue is derived on demand from titles
 * and filings, never stored, so it cannot drift from them; compliance raises the manager's task from
 * it through [DeclarationsOwed].
 */
@Service
class DeclarationService(
    private val aggregates: JdbcAggregateTemplate,
    private val declarations: BookDeclarationRepository,
    private val decisions: BookDeclarationDecisionRepository,
    private val units: PropertyUnitRepository,
    private val titles: TitleRepository,
    private val parties: PartyRepository,
    private val clock: Clock,
) : DeclarationsOwed {
    /**
     * Writes the declaration as told — it checks no one. Every caller goes through [DeclarationFiling], which says who the
     * declarant is and whether they may file (PM-BOOK-003, PM-BOOK-005).
     */
    @Transactional
    fun file(entranceId: UUID, unitId: UUID, partyId: UUID, kind: String, filedBy: UUID? = null, awaitsApproval: Boolean = false): BookDeclaration {
        // one answer whether the unit is missing or in another entrance: a manager here learns nothing of other entrances
        val unit = units.findById(unitId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no unit $unitId in entrance $entranceId")
        if (!parties.existsById(partyId)) throw NoSuchElementException("no party $partyId")
        val declared = enumValueOf<DeclarationKind>(kind)                        // unknown kind -> 400
        val filedOn = LocalDate.parse(toSofiaDate(clock.instant()))              // a Sofia calendar day (PM-SYS-004)
        return aggregates.insert(
            BookDeclaration(
                id = UUID.randomUUID(),
                entranceId = entranceId,
                unitId = unitId,
                partyId = partyId,
                kind = declared.name,
                filedOn = filedOn,
                templateVersion = constantOn("BOOK_DECLARATION_TEMPLATE", filedOn.toString()).value,   // PM-BOOK-004
                filedBy = filedBy,
                awaitsApproval = awaitsApproval,
            ),
        )
    }

    /**
     * Answers a declaration awaiting approval, as told — it checks no one; [DeclarationFiling] says who may (PM-BOOK-005).
     * The answer is a row of its own, the filed declaration untouched (Rule: PM-SEC-004); a declaration is answered once,
     * and one entered as filed has nothing to answer (409). A reason is required either way.
     */
    // Rule: PM-BOOK-009
    // Rule: PM-SEC-004
    @Transactional
    fun decide(entranceId: UUID, declarationId: UUID, outcome: String, reason: String, decidedBy: UUID): DeclarationView {
        val filed = declarations.findById(declarationId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no declaration $declarationId in entrance $entranceId")
        val answered = enumValueOf<DeclarationOutcome>(outcome)                    // unknown outcome -> 400
        val why = reason.trim()
        require(why.isNotEmpty() && why.length <= REASON_MAX) { "a reason of at most $REASON_MAX characters is required" }
        check(filed.awaitsApproval) { "declaration $declarationId was entered as filed: there is nothing to approve" }
        check(decisions.findByEntranceId(entranceId).none { it.declarationId == declarationId }) { "declaration $declarationId is already answered" }
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val decision = try {
            aggregates.insert(
                BookDeclarationDecision(UUID.randomUUID(), entranceId, declarationId, answered.name, why, LocalDate.parse(toSofiaDate(now)), now, decidedBy),
            )
        } catch (e: DuplicateKeyException) {
            throw IllegalStateException("declaration $declarationId is already answered", e)
        }
        return view(filed, decision)
    }

    /** An entrance's declarations, or one unit's, each with where it stands now (PM-BOOK-009). */
    // Rule: PM-BOOK-009
    @Transactional(readOnly = true)
    fun declarations(entranceId: UUID, unitId: UUID?): List<DeclarationView> {
        val answer = decisions.findByEntranceId(entranceId).associateBy { it.declarationId }
        return declarations.findByEntranceId(entranceId)
            .filter { unitId == null || it.unitId == unitId }
            .sortedWith(compareBy({ it.filedOn }, { it.id }))
            .map { view(it, answer[it.id]) }
    }

    private fun view(filed: BookDeclaration, decision: BookDeclarationDecision?): DeclarationView = DeclarationView(
        filed.id, filed.unitId, filed.partyId, filed.kind, filed.filedOn, filed.templateVersion, filed.filedBy,
        state(filed, decision, null).name, decision?.decidedOn, decision?.decidedBy, decision?.reason,
    )

    /**
     * Owners and users whose title is in force on [on] and whose declaration deadline has passed
     * with none of theirs filed for that unit between acquiring it and [on] — a filing after [on]
     * does not rewrite what was owed on [on]. The deadline is
     * BOOK_DECLARATION_DAYS after acquisition through the one statutory deadline utility, so it
     * rolls off a weekend or holiday (PM-SYS-005), under the law in force on the acquisition day.
     * A declaration filed late still clears it: it is filed. One awaiting the manager's answer on [on] does not clear it —
     * the holder is listed as pending — and one rejected never does (Rule: PM-BOOK-009); an approval counts from its own
     * day, on the filing's date, and one given after [on] does not rewrite what was owed on [on].
     */
    @Transactional(readOnly = true)
    fun overdue(entranceId: UUID, on: LocalDate): List<OverdueDeclaration> {
        val owing = owing(entranceId, on)
        val designation = units.findByEntranceId(entranceId).associate { it.id to it.designation }
        val name = parties.findAllById(owing.map { it.first.partyId }.distinct()).associate { it.id to it.fullName }
        return owing
            .map { (title, owed) ->
                OverdueDeclaration(
                    title.unitId, designation[title.unitId] ?: "?", name[title.partyId] ?: "?", title.titleRole, title.validFrom, owed.dueOn, owed.pending,
                )
            }
            .sortedWith(compareBy({ it.dueOn }, { it.designation }))
    }

    // Rule: PM-BOOK-003
    @Transactional(readOnly = true)
    override fun owed(entranceId: UUID, on: LocalDate): List<OwedDeclaration> = owing(entranceId, on).map { it.second }

    // Rule: PM-BOOK-003
    // Rule: PM-BOOK-009
    @Transactional(readOnly = true)
    override fun filedSince(entranceId: UUID, unitId: UUID, partyId: UUID, acquiredOn: LocalDate, on: LocalDate): LocalDate? {
        val answer = decisions.findByEntranceId(entranceId).associateBy { it.declarationId }
        return declarations.findByEntranceId(entranceId)
            .filter { it.unitId == unitId && it.partyId == partyId && it.filedOn in acquiredOn..on && state(it, answer[it.id], on) in COUNTS }
            .minOfOrNull { answer[it.id]?.decidedOn ?: it.filedOn }
    }

    /** Each title in force on [on] whose declaration is owed, with what is owed. */
    private fun owing(entranceId: UUID, on: LocalDate): List<Pair<Title, OwedDeclaration>> {
        val answer = decisions.findByEntranceId(entranceId).associateBy { it.declarationId }
        val filed = declarations.findByEntranceId(entranceId).map { it to state(it, answer[it.id], on) }
        fun theirs(title: Title) = filed.filter { (it, _) -> it.unitId == title.unitId && it.partyId == title.partyId && it.filedOn in title.validFrom..on }
        return titles.findByEntranceId(entranceId)
            .filter { it.validFrom <= on && (it.validTo == null || on < it.validTo) }
            .filter { title -> theirs(title).none { (_, state) -> state in COUNTS } }
            .map { title ->
                val pending = theirs(title).any { (_, state) -> state == DeclarationState.PENDING }
                title to OwedDeclaration(title.unitId, title.partyId, title.validFrom, dueOn(title.validFrom), pending)
            }
            .filter { (_, owed) -> on > owed.dueOn }
    }

    /** Where [filed] stands — as of [on] when given: an answer given after it was not yet given then. */
    private fun state(filed: BookDeclaration, decision: BookDeclarationDecision?, on: LocalDate?): DeclarationState = when {
        !filed.awaitsApproval -> DeclarationState.ENTERED
        decision == null || (on != null && decision.decidedOn > on) -> DeclarationState.PENDING
        else -> DeclarationState.valueOf(decision.outcome)
    }

    private fun dueOn(acquired: LocalDate): LocalDate {
        val on = acquired.toString()
        return LocalDate.parse(statutoryDeadline(on, numberOn("BOOK_DECLARATION_DAYS", on).toInt(), on))
    }

    private companion object {
        /** What counts as filed for the deadline (PM-BOOK-003, PM-BOOK-009). */
        val COUNTS = setOf(DeclarationState.ENTERED, DeclarationState.APPROVED)
        const val REASON_MAX = 500
    }
}
