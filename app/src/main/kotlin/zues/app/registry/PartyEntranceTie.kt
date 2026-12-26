package zues.app.registry

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.app.identity_org.MandateStanding
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * A party still registered in no entrance, and the entrances its mandates show it in: none, or more than one — never
 * exactly one, which the tie resolves. Ids only: no name, no identity number, no address (Rule: PM-BOOK-011), and
 * nothing of a book, which the administrator, who reads this, does not read (ADR-002).
 */
data class UnattachedParty(val partyId: UUID, val entrancesShown: List<UUID>)

/**
 * The parties BOOK-02e left with no entrance (V202611081620), tied as the owner decided on #451 (2026-12-26, "Link
 * them, list the rest"). A party belongs to the one entrance whose book may name it (PM-BOOK-002, PM-BOOK-011); one no
 * book names is tied to the entrance its mandates show, read through identity_org's [MandateStanding] — and only where
 * they show exactly one. A login tie names a party and no entrance (V202612200949), so it shows none by itself. A party
 * shown in none, or in several, is never guessed: it keeps its NULL and is listed to the administrator. Nothing is
 * deleted; each tie is recorded in registry.party_entrance_tie with the mandates it rests on.
 *
 * Run at every start, in the deployment's own scope (every entrance's rows): there is nothing to do once every party
 * has an entrance, and a party tied already is never moved (`WHERE entrance_id IS NULL`), so two deployables starting
 * at once tie each party once.
 */
@Service
class PartyEntranceTie(
    private val jdbc: JdbcClient,
    private val entrances: EntranceRepository,
    private val mandates: MandateStanding,
    private val policy: Policy,
    private val clock: Clock,
    transactions: PlatformTransactionManager,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) {
    private val open = mode.trim().equals("off", ignoreCase = true)
    private val inOne = TransactionTemplate(transactions)

    @EventListener(ApplicationReadyEvent::class)
    fun atStart() {
        try {
            val left = tie()
            if (left.isNotEmpty()) log.warn("{} parties are registered in no entrance and are not tied: GET /api/registry/parties/unattached (#451)", left.size)
        } catch (e: RuntimeException) {
            log.error("tying the parties registered in no entrance failed; they stay untied (#451)", e)
        }
    }

    /** Ties every party its mandates show in exactly one entrance; returns those left, as [unattached] lists them. */
    // Rule: PM-BOOK-002
    // Rule: PM-BOOK-011
    fun tie(): List<UnattachedParty> = system {
        val shown = shownIn()
        for ((party, byEntrance) in shown) {
            val (entranceId, mandateIds) = byEntrance.entries.singleOrNull() ?: continue
            val tied = jdbc.sql("UPDATE registry.party SET entrance_id = ? WHERE id = ? AND entrance_id IS NULL").params(entranceId, party).update()
            if (tied == 1) {
                jdbc.sql("INSERT INTO registry.party_entrance_tie (id, party_id, entrance_id, mandate_ids, at) VALUES (?, ?, ?, ?::uuid[], ?)")
                    .params(UUID.randomUUID(), party, entranceId, mandateIds.joinToString(",", "{", "}"), Timestamp.from(clock.instant())).update()
            }
        }
        listed(shownIn())
    }

    /** The parties still in no entrance, for the deployment's administrator alone; anybody else is refused before anything is read. */
    // Rule: PM-BOOK-011
    // Rule: PM-SEC-001
    fun unattached(who: Asking): List<UnattachedParty> {
        if (!(open && who.login == null && who.party == null)) {
            val decision = policy.decide(who, Action.LIST_UNATTACHED_PARTIES, Resource.Deployment, LocalDate.parse(toSofiaDate(clock.instant())))
            if (!decision.allowed) throw BookReadForbidden(decision.ruleId, "the parties registered in no entrance are listed to the deployment's administrator")
        }
        return system { listed(shownIn()) }
    }

    /** Each party with no entrance, and the entrances whose mandates name it, each with those mandates' ids. */
    private fun shownIn(): Map<UUID, Map<UUID, List<UUID>>> {
        val orphans = jdbc.sql("SELECT id FROM registry.party WHERE entrance_id IS NULL ORDER BY id").query(UUID::class.java).list()
        if (orphans.isEmpty()) return emptyMap()
        val named = entrances.findAll().map { it.id to mandates.partiesNamed(it.id) }
        return orphans.associateWith { party ->
            named.mapNotNull { (entranceId, parties) -> parties[party]?.let { entranceId to it } }.toMap()
        }
    }

    private fun listed(shown: Map<UUID, Map<UUID, List<UUID>>>): List<UnattachedParty> =
        shown.map { (party, byEntrance) -> UnattachedParty(party, byEntrance.keys.sorted()) }

    private fun <T> system(work: () -> T): T =
        EntranceScope.within(EntranceScope.System("the parties registered in no entrance (#451)")) { inOne.execute { work() }!! }

    private companion object {
        val log = LoggerFactory.getLogger(PartyEntranceTie::class.java)
    }
}
