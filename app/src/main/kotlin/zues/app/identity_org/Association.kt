package zues.app.identity_org

import org.springframework.beans.factory.annotation.Value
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
import zues.law.ASSOCIATION_FOUNDING_PARTS_PCT
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.associationFoundingReached
import zues.law.constantOn
import java.math.BigDecimal
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * What the founding owners hold in the entrance on a day, as the association's founding weighs it (Rule: PM-GOV-011):
 * each asked party's ideal parts as an owner (OWN), an exact decimal percent — a party holding no ownership title that
 * day is absent — and [overHeldUnitIds], those of the parties' units whose shares sum to more than the whole unit
 * (PM-ORG-005), which cannot be weighed. [managementForm] is the entrance's (PM-GOV-001), null for no such entrance.
 *
 * Declared here, answered by the registry, which keeps the titles and the entrance: this module cannot depend on it (ADR-003).
 */
data class FoundersHolding(val managementForm: String?, val idealPartsPct: Map<UUID, BigDecimal>, val overHeldUnitIds: List<UUID>)

// Rule: PM-GOV-011
fun interface AssociationFounders {
    fun held(entranceId: UUID, partyIds: Set<UUID>, on: LocalDate): FoundersHolding
}

/** One body of the association, as its agreement composes it and gives it its mandate (Rule: PM-GOV-013). */
data class AssociationBodyTerms(val name: String? = null, val composition: String? = null, val mandate: String? = null)

/** The founding agreement as the administrator enters it (Rule: PM-GOV-013): every field is required. */
data class RecordAssociation(
    val name: String? = null,
    val seat: String? = null,
    val purpose: String? = null,
    val decisionOrder: String? = null,
    val bodies: List<AssociationBodyTerms>? = null,
    val founders: List<UUID>? = null,
    val agreedOn: LocalDate? = null,
)

data class AssociationBody(val name: String, val composition: String, val mandate: String)
data class AssociationFounder(val partyId: UUID, val idealPartsPct: BigDecimal)

/**
 * The agreement as stored — the data a document generator renders (Rule: PM-GOV-013) — with what its founders held on
 * [agreedOn] against the threshold then in force (Rule: PM-GOV-011), pinned by its basis, and the association's BULSTAT
 * registration that stands, null while none is recorded (Rule: PM-REG-005).
 */
data class AssociationAgreement(
    val agreementId: UUID,
    val entranceId: UUID,
    val name: String,
    val seat: String,
    val purpose: String,
    val decisionOrder: String,
    val bodies: List<AssociationBody>,
    val founders: List<AssociationFounder>,
    val agreedOn: LocalDate,
    val foundersPct: BigDecimal,
    val thresholdPct: BigDecimal,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val recordedAt: Instant,
    val bulstat: AssociationBulstat? = null,
) {
    /** An association with no BULSTAT recorded cannot be used as a grant applicant (Rule: PM-REG-005). */
    val applicantEligible: Boolean get() = bulstat != null

    /** Why it cannot be, naming the rule; null where it can. */
    val applicantIneligibleReason: String? get() = if (bulstat == null) "the association's BULSTAT registration is not recorded (PM-REG-005)" else null
}

/** The founders hold less than the threshold in force on the day of the agreement: nothing is stored. */
class FoundingThresholdNotReached(message: String) : RuntimeException(message)

/** The entrance is not one an association manages, or already has its agreement: nothing is stored. */
class AssociationNotRecordable(message: String, val ruleId: String) : RuntimeException(message)

/** This module's own tables of association agreements, added to and read. [Associations] is their only writer. */
@Repository
class AssociationStore(private val jdbc: JdbcClient) {

