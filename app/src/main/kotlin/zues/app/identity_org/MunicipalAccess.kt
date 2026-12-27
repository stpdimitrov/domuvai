package zues.app.identity_org

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The municipality's access to one entrance (Rule: PM-SEC-001 — MUN, a read-only export): a party, from [validFrom]
 * through [lastDay] included — open where none is given — and through [endedLastDay] where an end was recorded. It
 * carries no permission: MUN is derived from it on the day asked, and the matrix says what MUN may do.
 */
data class MunicipalAccess(
    val id: UUID,
    val entranceId: UUID,
    val partyId: UUID,
    val validFrom: LocalDate,
    val lastDay: LocalDate?,
    val endedLastDay: LocalDate?,
) {
    // Rule: PM-SEC-001
    fun inForceOn(date: LocalDate): Boolean =
        !date.isBefore(validFrom) && (lastDay == null || !date.isAfter(lastDay)) && (endedLastDay == null || !date.isAfter(endedLastDay))

    /** Where the access stands on [date]: in force, still to start, or over — one ended before its first day is over. */
    // Rule: PM-SEC-001
    fun statusOn(date: LocalDate): MunicipalAccessStatus {
        val through = listOfNotNull(lastDay, endedLastDay).minOrNull()
        return when {
            inForceOn(date) -> MunicipalAccessStatus.ACTIVE
            through != null && (date.isAfter(through) || through.isBefore(validFrom)) -> MunicipalAccessStatus.ENDED
            else -> MunicipalAccessStatus.UPCOMING
        }
    }
}

enum class MunicipalAccessStatus { ACTIVE, UPCOMING, ENDED }

/**
 * One access record as listed: what the record stores and no name looked up — the party given access, its days, the end
 * where one was recorded, the login that recorded it and when, and where it stands today.
 */
data class MunicipalAccessGrant(
    val accessId: UUID,
    val partyId: UUID,
    val validFrom: LocalDate,
    val lastDay: LocalDate?,
    val endedLastDay: LocalDate?,
    val grantedByIssuer: String,
    val grantedBySubject: String,
    val grantedAt: Instant,
    val status: MunicipalAccessStatus,
)

