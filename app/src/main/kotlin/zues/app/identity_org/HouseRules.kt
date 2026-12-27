package zues.app.identity_org

import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.security.MessageDigest
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A version of the internal rules to record, from the protocol that adopted it. Each field may be missing: what is missing is said only to whoever may record.
 * [debtorUnitsMayBePosted] is whether the version permits a notice at the entrance to list the units that owe (Rule: PM-DEBT-011); unsaid, it does not.
 */
data class RecordHouseRules(
    val text: String? = null,
    val protocolRef: String? = null,
    val adoptedOn: LocalDate? = null,
    val inForceFrom: LocalDate? = null,
    val debtorUnitsMayBePosted: Boolean? = null,
)

/** A version of an entrance's internal rules: in force from [inForceFrom] until the next version's. [textSha256] is of [text] in UTF-8. */
data class HouseRulesVersion(
    val versionId: UUID,
    val number: Int,
    val text: String,
    val textSha256: String,
    val protocolRef: String,
    val adoptedOn: LocalDate,
    val inForceFrom: LocalDate,
    val recordedAt: Instant,
    /** Rule: PM-DEBT-011 — the version permits a notice at the entrance to list the units that owe, by designation alone. */
    val debtorUnitsMayBePosted: Boolean = false,
)

/**
 * The internal rules in force on a day, read as [by] may read them (Rule: PM-GOV-017, PM-SEC-001) — the published read for
 * another module that asks as a person (the agent, ADR-016 §2.2). Null inside Done: none in force that day.
 */
fun interface HouseRulesInForce {
    fun inForce(by: Asking, entranceId: UUID, on: LocalDate): MandateAnswer<HouseRulesVersion?>
}

/** The version in force on [day]: the latest begun by then, or none. */
// Rule: PM-GOV-017
fun List<HouseRulesVersion>.inForceOn(day: LocalDate): HouseRulesVersion? = filter { !it.inForceFrom.isAfter(day) }.maxByOrNull { it.inForceFrom }

/** The version in force on a day, named without its text. */
data class InForceVersion(val number: Int, val inForceFrom: LocalDate)

/** Whether the entrance is in breach of [rule] on [on]: [missing] when no [version] of its internal rules is in force that day. */
data class HouseRulesStanding(val on: LocalDate, val missing: Boolean, val rule: String, val version: InForceVersion? = null)

/** The version would be in force from no later a day than the last one's: versions are recorded in the order they come into force. */
class HouseRulesOutOfOrder(message: String) : RuntimeException(message)

/** The version would be in force before the protocol adopted it: no day before an adoption has internal rules (#576). */
class HouseRulesBeforeAdoption(message: String) : IllegalArgumentException(message)

/** A rule text is a document, not a file: the most characters one may have — a technical limit, no rule's. */
const val HOUSE_RULES_TEXT_MAX = 200_000

/** This module's own table of versions, added to and read. [HouseRulesAdministration] is the only writer. */
@Repository
class HouseRulesStore(private val jdbc: JdbcClient) {

    // Rule: PM-GOV-017
    fun add(entranceId: UUID, version: HouseRulesVersion) {
        jdbc.sql("INSERT INTO identity_org.house_rules_version (id, entrance_id, number, text, text_sha256, protocol_ref, adopted_on, in_force_from, recorded_at, debtor_units_may_be_posted) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(
                version.versionId, entranceId, version.number, version.text, version.textSha256, version.protocolRef,
                version.adoptedOn, version.inForceFrom, Timestamp.from(version.recordedAt), version.debtorUnitsMayBePosted,
            ).update()
    }

    /** Every version of the entrance's internal rules, the first one first. */
    fun ofEntrance(entranceId: UUID): List<HouseRulesVersion> =
        jdbc.sql("SELECT id, number, text, text_sha256, protocol_ref, adopted_on, in_force_from, recorded_at, debtor_units_may_be_posted FROM identity_org.house_rules_version WHERE entrance_id = ? ORDER BY number")
            .param(entranceId)
            .query { rs, _ ->
                HouseRulesVersion(
                    rs.getObject("id", UUID::class.java), rs.getInt("number"), rs.getString("text"), rs.getString("text_sha256"), rs.getString("protocol_ref"),
                    rs.getObject("adopted_on", LocalDate::class.java), rs.getObject("in_force_from", LocalDate::class.java), rs.getTimestamp("recorded_at").toInstant(),
                    rs.getBoolean("debtor_units_may_be_posted"),
                )
            }.list()
}