    // Rule: PM-GOV-013
    // Rule: PM-SYS-010, PM-LAW-007 — the basis goes in as `json`, byte for byte the text `basis_hash` was taken over
    fun add(a: AssociationAgreement, basis: String, by: Login?) {
        jdbc.sql(
            "INSERT INTO identity_org.association_agreement (id, entrance_id, name, seat, purpose, decision_order, agreed_on, founders_pct, threshold_pct, basis, basis_hash, law_version, engine_version, by_issuer, by_subject, at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::json, ?, ?, ?, ?, ?, ?)",
        ).params(
            a.agreementId, a.entranceId, a.name, a.seat, a.purpose, a.decisionOrder, a.agreedOn, a.foundersPct, a.thresholdPct,
            basis, a.basisHash, a.lawVersion, a.engineVersion, by?.issuer, by?.subject, Timestamp.from(a.recordedAt),
        ).update()
        a.bodies.forEachIndexed { i, b ->
            jdbc.sql("INSERT INTO identity_org.association_body (agreement_id, ordinal, name, composition, mandate) VALUES (?, ?, ?, ?, ?)")
                .params(a.agreementId, i + 1, b.name, b.composition, b.mandate).update()
        }
        a.founders.forEach { f ->
            jdbc.sql("INSERT INTO identity_org.association_founder (agreement_id, party_id, ideal_parts_pct) VALUES (?, ?, ?)")
                .params(a.agreementId, f.partyId, f.idealPartsPct).update()
        }
    }

    // Rule: PM-GOV-013
    fun of(entranceId: UUID): AssociationAgreement? {
        val head = jdbc.sql(
            "SELECT id, name, seat, purpose, decision_order, agreed_on, founders_pct, threshold_pct, basis_hash, law_version, engine_version, at FROM identity_org.association_agreement WHERE entrance_id = ?",
        ).param(entranceId).query { rs, _ ->
            AssociationAgreement(
                rs.getObject("id", UUID::class.java), entranceId, rs.getString("name"), rs.getString("seat"), rs.getString("purpose"),
                rs.getString("decision_order"), emptyList(), emptyList(), rs.getObject("agreed_on", LocalDate::class.java),
                rs.getBigDecimal("founders_pct"), rs.getBigDecimal("threshold_pct"), rs.getString("basis_hash"),
                rs.getString("law_version"), rs.getString("engine_version"), rs.getTimestamp("at").toInstant(),
            )
        }.optional().orElse(null) ?: return null
        val bodies = jdbc.sql("SELECT name, composition, mandate FROM identity_org.association_body WHERE agreement_id = ? ORDER BY ordinal")
            .param(head.agreementId).query { rs, _ -> AssociationBody(rs.getString("name"), rs.getString("composition"), rs.getString("mandate")) }.list()
        val founders = jdbc.sql("SELECT party_id, ideal_parts_pct FROM identity_org.association_founder WHERE agreement_id = ? ORDER BY party_id")
            .param(head.agreementId).query { rs, _ -> AssociationFounder(rs.getObject("party_id", UUID::class.java), rs.getBigDecimal("ideal_parts_pct")) }.list()
        return head.copy(bodies = bodies, founders = founders, bulstat = latestBulstat(head.agreementId))
    }

