package zues.app.registry

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * One access to the book (Rule: PM-BOOK-007): who, why, when — and, for a read, the date the book was read as of —
 * with how it was decided: served or refused, and by which rule (Rule: PM-BOOK-006). The actor is the party the
 * sign-in's login is tied to, the login kept beside it; a refusal may have no party. Insert-only.
 */
@Table("book_access")
data class BookAccessRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val actor: UUID?,
    val purpose: String,
    val kind: String,                       // BookAccessKind
    val bookDate: LocalDate?,
    val at: Instant,
    val outcome: String = BookAccessOutcome.SERVED.name,
    val ruleId: String? = null,
    val loginIssuer: String? = null,
    val loginSubject: String? = null,
)

enum class BookAccessOutcome {
    SERVED,
    REFUSED,
    /** a names list given with sign-in switched off: to nobody, and entered so */
    OPEN,
}

enum class BookAccessKind {
    /** the Book of the Condominium was read */
    BOOK_READ,
    /** this log was exported */
    LOG_EXPORT,
    /** the owners and users of the entrance's units were listed, by name */
    OWNERS_LIST,
    /** those past the deadline to declare for the book were listed, by name */
    OVERDUE_LIST,
    /** what is past its retention window was anonymised */
    RETENTION,
    /** the names beside parties' ids in another module's read — the mandates, the register — were given */
    PARTY_NAMES,
    /** what the book declares of each unit's persons was read, beside what a period billed */
    HEADCOUNT_READ,
    /** who lives with a principal was tested, for a proxy called a member of their household; REFUSED where the one registering it is told nothing */
    HOUSEHOLD_CHECK,
    /** the book's extract was disclosed to the Ministry of Interior, on a recorded lawful request (Rule: PM-SEC-003) */
    DISCLOSURE,
    /** the declarations filed for the book, and where each stands, were listed (Rule: PM-BOOK-009) */
    DECLARATIONS_LIST,
}

/** Reads only: an entry is written once, through the aggregate template, and never saved over or deleted. */
interface BookAccessRepository : Repository<BookAccessRow, UUID> {
    fun findByEntranceIdOrderByAtAscIdAsc(entranceId: UUID): List<BookAccessRow>
}

/** A read off the record by someone who may read — no purpose, or one too long to be a purpose: a 400, no entry and no book. */
class BookAccessRefused(message: String) : RuntimeException(message)

/** What a reader gets: the thing asked for, or the rule that refuses them. A refusal is an answer, not a failure — its entry is kept. */
sealed interface BookAnswer<out T> {
    data class Served<T>(val value: T) : BookAnswer<T>
    data class Refused(val ruleId: String) : BookAnswer<Nothing>
}

/** A purpose is a line, not a document: the table refuses a longer one too. */
const val PURPOSE_MAX = 500

/** What the entry of a refusal says where the refused reader gave no purpose: the table keeps no blank one. */
const val NO_PURPOSE_GIVEN = "—"

/** An entry as exported: the actor by name beside the id, so the log reads without a second lookup. */
data class BookAccessView(
    val id: UUID,
    val actor: UUID?,
    val actorName: String?,
    val purpose: String,
    val kind: String,
    val bookDate: LocalDate?,
    val at: Instant,
    val outcome: String,
    val ruleId: String?,
    val loginIssuer: String?,
    val loginSubject: String?,
)

/**
 * The book, read by those the policy allows and on the record (Rule: PM-BOOK-006, PM-BOOK-007). Who is asking comes
 * from the sign-in, never from the caller; whether they may is the policy's to say, as at today in Sofia — the day of
 * the access, not the date the book is read as of. Every answer writes its entry in its own transaction: a served
 * read's entry before the book is assembled — no entry, no book — and a refusal's entry instead of the book. The log
 * is exported the same way, and logs itself.
 */