/** This module's tables of municipal access: a record and its end, each added once with the login that recorded it (Rule: PM-SEC-004). */
@Repository
class MunicipalAccessStore(private val jdbc: JdbcClient, private val clock: Clock) {

    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    fun add(a: MunicipalAccess, by: Login) {
        jdbc.sql(
            "INSERT INTO identity_org.municipal_access (id, entrance_id, party_id, valid_from, last_day, recorded_by_issuer, recorded_by_subject, recorded_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(a.id, a.entranceId, a.partyId, a.validFrom, a.lastDay, by.issuer, by.subject, Timestamp.from(clock.instant())).update()
    }

    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    fun end(id: UUID, entranceId: UUID, lastDay: LocalDate, by: Login) {
        jdbc.sql(
            "INSERT INTO identity_org.municipal_access_end (access_id, entrance_id, last_day, recorded_by_issuer, recorded_by_subject, recorded_at) VALUES (?, ?, ?, ?, ?, ?)",
        ).params(id, entranceId, lastDay, by.issuer, by.subject, Timestamp.from(clock.instant())).update()
    }

    /** Every access record of the entrance, ended ones among them — or only one party's. */
    // Rule: PM-SEC-001
    fun ofEntrance(entranceId: UUID, partyId: UUID? = null): List<MunicipalAccess> =
        jdbc.sql(
            "SELECT a.id, a.entrance_id, a.party_id, a.valid_from, a.last_day, e.last_day AS ended FROM identity_org.municipal_access a " +
                "LEFT JOIN identity_org.municipal_access_end e ON e.access_id = a.id " +
                "WHERE a.entrance_id = :entrance AND (CAST(:party AS uuid) IS NULL OR a.party_id = :party) ORDER BY a.valid_from, a.id",
        ).param("entrance", entranceId).param("party", partyId).query { rs, _ ->
            MunicipalAccess(
                rs.getObject("id", UUID::class.java), rs.getObject("entrance_id", UUID::class.java), rs.getObject("party_id", UUID::class.java),
                rs.getObject("valid_from", LocalDate::class.java), rs.getObject("last_day", LocalDate::class.java), rs.getObject("ended", LocalDate::class.java),
            )
        }.list()

    /** Every access record of the entrance with who recorded it, the latest recorded first, each as it stands on [asAt]. */
    // Rule: PM-SEC-001
    fun grants(entranceId: UUID, asAt: LocalDate): List<MunicipalAccessGrant> =
        jdbc.sql(
            "SELECT a.id, a.entrance_id, a.party_id, a.valid_from, a.last_day, e.last_day AS ended, a.recorded_by_issuer, a.recorded_by_subject, a.recorded_at " +
                "FROM identity_org.municipal_access a LEFT JOIN identity_org.municipal_access_end e ON e.access_id = a.id " +
                "WHERE a.entrance_id = :entrance ORDER BY a.recorded_at DESC, a.id",
        ).param("entrance", entranceId).query { rs, _ ->
            val a = MunicipalAccess(
                rs.getObject("id", UUID::class.java), rs.getObject("entrance_id", UUID::class.java), rs.getObject("party_id", UUID::class.java),
                rs.getObject("valid_from", LocalDate::class.java), rs.getObject("last_day", LocalDate::class.java), rs.getObject("ended", LocalDate::class.java),
            )
            MunicipalAccessGrant(
                a.id, a.partyId, a.validFrom, a.lastDay, a.endedLastDay, rs.getString("recorded_by_issuer"), rs.getString("recorded_by_subject"),
                rs.getTimestamp("recorded_at").toInstant(), a.statusOn(asAt),
            )
        }.list()

    /** A refused attempt of a signed-in login to record or end an access: an entry that stays (Rule: PM-SEC-004). */
    // Rule: PM-SEC-004
    fun refused(act: String, entranceId: UUID, by: Login, accessId: UUID?, partyId: UUID?) {
        jdbc.sql(
            "INSERT INTO identity_org.municipal_access_act (id, act, entrance_id, access_id, party_id, by_issuer, by_subject, rule_id, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(UUID.randomUUID(), act, entranceId, accessId, partyId, by.issuer, by.subject, Action.RECORD_MUNICIPAL_ACCESS.governedBy, Timestamp.from(clock.instant())).update()
    }
}

/**
 * MUN, derived (ADR-002 amendment): the asker's party holds it in an entrance on a day exactly when an access record
 * of theirs there is in force that day. Never stored; read in the scope of the entrance asked about ([AskedEntrance]);
 * a record of another entrance answers nothing here.
 */
@Service
class MunicipalRoles(private val store: MunicipalAccessStore, private val asked: AskedEntrance) : RoleSource {

    // Rule: PM-SEC-001
    override fun held(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held> {
        val party = who.party ?: return emptySet()
        return asked.read(entranceId) {
            if (store.ofEntrance(entranceId, party).any { it.entranceId == entranceId && it.inForceOn(asAt) }) setOf(Held(Role.MUN, entranceId)) else emptySet()
        }
    }
}

data class RecordMunicipalAccess(val partyId: UUID? = null, val validFrom: LocalDate? = null, val lastDay: LocalDate? = null)
data class EndMunicipalAccess(val lastDay: LocalDate? = null)
data class MunicipalAccessRecorded(val accessId: UUID)
data class MunicipalAccessEnded(val accessId: UUID, val lastDay: LocalDate)

/** The access has an end already: it is recorded once. */
class MunicipalAccessAlreadyEnded(message: String) : RuntimeException(message)

/**
 * Who reads the municipality's export of an entrance (the owner's decision of 2026-12-26 21:28): recorded, ended and
 * listed by the entrance's manager or board — the policy decides first, as at today in Sofia, and a refused caller learns
 * nothing else. Both deployment modes.
 */
@Service
class MunicipalAccessAdministration(private val store: MunicipalAccessStore, private val policy: Policy, private val clock: Clock) {

    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    @Transactional
    fun record(by: Asking, entranceId: UUID, request: RecordMunicipalAccess): MandateAnswer<MunicipalAccessRecorded> {
        val login = allowed(by, entranceId) ?: return refused(by, "RECORD_REFUSED", entranceId, null, request.partyId)
        val party = requireNotNull(request.partyId) { "the party given access is required" }
        val from = requireNotNull(request.validFrom) { "the access's first day is required" }
        require(request.lastDay == null || !request.lastDay.isBefore(from)) { "the access's last day is on or after its first" }
        val access = MunicipalAccess(UUID.randomUUID(), entranceId, party, from, request.lastDay, null)
        try {
            store.add(access, login)
        } catch (e: DataIntegrityViolationException) {
            throw IllegalArgumentException("no party $party is registered")
        }
        return MandateAnswer.Done(MunicipalAccessRecorded(access.id))
    }

    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    @Transactional
    fun end(by: Asking, entranceId: UUID, accessId: UUID, request: EndMunicipalAccess): MandateAnswer<MunicipalAccessEnded> {
        val login = allowed(by, entranceId) ?: return refused(by, "END_REFUSED", entranceId, accessId, null)
        val last = requireNotNull(request.lastDay) { "the access's last day is required" }
        val access = store.ofEntrance(entranceId).firstOrNull { it.id == accessId } ?: throw NoSuchElementException("the entrance has no municipal access $accessId")
        access.endedLastDay?.let { throw MunicipalAccessAlreadyEnded("the access ended with $it: its end is recorded once") }
        require(!last.isBefore(access.validFrom.minusDays(1))) { "an access ends no earlier than the day before its first" }
        require(access.lastDay == null || !last.isAfter(access.lastDay)) { "an end cuts an access short: its last day is no later than the record's own, ${access.lastDay}" }
        try {
            store.end(accessId, entranceId, last, login)
        } catch (e: DataIntegrityViolationException) {
            throw MunicipalAccessAlreadyEnded("the access has an end recorded already")
        }
        return MandateAnswer.Done(MunicipalAccessEnded(accessId, last))
    }

    /** Every access of the entrance, ended ones among them — for those who may record one. Nothing is written. */
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun list(by: Asking, entranceId: UUID): MandateAnswer<List<MunicipalAccessGrant>> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = policy.decide(by, Action.RECORD_MUNICIPAL_ACCESS, Resource.OfEntrance(entranceId), today)
        return if (decision.allowed) MandateAnswer.Done(store.grants(entranceId, today)) else MandateAnswer.Refused(decision.ruleId)
    }

    /** The refusal, and — for a signed-in caller — its entry, which stays: the refusal is not rolled back with anything. */
    private fun <T> refused(by: Asking, act: String, entranceId: UUID, accessId: UUID?, partyId: UUID?): MandateAnswer<T> {
        by.login?.let { store.refused(act, entranceId, it, accessId, partyId) }
        return MandateAnswer.Refused(Action.RECORD_MUNICIPAL_ACCESS.governedBy)
    }

    private fun allowed(by: Asking, entranceId: UUID): Login? =
        by.login?.takeIf { policy.decide(by, Action.RECORD_MUNICIPAL_ACCESS, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant()))).allowed }
}