    // Rule: PM-REG-005
    fun addBulstat(entranceId: UUID, b: AssociationBulstat, by: Login?) {
        jdbc.sql(
            "INSERT INTO identity_org.association_bulstat (id, entrance_id, agreement_id, code, registered_on, authority_ref, by_issuer, by_subject, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(b.entryId, entranceId, b.agreementId, b.code, b.registeredOn, b.authorityRef, by?.issuer, by?.subject, Timestamp.from(b.recordedAt)).update()
    }

    /** The registration that stands: the one recorded last, or null when none is. */
    // Rule: PM-REG-005
    fun latestBulstat(agreementId: UUID): AssociationBulstat? =
        jdbc.sql("SELECT id, code, registered_on, authority_ref, at FROM identity_org.association_bulstat WHERE agreement_id = ? ORDER BY seq DESC LIMIT 1")
            .param(agreementId).query { rs, _ ->
                AssociationBulstat(
                    rs.getObject("id", UUID::class.java), agreementId, rs.getString("code"), rs.getObject("registered_on", LocalDate::class.java),
                    rs.getString("authority_ref"), rs.getTimestamp("at").toInstant(),
                )
            }.optional().orElse(null)
}

/**
 * The owners' association's founding agreement (Rules: PM-GOV-011, PM-GOV-013). Recorded by whoever records the
 * entrance's mandates — the deployment's administrator, by the same policy line — and read by whoever reads them; the
 * policy decides as at today in Sofia before anything else is looked at, and a signed-in refused attempt is an entry in
 * the mandates' record (PM-SEC-004). One agreement per entrance, added and never changed.
 */
@Service
class Associations(
    private val store: AssociationStore,
    private val founders: AssociationFounders,
    private val policy: Policy,
    private val acts: MandateActLog,
    private val clock: Clock,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) {
    private val open = mode.trim().equals("off", ignoreCase = true)

    // Rule: PM-GOV-011
    // Rule: PM-GOV-013
    // Rule: PM-SEC-004
    @Transactional
    fun record(by: Asking, entranceId: UUID, request: RecordAssociation): MandateAnswer<AssociationAgreement> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (!(open && by.login == null && by.party == null)) {
            val decision = policy.decide(by, Action.RECORD_MANDATE, Resource.OfEntrance(entranceId), today)
            if (!decision.allowed || by.login == null) {
                by.login?.let { acts.record(MandateAct("RECORD_REFUSED", entranceId, it, GOVERNED_BY)) }
                return MandateAnswer.Refused(GOVERNED_BY)
            }
        }
        val name = text(request.name, "name", 200)
        val seat = text(request.seat, "seat", 300)
        val purpose = text(request.purpose, "purpose", 4000)
        val order = text(request.decisionOrder, "decisionOrder", 8000)
        val bodies = request.bodies.orEmpty()
        require(bodies.size in 1..BODIES_MAX) { "the agreement composes at least one body, at most $BODIES_MAX (PM-GOV-013)" }
        val composed = bodies.mapIndexed { i, b ->
            AssociationBody(text(b.name, "bodies[$i].name", 200), text(b.composition, "bodies[$i].composition", 4000), text(b.mandate, "bodies[$i].mandate", 4000))
        }
        val parties = request.founders.orEmpty()
        require(parties.isNotEmpty() && parties.size <= FOUNDERS_MAX) { "the founding owners are required, at most $FOUNDERS_MAX (PM-GOV-011)" }
        require(parties.toSet().size == parties.size) { "a founding owner is named once" }
        val on = requireNotNull(request.agreedOn?.takeIf { it.year in 1900..2999 }) { "the day of the agreement is required" }
        require(!on.isAfter(today)) { "the day of the agreement is not after today" }

        val held = founders.held(entranceId, parties.toSet(), on)
        val form = held.managementForm ?: throw NoSuchElementException("no entrance $entranceId")
        if (form !in ASSOCIATION_FORMS) {
            throw AssociationNotRecordable("the entrance's management form is $form; an association's agreement is recorded for ${ASSOCIATION_FORMS.joinToString(" or ")}", "PM-GOV-001")
        }
        if (store.of(entranceId) != null) throw AssociationNotRecordable("the entrance's association agreement is already recorded", "PM-GOV-013")
        if (held.overHeldUnitIds.isNotEmpty()) {
            throw FoundingThresholdNotReached("units ${held.overHeldUnitIds.sorted()} are over-held on $on and cannot be weighed (PM-ORG-005)")
        }
        val notOwners = parties.filter { it !in held.idealPartsPct }
        require(notOwners.isEmpty()) { "parties ${notOwners.sorted()} hold no ownership title in the entrance on $on (PM-GOV-011)" }
        val pct = parties.fold(BigDecimal.ZERO) { sum, p -> sum + held.idealPartsPct.getValue(p) }
        val threshold = BigDecimal(constantOn(ASSOCIATION_FOUNDING_PARTS_PCT, on.toString()).value)
        if (!associationFoundingReached(pct, on.toString())) {
            throw FoundingThresholdNotReached("the founding owners hold ${pct.toPlainString()}% of the ideal parts on $on, short of ${threshold.toPlainString()}% (PM-GOV-011)")
        }
        val listed = parties.sorted().map { AssociationFounder(it, held.idealPartsPct.getValue(it)) }
        val basis = """{"rule":"PM-GOV-011","on":"$on","thresholdPct":"${threshold.toPlainString()}","foundersPct":"${pct.toPlainString()}","founders":[""" +
            listed.joinToString(",") { """{"partyId":"${it.partyId}","idealPartsPct":"${it.idealPartsPct.toPlainString()}"}""" } + "]}"
        val agreement = AssociationAgreement(
            UUID.randomUUID(), entranceId, name, seat, purpose, order, composed, listed, on, pct, threshold,
            sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, clock.instant().truncatedTo(ChronoUnit.MICROS),
        )
        store.add(agreement, basis, by.login)
        return MandateAnswer.Done(agreement)
    }