@Service
class BookAccessService(
    private val book: BookService,
    private val entrances: EntranceRepository,
    private val parties: PartyRepository,
    private val log: BookAccessRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val policy: Policy,
    private val clock: Clock,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
    private val actorNames: ActorNames? = null,
) {
    /**
     * Whether the api was told, in so many words, to run with sign-in switched off (`DOMUVAI_AUTH=off`) — the one way
     * it starts without an issuer, and it does not start told so beside one (ADR-011). Anything else, a setting that
     * is missing or misspelt included, is not open.
     */
    private val open = mode.trim().equals("off", ignoreCase = true)

    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    @Transactional
    fun read(entranceId: UUID, on: LocalDate, who: Asking, purpose: String): BookAnswer<CondominiumBook> =
        decided(entranceId, who, purpose, BookAccessKind.BOOK_READ, on, Action.READ_BOOK) { book.forEntrance(entranceId, on) }

    /** Rule: PM-BOOK-007 — the entrance's entries, oldest first, this export's own among them. Read by whoever may read the book (Rule: PM-BOOK-006). */
    @Transactional
    fun export(entranceId: UUID, who: Asking, purpose: String): BookAnswer<List<BookAccessView>> =
        decided(entranceId, who, purpose, BookAccessKind.LOG_EXPORT, null, Action.READ_BOOK) {
            val rows = log.findByEntranceIdOrderByAtAscIdAsc(entranceId)
            val actors = rows.mapNotNullTo(mutableSetOf()) { it.actor }
            val names = actorNames?.of(actors) ?: parties.findAllById(actors).associate { it.id to it.fullName }   // the latter: a unit test's
            rows.map { BookAccessView(it.id, it.actor, names[it.actor], it.purpose, it.kind, it.bookDate, it.at, it.outcome, it.ruleId, it.loginIssuer, it.loginSubject) }
        }

    /**
     * What a console screen is given from the book, or does to it — a names list, the declared counts, the retention
     * pass (Rule: PM-BOOK-006, PM-BOOK-007, PM-BOOK-010): decided and entered as a read of the book is, under the standing
     * [purpose] of the list itself, since a screen states none. With sign-in switched off nobody is asking and nothing
     * can be decided: a names list or the counts are still given, as everything else is in that mode, and entered as given to nobody.
     * The retention pass is not: what cannot be undone never runs with nobody accountable — it is refused like any
     * other caller the policy does not allow. The book itself and its log are never served that way either.
     */
    @Transactional
    internal fun <T> standing(
        entranceId: UUID, who: Asking, kind: BookAccessKind, action: Action, on: LocalDate, purpose: String,
        resource: Resource = Resource.OfEntrance(entranceId), serve: () -> T,
    ): BookAnswer<T> {
        require(kind in STANDING) { "$kind is not read under a standing purpose: the book and its log are read by somebody who says why" }
        require(resource.entranceId == entranceId) { "a standing read is decided of the entrance it is entered under" }
        if (!unasked(kind, who)) return decided(entranceId, who, purpose, kind, on, action, resource = resource, serve = serve)
        if (entrances.existsById(entranceId)) {
            aggregates.insert(
                BookAccessRow(UUID.randomUUID(), entranceId, null, purpose, kind.name, on, clock.instant().truncatedTo(ChronoUnit.MICROS), BookAccessOutcome.OPEN.name, action.governedBy),
            )
        }
        return BookAnswer.Served(serve())
    }

    /**
     * A standing read with nothing to give (Rule: PM-BOOK-006, PM-BOOK-007): the reader is answered as ever, so one the
     * policy refuses is entered as of today and learns nothing of why there was nothing. One it allows is given [nothing]
     * and enters nothing, since nothing of the book was given.
     */
    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    @Transactional
    internal fun <T> unserved(entranceId: UUID, who: Asking, kind: BookAccessKind, action: Action, purpose: String, nothing: T): BookAnswer<T> {
        require(kind in STANDING) { "$kind is not read under a standing purpose: the book and its log are read by somebody who says why" }
        if (unasked(kind, who)) return BookAnswer.Served(nothing)
        return decided(entranceId, who, purpose, kind, LocalDate.parse(toSofiaDate(clock.instant())), action, entersServed = false) { nothing }
    }

    /**
     * The names beside parties' ids that another module's read serves (#249 N1): decided as a read of the book is, as
     * at today in Sofia, and entered when given — under the caller's standing [purpose], of today. Withheld is null and
     * enters nothing, since nothing of the book was given: the policy does not allow it, or allows a login tied to no
     * party, or the entrance is not registered. With sign-in switched off nobody is asking: the names are given, as the
     * names lists are, and entered as given to nobody. The name only, never an identity number (Rule: PM-BOOK-011).
     */
    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    // Rule: PM-BOOK-011
    @Transactional
    internal fun names(entranceId: UUID, who: Asking, ids: Collection<UUID>, purpose: String): Map<UUID, String>? {
        require(purpose.isNotBlank() && purpose.length <= PURPOSE_MAX) { "names are given under a standing purpose of at most $PURPOSE_MAX characters (PM-BOOK-007)" }
        val now = clock.instant()
        val today = LocalDate.parse(toSofiaDate(now))
        val outcome = if (open && who.login == null && who.party == null) {
            BookAccessOutcome.OPEN
        } else {
            val decision = policy.decide(who, Action.READ_BOOK, Resource.OfEntrance(entranceId), today)
            if (!decision.allowed || who.party == null) return null
            BookAccessOutcome.SERVED
        }
        if (!entrances.existsById(entranceId)) return null
        aggregates.insert(
            BookAccessRow(
                UUID.randomUUID(), entranceId, who.party, purpose, BookAccessKind.PARTY_NAMES.name, today, now.truncatedTo(ChronoUnit.MICROS),
                outcome.name, Action.READ_BOOK.governedBy, who.login?.issuer, who.login?.subject,
            ),
        )
        // an office-holder is often a party of another entrance's book — a manager, a firm's officer (RLS-02)
        return actorNames?.of(ids.toSet()) ?: parties.findAllById(ids.toSet()).associate { it.id to it.fullName }   // the latter: a unit test's
    }

    /**
     * The system testing an appointment against the book, for whoever registers it (Rule: PM-BOOK-006, PM-BOOK-007,
     * PM-SEC-004). Nothing gates the test. What this settles is what the one asking may be told: all of it if they are
     * the [principal] or the policy lets them read the book, and if not, nothing. Entered before who lives where is read,
     * as SERVED or REFUSED, whatever the book goes on to say. In a transaction of its own: the refusal that may follow
     * rolls the registration back, and its entry stays.
     */
    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    // Rule: PM-SEC-004
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    internal fun tested(entranceId: UUID, who: Asking, principal: UUID, on: LocalDate, purpose: String): Boolean {
        val now = clock.instant()
        val decision = policy.decide(who, Action.READ_BOOK, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(now)))
        val told = who.party != null && (who.party == principal || decision.allowed)
        aggregates.insert(
            BookAccessRow(
                UUID.randomUUID(), entranceId, who.party, purpose, BookAccessKind.HOUSEHOLD_CHECK.name, on, now.truncatedTo(ChronoUnit.MICROS),
                (if (told) BookAccessOutcome.SERVED else BookAccessOutcome.REFUSED).name, decision.ruleId, who.login?.issuer, who.login?.subject,
            ),
        )
        return told
    }

    /**
     * The decision first, then its entry, then — only if allowed — what was asked for. A reader the policy refuses
     * learns nothing else: not whether the entrance is registered, nor what was wrong with the request. The refusal is
     * entered wherever there is an entrance to enter it under. [check] is what else an allowed request must satisfy
     * before anything is entered: it throws, and nothing is. [resource] is what the policy decides of — the entrance,
     * or one of its units as the registry records it.
     */
    internal fun <T> decided(
        entranceId: UUID, who: Asking, purpose: String, kind: BookAccessKind, bookDate: LocalDate?, action: Action, entersServed: Boolean = true,
        check: () -> Unit = {}, resource: Resource = Resource.OfEntrance(entranceId), serve: () -> T,
    ): BookAnswer<T> {
        val now = clock.instant()
        val decision = policy.decide(who, action, resource, LocalDate.parse(toSofiaDate(now)))
        // A served read is a party's: an allowance to a login tied to no party would have nobody to put on the record.
        val served = decision.allowed && who.party != null
        val registered = entrances.existsById(entranceId)
        val why = purpose.trim()
        if (served) {
            if (!registered) throw NoSuchElementException("no entrance $entranceId")
            check()
            if (why.isEmpty()) throw BookAccessRefused("a purpose is required to read the book (PM-BOOK-007)")
            if (why.length > PURPOSE_MAX) throw BookAccessRefused("a purpose is at most $PURPOSE_MAX characters (PM-BOOK-007)")
        }
        if (registered && (entersServed || !served)) {
            aggregates.insert(
                BookAccessRow(
                    UUID.randomUUID(), entranceId, who.party, why.take(PURPOSE_MAX).ifEmpty { NO_PURPOSE_GIVEN }, kind.name, bookDate, now.truncatedTo(ChronoUnit.MICROS),
                    (if (served) BookAccessOutcome.SERVED else BookAccessOutcome.REFUSED).name, decision.ruleId, who.login?.issuer, who.login?.subject,
                ),
            )
        }
        return if (served) BookAnswer.Served(serve()) else BookAnswer.Refused(decision.ruleId)
    }

    /** Nobody asking, of something given with sign-in switched off: given to nobody, undecided. */
    private fun unasked(kind: BookAccessKind, who: Asking) = open && kind in LISTS && who.login == null && who.party == null

    private companion object {
        /** What is given with sign-in switched off: the two names lists and the declared counts, and nothing else. */
        val LISTS = setOf(BookAccessKind.OWNERS_LIST, BookAccessKind.OVERDUE_LIST, BookAccessKind.HEADCOUNT_READ)

        /** What is done under a standing purpose — never the book itself, nor its log. */
        val STANDING = LISTS + BookAccessKind.RETENTION + BookAccessKind.DECLARATIONS_LIST
    }
}

/**
 * The names of the people an entrance's own records name: the readers its access log names, for its export
 * (Rule: PM-BOOK-007), and the office-holders its mandates name, for [BookAccessService.names] (Rule: PM-BOOK-006). Such a
 * person is often a party of another entrance's book — a manager, a firm's officer — whose row the entrance's own scope
 * does not show (RLS-02). So the names are read on a connection of their own, in a named SYSTEM scope, for exactly the
 * ids the entrance's own rows carry, after the book's policy has allowed the read: never a list of anybody else, and
 * nothing written.
 */
@Component
class ActorNames(private val parties: PartyRepository, transactions: PlatformTransactionManager) {
    private val apart = TransactionTemplate(transactions).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        isReadOnly = true
    }

    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    // Rule: PM-PMC-007
    fun of(actors: Set<UUID>): Map<UUID, String> =
        if (actors.isEmpty()) emptyMap()
        else EntranceScope.within(EntranceScope.System("the names of the people an entrance's own records name")) {
            apart.execute { parties.findAllById(actors).associate { it.id to it.fullName } }.orEmpty()
        }
}