/** The record of who recorded which version, and of who was refused: written once, never changed — the table sees to that. */
@Repository
class HouseRulesActLog(private val jdbc: JdbcClient, private val clock: Clock) {

    /** [by] is who did it: nobody only with sign-in switched off. A refusal has no [version]. */
    // Rule: PM-SEC-004
    fun record(act: String, entranceId: UUID, by: Login?, ruleId: String, version: HouseRulesVersion? = null) {
        jdbc.sql(
            "INSERT INTO identity_org.house_rules_act (id, act, entrance_id, version_id, number, text_sha256, protocol_ref, adopted_on, in_force_from, debtor_units_may_be_posted, by_issuer, by_subject, rule_id, at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(
            UUID.randomUUID(), act, entranceId, version?.versionId, version?.number, version?.textSha256, version?.protocolRef,
            version?.adoptedOn, version?.inForceFrom, version?.debtorUnitsMayBePosted, by?.issuer, by?.subject, ruleId, Timestamp.from(clock.instant()),
        ).update()
    }
}

/**
 * Keeping an entrance's internal rules in versions (the owner's decision, 2026-11-29): one is recorded only by the
 * deployment's administrator — the policy decides, as at today in Sofia, before anything else is looked at, and a
 * refused caller learns nothing else. Every record, and every refused attempt of a signed-in login, is an entry that
 * stays, written in the act's own transaction. With sign-in switched off in so many words (`DOMUVAI_AUTH=off`) nobody
 * is asking, and a record names nobody, as a mandate's does (#429).
 */
@Service
class HouseRulesAdministration(
    private val versions: HouseRulesStore,
    private val policy: Policy,
    private val acts: HouseRulesActLog,
    private val clock: Clock,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) {
    private val open = mode.trim().equals("off", ignoreCase = true)

    // Rule: PM-DEBT-011
    // Rule: PM-GOV-016
    // Rule: PM-GOV-017
    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    @Transactional
    fun record(by: Asking, entranceId: UUID, request: RecordHouseRules): MandateAnswer<HouseRulesVersion> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val unasked = open && by.login == null && by.party == null
        if (!unasked) {
            val decision = policy.decide(by, Action.RECORD_HOUSE_RULES, Resource.OfEntrance(entranceId), today)
            if (!decision.allowed || by.login == null) {
                by.login?.let { acts.record("RECORD_REFUSED", entranceId, it, GOVERNED_BY) }
                return MandateAnswer.Refused(GOVERNED_BY)
            }
        }
        val text = request.text.orEmpty()
        require(text.isNotBlank() && text.length <= HOUSE_RULES_TEXT_MAX) { "the text of the internal rules is required, in at most $HOUSE_RULES_TEXT_MAX characters" }
        require(text.none { it.isISOControl() && it !in "\n\r\t" } && storable(text)) { "the text of the internal rules is ordinary characters" }   // kept as sent: its hash is of these characters
        val protocol = request.protocolRef.orEmpty().filterNot { it.isISOControl() }.trim()
        require(protocol.isNotEmpty() && protocol.length <= PROTOCOL_REF_MAX && storable(protocol)) { "the protocol that adopted the internal rules is required, in at most $PROTOCOL_REF_MAX characters" }
        val adopted = aDay(request.adoptedOn, "the day the protocol adopted the internal rules")
        require(!adopted.isAfter(today)) { "the day the protocol adopted the internal rules is not in the future" }
        val from = aDay(request.inForceFrom, "the day the internal rules are in force from")
        if (from.isBefore(adopted)) throw HouseRulesBeforeAdoption("the internal rules are in force from no earlier a day than the protocol adopted them ($adopted), not $from")

        val last = versions.ofEntrance(entranceId).lastOrNull()
        if (last != null && !from.isAfter(last.inForceFrom))
            throw HouseRulesOutOfOrder("version ${last.number} is in force from ${last.inForceFrom}: the next one is in force from a later day")
        val version = HouseRulesVersion(UUID.randomUUID(), (last?.number ?: 0) + 1, text, sha256(text), protocol, adopted, from, clock.instant().truncatedTo(ChronoUnit.MICROS),
            debtorUnitsMayBePosted = request.debtorUnitsMayBePosted == true)                                 // Rule: PM-DEBT-011 — unsaid is not permitted
        try {
            versions.add(entranceId, version)
        } catch (e: DuplicateKeyException) {
            throw HouseRulesOutOfOrder("another version was recorded at the same moment")
        } catch (e: DataIntegrityViolationException) {
            if ((e.rootCause as? SQLException)?.sqlState == FOREIGN_KEY_VIOLATION) throw NoSuchElementException("no entrance $entranceId")
            throw e
        }
        acts.record("RECORDED", entranceId, by.login, GOVERNED_BY, version)
        return MandateAnswer.Done(version)
    }

    /** A day of an ordinary year, required: the table keeps it for good. */
    private fun aDay(given: LocalDate?, what: String): LocalDate = requireNotNull(given?.takeIf { it.year in 1900..2999 }) { "$what is required" }

    private fun storable(text: String) = Charsets.UTF_8.newEncoder().canEncode(text)

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        val GOVERNED_BY = Action.RECORD_HOUSE_RULES.governedBy
        const val FOREIGN_KEY_VIOLATION = "23503"
    }
}