    /**
     * The association's BULSTAT registration (Rule: PM-REG-005), recorded after its agreement, by whoever records the
     * agreement and on the same policy line. Every field is required and the code must carry its BULSTAT check digit;
     * registered no earlier than the agreement and no later than today in Sofia. Added, never changed: a correction is a
     * new entry that supersedes the last.
     */
    // Rule: PM-REG-005
    // Rule: PM-SEC-004
    @Transactional
    fun recordBulstat(by: Asking, entranceId: UUID, request: RecordAssociationBulstat): MandateAnswer<AssociationBulstat> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (!(open && by.login == null && by.party == null)) {
            val decision = policy.decide(by, Action.RECORD_MANDATE, Resource.OfEntrance(entranceId), today)
            if (!decision.allowed || by.login == null) {
                by.login?.let { acts.record(MandateAct("RECORD_REFUSED", entranceId, it, GOVERNED_BY)) }
                return MandateAnswer.Refused(GOVERNED_BY)
            }
        }
        val code = request.code.orEmpty().trim()
        require(BulstatCode.valid(code)) { "the BULSTAT code is required: 9 or 13 digits with a valid check digit (PM-REG-005)" }
        val on = requireNotNull(request.registeredOn?.takeIf { it.year in 1900..2999 }) { "the day of the BULSTAT registration is required (PM-REG-005)" }
        val ref = request.authorityRef.orEmpty().filterNot { it.isISOControl() }.trim()
        require(ref.isNotEmpty() && ref.length <= AUTHORITY_REF_MAX) { "the registering authority's reference is required, in at most $AUTHORITY_REF_MAX characters (PM-REG-005)" }
        require(!on.isAfter(today)) { "the day of the BULSTAT registration is not after today" }
        val agreement = store.of(entranceId)
            ?: throw AssociationNotRecordable("the entrance has no association agreement recorded; its BULSTAT is recorded after it", "PM-REG-005")
        require(!on.isBefore(agreement.agreedOn)) { "the association is registered no earlier than its agreement of ${agreement.agreedOn} (PM-REG-005)" }
        val entry = AssociationBulstat(UUID.randomUUID(), agreement.agreementId, code, on, ref, clock.instant().truncatedTo(ChronoUnit.MICROS))
        store.addBulstat(entranceId, entry, by.login)
        return MandateAnswer.Done(entry)
    }

    /** The entrance's agreement as stored, with its BULSTAT registration and whether it can apply for a grant; null when none is. */
    // Rule: PM-GOV-013
    // Rule: PM-REG-005
    @Transactional(readOnly = true)
    fun read(by: Asking, entranceId: UUID): MandateAnswer<AssociationAgreement?> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = policy.decide(by, Action.READ_MANDATES, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) return MandateAnswer.Refused(decision.ruleId)
        return MandateAnswer.Done(store.of(entranceId))
    }

    private fun text(value: String?, field: String, max: Int): String {
        val clean = value.orEmpty().filter { !it.isISOControl() || it == '\n' }.trim()
        require(clean.isNotEmpty() && clean.length <= max) { "$field is required, in at most $max characters (PM-GOV-013)" }
        return clean
    }

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        val GOVERNED_BY = Action.RECORD_MANDATE.governedBy
        val ASSOCIATION_FORMS = listOf("ASSOCIATION", "GA+ASSOCIATION")
        const val BODIES_MAX = 20
        const val FOUNDERS_MAX = 2000
        const val AUTHORITY_REF_MAX = 200
    }
}