/** An entrance's internal rules, read: for whoever the policy allows, as at today in Sofia, before anything is read. */
@Service
class HouseRulesReading(private val versions: HouseRulesStore, private val policy: Policy, private val clock: Clock) : HouseRulesInForce {

    /** The version in force on [on], as [by] may read it — decided as [read] is, today in Sofia. */
    // Rule: PM-GOV-017
    // Rule: PM-SEC-001
    override fun inForce(by: Asking, entranceId: UUID, on: LocalDate): MandateAnswer<HouseRulesVersion?> =
        when (val answer = read(by, entranceId, null)) {
            is MandateAnswer.Done -> MandateAnswer.Done(answer.value.inForceOn(on))
            is MandateAnswer.Refused -> answer
        }

    /** Every version, the first one first — or, asked of a day, the one in force on it alone. */
    // Rule: PM-GOV-017
    // Rule: PM-SEC-001
    fun read(by: Asking, entranceId: UUID, on: LocalDate?): MandateAnswer<List<HouseRulesVersion>> {
        val decision = policy.decide(by, Action.READ_HOUSE_RULES, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) return MandateAnswer.Refused(decision.ruleId)
        if (on == null) return MandateAnswer.Done(versions.ofEntrance(entranceId))
        return MandateAnswer.Done(listOf(inForceOn(entranceId, on) ?: throw NoSuchElementException("no internal rules were in force on $on")))
    }

    /**
     * Whether the entrance's internal rules are missing on a day — today in Sofia unless another is asked. Every entrance
     * owes them, and a version that begins later does not yet govern. Nothing is stored: the breach is what the versions
     * say. Access is the versions' own, as at today.
     */
    // Rule: PM-GOV-016
    // Rule: PM-SEC-001
    fun standing(by: Asking, entranceId: UUID, on: LocalDate?): MandateAnswer<HouseRulesStanding> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = policy.decide(by, Action.READ_HOUSE_RULES, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) return MandateAnswer.Refused(decision.ruleId)
        val day = on ?: today
        val version = inForceOn(entranceId, day)
        return MandateAnswer.Done(HouseRulesStanding(day, version == null, "PM-GOV-016", version?.let { InForceVersion(it.number, it.inForceFrom) }))
    }

    /**
     * The version in force on a day, or none: what a violation record will cite for its incident date. It asks no policy —
     * a module that calls it has decided who may see what it makes of the answer.
     */
    // Rule: PM-GOV-017
    fun inForceOn(entranceId: UUID, day: LocalDate): HouseRulesVersion? = versions.ofEntrance(entranceId).inForceOn(day)
}
