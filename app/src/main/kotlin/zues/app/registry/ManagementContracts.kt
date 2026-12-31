package zues.app.registry

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.evidence.Documents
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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.sql.Timestamp

/**
 * A closed complex's management contract (чл. 2 ал. 1–2 ЗУЕС): the notarised contract between developer and owners —
 * the [notaryDeed] and its [deedDate] —, the stored copy of it ([documentId], its [documentHash] as stored), and the
 * Registry Agency entry ([entryReference], [entryDate]) without which it is not opposable to later buyers. A contract
 * not yet entered has neither. Append-only: a correction or a new contract is a new record that [supersedes] the latest.
 * [loginIssuer] and [loginSubject] say who recorded it — null with sign-in off.
 */
data class ManagementContract(
    val id: UUID,
    val entranceId: UUID,
    val notaryDeed: String,
    val deedDate: LocalDate,
    val entryReference: String?,
    val entryDate: LocalDate?,
    val documentId: UUID,
    val documentHash: String,
    val supersedes: UUID?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val recordedAt: Instant,
)

/** The notary deed as typed names the notary, a person, by number or name (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). */
internal val NOTARY_DEED = PersonalField("registry.management_contract.notary_deed")

/** A record is written once, its deed sealed, and read with it opened; never saved over or deleted. */
interface ManagementContractRepository {
    fun insert(record: ManagementContract): ManagementContract
    fun findByEntranceId(entranceId: UUID): List<ManagementContract>
}

@Component
class JdbcManagementContracts(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : ManagementContractRepository {
    // Rule: PM-ORG-006
    // Rule: PM-SEC-010 — the deed sealed under the record's entrance's key
    override fun insert(record: ManagementContract): ManagementContract {
        jdbc.update(
            """INSERT INTO registry.management_contract (id, entrance_id, notary_deed_sealed, deed_date, entry_reference, entry_date,
                   document_id, document_hash, supersedes, login_issuer, login_subject, recorded_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            record.id, record.entranceId, cipher.seal(record.entranceId, NOTARY_DEED, record.notaryDeed), record.deedDate,
            record.entryReference, record.entryDate, record.documentId, record.documentHash, record.supersedes,
            record.loginIssuer, record.loginSubject, Timestamp.from(record.recordedAt),
        )
        return record
    }

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    override fun findByEntranceId(entranceId: UUID): List<ManagementContract> = jdbc.query(
        """SELECT id, entrance_id, notary_deed, notary_deed_sealed, deed_date, entry_reference, entry_date, document_id,
                  document_hash, supersedes, login_issuer, login_subject, recorded_at
             FROM registry.management_contract WHERE entrance_id = ?""",
        { rs, _ ->
            val of = rs.getObject(2, UUID::class.java)
            ManagementContract(
                rs.getObject(1, UUID::class.java), of, rs.getBytes(4)?.let { cipher.open(of, NOTARY_DEED, it) } ?: rs.getString(3),
                rs.getObject(5, LocalDate::class.java), rs.getString(6), rs.getObject(7, LocalDate::class.java),
                rs.getObject(8, UUID::class.java), rs.getString(9), rs.getObject(10, UUID::class.java),
                rs.getString(11), rs.getString(12), rs.getTimestamp(13).toInstant(),
            )
        },
        entranceId,
    )
}

/** What the administrator records. [supersedes] names the latest record when there is one. */
data class RecordManagementContract(
    val notaryDeed: String?,
    val deedDate: LocalDate?,
    val entryReference: String? = null,
    val entryDate: LocalDate? = null,
    val documentId: UUID?,
    val supersedes: UUID? = null,
)

/**
 * What a clause of the contract sets its own rule about (PM-ORG-006). Only the amount of the management and maintenance
 * contributions has a rule that reads one (PM-FEE-012); another subject is added with the rule that reads it.
 */
enum class ContractClauseSubject { CHARGE_AMOUNT }

/**
 * A clause of a stored contract that sets its own rule, named by its [clauseRef] as the contract numbers it (PM-ORG-006;
 * the owner's assumption A3, released without legal sign-off — not counsel's answer). It belongs to the one record
 * [contractId]: a superseding record carries none until they are recorded on it. Append-only.
 */
data class ManagementContractClause(
    val id: UUID,
    val entranceId: UUID,
    val contractId: UUID,
    val clauseRef: String,
    val subject: ContractClauseSubject,
    val note: String?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val recordedAt: Instant,
)

/** The note is free text about the contract and may name a person (PM-SEC-005, PM-SEC-010). */
internal val CLAUSE_NOTE = PersonalField("registry.management_contract_clause.note")

/** A clause is written once, its note sealed; never saved over or deleted. */
interface ManagementContractClauseRepository {
    fun insert(clause: ManagementContractClause): ManagementContractClause
    fun findByContract(entranceId: UUID, contractId: UUID): List<ManagementContractClause>
}

@Component
class JdbcManagementContractClauses(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : ManagementContractClauseRepository {
    // Rule: PM-ORG-006
    // Rule: PM-SEC-010 — the note sealed under the clause's entrance's key
    override fun insert(clause: ManagementContractClause): ManagementContractClause {
        jdbc.update(
            """INSERT INTO registry.management_contract_clause (id, entrance_id, contract_id, clause_ref, subject, note_sealed,
                   login_issuer, login_subject, recorded_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            clause.id, clause.entranceId, clause.contractId, clause.clauseRef, clause.subject.name,
            clause.note?.let { cipher.seal(clause.entranceId, CLAUSE_NOTE, it) },
            clause.loginIssuer, clause.loginSubject, Timestamp.from(clause.recordedAt),
        )
        return clause
    }

    override fun findByContract(entranceId: UUID, contractId: UUID): List<ManagementContractClause> = jdbc.query(
        """SELECT id, clause_ref, subject, note_sealed, login_issuer, login_subject, recorded_at
             FROM registry.management_contract_clause WHERE entrance_id = ? AND contract_id = ?""",
        { rs, _ ->
            ManagementContractClause(
                rs.getObject(1, UUID::class.java), entranceId, contractId, rs.getString(2),
                ContractClauseSubject.valueOf(rs.getString(3)), rs.getBytes(4)?.let { cipher.open(entranceId, CLAUSE_NOTE, it) },
                rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(),
            )
        },
        entranceId, contractId,
    )
}

/** What the administrator records of one clause. */
data class RecordContractClause(val clauseRef: String?, val subject: ContractClauseSubject?, val note: String? = null)

/** How a closed complex's contract stands on a day (PM-ORG-006, PM-ORG-007). */
enum class ContractStanding {
    /** the entrance is not a closed complex: no contract governs it */
    NOT_CLOSED_COMPLEX,
    /** a closed complex with no contract notarised by that day */
    NO_CONTRACT,
    /** a contract in force with no Registry Agency entry by that day — not opposable to later buyers */
    UNREGISTERED,
    /** a contract in force, entered with the Registry Agency on or before that day */
    REGISTERED,
}

/** A recorded clause of the registered contract in force, with the hash of the stored copy it is read from. */
data class ClauseInForce(
    val clauseId: UUID,
    val clauseRef: String,
    val subject: ContractClauseSubject,
    val contractId: UUID,
    val documentHash: String,
)

/** Why there is no clause in force. */
enum class NoClauseReason { NOT_CLOSED_COMPLEX, NO_CONTRACT, UNREGISTERED, CLAUSE_NOT_RECORDED }

/** [clause] in force, or null and the [reason] why — exactly one of the two. */
data class ClauseAnswer(val clause: ClauseInForce?, val reason: NoClauseReason?)

/** The registry's published answer for another module: how a closed complex's management contract stands on a day. */
interface ClosedComplexContracts {
    // Rule: PM-ORG-007
    fun standing(entranceId: UUID, on: LocalDate): ContractStanding

    /** The clause [clauseRef] as recorded on the contract in force on [on] — only when that contract is REGISTERED. */
    // Rule: PM-ORG-006
    fun clauseInForce(entranceId: UUID, on: LocalDate, clauseRef: String): ClauseAnswer
}

/** A contract recorded for an entrance that is not a closed complex, or a supersede that is not of the latest → 409. */
class ManagementContractConflict(message: String) : RuntimeException(message)

/** Which record stands on a day, pure so it is proved without a database. */
object ManagementContractsOnRecord {
    /** The latest-recorded record whose deed is dated on or before [on]: a later correction rewrites what it corrects. */
    // Rule: PM-ORG-006
    fun inForce(records: List<ManagementContract>, on: LocalDate): ManagementContract? =
        records.filter { it.deedDate <= on }.maxByOrNull { it.recordedAt }

    // Rule: PM-ORG-006
    // Rule: PM-ORG-007
    fun standing(managementForm: String, records: List<ManagementContract>, on: LocalDate): ContractStanding {
        if (managementForm != CLOSED_COMPLEX) return ContractStanding.NOT_CLOSED_COMPLEX
        val contract = inForce(records, on) ?: return ContractStanding.NO_CONTRACT
        val entered = contract.entryReference != null && contract.entryDate != null && contract.entryDate <= on
        return if (entered) ContractStanding.REGISTERED else ContractStanding.UNREGISTERED
    }

    /** [clausesOf] is asked for the record in force only: a clause of a superseded record does not carry over. */
    // Rule: PM-ORG-006
    fun clauseInForce(
        managementForm: String,
        records: List<ManagementContract>,
        clausesOf: (ManagementContract) -> List<ManagementContractClause>,
        on: LocalDate,
        clauseRef: String,
    ): ClauseAnswer {
        fun none(reason: NoClauseReason) = ClauseAnswer(null, reason)
        when (standing(managementForm, records, on)) {
            ContractStanding.NOT_CLOSED_COMPLEX -> return none(NoClauseReason.NOT_CLOSED_COMPLEX)
            ContractStanding.NO_CONTRACT -> return none(NoClauseReason.NO_CONTRACT)
            ContractStanding.UNREGISTERED -> return none(NoClauseReason.UNREGISTERED)
            ContractStanding.REGISTERED -> Unit
        }
        val contract = checkNotNull(inForce(records, on))
        val clause = clausesOf(contract).firstOrNull { it.clauseRef == clauseRef.trim() }
            ?: return none(NoClauseReason.CLAUSE_NOT_RECORDED)
        return ClauseAnswer(ClauseInForce(clause.id, clause.clauseRef, clause.subject, contract.id, contract.documentHash), null)
    }

    const val CLOSED_COMPLEX = "CLOSED_COMPLEX"
}

/**
 * The management contracts of closed complexes. Recorded and read by whoever registers entrances — the administrator
 * (REGISTER_ENTRANCE; no access rule of its own). With sign-in switched off in so many words nobody is asking, as
 * everywhere else in that mode.
 */
@Service
class ManagementContracts(
    private val entrances: EntranceRepository,
    private val contracts: ManagementContractRepository,
    private val clauses: ManagementContractClauseRepository,
    private val documents: Documents,
    private val policy: Policy,
    private val clock: Clock,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) : ClosedComplexContracts {
    private val open = mode.trim().equals("off", ignoreCase = true)

    /** Everything is checked before anything is stored. */
    // Rule: PM-ORG-006
    // Rule: PM-ORG-007
    // Rule: PM-SEC-001
    @Transactional
    fun record(entranceId: UUID, command: RecordManagementContract, who: Asking): ManagementContract {
        allowed(who)
        entrances.lockById(entranceId) ?: throw NoSuchElementException("no entrance $entranceId")
        val form = entrances.findById(entranceId).get().managementForm
        if (form != ManagementContractsOnRecord.CLOSED_COMPLEX) {
            throw ManagementContractConflict("PM-ORG-006: a management contract is recorded for a closed complex; entrance $entranceId is $form")
        }
        val deed = command.notaryDeed?.trim().orEmpty()
        require(deed.isNotEmpty()) { "PM-ORG-006: the contract is named by its notary deed" }
        val deedDate = requireNotNull(command.deedDate) { "PM-ORG-006: the contract is dated by its notary deed" }
        val entry = command.entryReference?.trim()?.takeIf { it.isNotEmpty() }
        require((entry == null) == (command.entryDate == null)) { "PM-ORG-007: the Registry Agency entry is its reference and its date, both or neither" }
        command.entryDate?.let { require(it >= deedDate) { "PM-ORG-007: the contract is entered on or after the day it was notarised" } }
        val documentId = requireNotNull(command.documentId) { "PM-ORG-006: the contract is evidenced by a stored copy: name the document" }
        val document = documents.find(entranceId, documentId)
            ?: throw IllegalArgumentException("PM-ORG-006: no document $documentId is stored for entrance $entranceId")
        val latest = contracts.findByEntranceId(entranceId).maxByOrNull { it.recordedAt }
        if (command.supersedes != latest?.id) {
            throw ManagementContractConflict("PM-ORG-006: a new record supersedes the latest, ${latest?.id ?: "none yet"}")
        }
        return contracts.insert(
            ManagementContract(
                UUID.randomUUID(), entranceId, deed, deedDate, entry, command.entryDate, documentId, document.contentHash,
                command.supersedes, who.login?.issuer, who.login?.subject, clock.instant().truncatedTo(ChronoUnit.MICROS),
            ),
        )
    }

    /** Every record of the entrance, first to latest. */
    // Rule: PM-ORG-006
    @Transactional(readOnly = true)
    fun history(entranceId: UUID, who: Asking): List<ManagementContract> {
        allowed(who)
        if (!entrances.existsById(entranceId)) throw NoSuchElementException("no entrance $entranceId")
        return contracts.findByEntranceId(entranceId).sortedBy { it.recordedAt }
    }

    /** Refused for an entrance that is not a closed complex, and for a contract record the entrance does not hold. */
    // Rule: PM-ORG-006
    // Rule: PM-SEC-001
    @Transactional
    fun recordClause(entranceId: UUID, contractId: UUID, command: RecordContractClause, who: Asking): ManagementContractClause {
        allowed(who)
        entrances.lockById(entranceId) ?: throw NoSuchElementException("no entrance $entranceId")
        val form = entrances.findById(entranceId).get().managementForm
        if (form != ManagementContractsOnRecord.CLOSED_COMPLEX) {
            throw ManagementContractConflict("PM-ORG-006: a contract clause is recorded for a closed complex; entrance $entranceId is $form")
        }
        requireContract(entranceId, contractId)
        val ref = command.clauseRef?.trim().orEmpty()
        require(ref.isNotEmpty()) { "PM-ORG-006: a clause is recorded with its clause reference" }
        val subject = requireNotNull(command.subject) { "PM-ORG-006: say what the clause sets its own rule about" }
        if (clauses.findByContract(entranceId, contractId).any { it.clauseRef == ref }) {
            throw ManagementContractConflict("PM-ORG-006: clause $ref is already recorded on contract record $contractId")
        }
        return clauses.insert(
            ManagementContractClause(
                UUID.randomUUID(), entranceId, contractId, ref, subject, command.note?.trim()?.takeIf { it.isNotEmpty() },
                who.login?.issuer, who.login?.subject, clock.instant().truncatedTo(ChronoUnit.MICROS),
            ),
        )
    }

    /** The clauses of one contract record, first to latest. */
    // Rule: PM-ORG-006
    @Transactional(readOnly = true)
    fun clausesOf(entranceId: UUID, contractId: UUID, who: Asking): List<ManagementContractClause> {
        allowed(who)
        requireContract(entranceId, contractId)
        return clauses.findByContract(entranceId, contractId).sortedBy { it.recordedAt }
    }

    // Rule: PM-ORG-006
    @Transactional(readOnly = true)
    override fun clauseInForce(entranceId: UUID, on: LocalDate, clauseRef: String): ClauseAnswer {
        val entrance = entrances.findById(entranceId).orElseThrow { NoSuchElementException("no entrance $entranceId") }
        return ManagementContractsOnRecord.clauseInForce(
            entrance.managementForm, contracts.findByEntranceId(entranceId),
            { clauses.findByContract(entranceId, it.id) }, on, clauseRef,
        )
    }

    private fun requireContract(entranceId: UUID, contractId: UUID) {
        if (contracts.findByEntranceId(entranceId).none { it.id == contractId }) {
            throw NoSuchElementException("PM-ORG-006: no contract record $contractId of entrance $entranceId")
        }
    }

    // Rule: PM-ORG-007
    @Transactional(readOnly = true)
    override fun standing(entranceId: UUID, on: LocalDate): ContractStanding {
        val entrance = entrances.findById(entranceId).orElseThrow { NoSuchElementException("no entrance $entranceId") }
        return ManagementContractsOnRecord.standing(entrance.managementForm, contracts.findByEntranceId(entranceId), on)
    }

    private fun allowed(who: Asking) {
        if (open && who.login == null && who.party == null) return
        val decision = policy.decide(who, Action.REGISTER_ENTRANCE, Resource.Deployment, LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw BookReadForbidden(decision.ruleId, REFUSED)
    }

    private companion object {
        const val REFUSED = "a closed complex's management contract is recorded by the deployment's administrator"
    }
}

/**
 * The notary deeds written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the one-off
 * `DOMUVAI_SEAL_EXISTING=1` command — the one change the table's trigger lets through, once, in the SYSTEM scope.
 */
@Component
class NotaryDeedsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.management_contract (notary_deed)"

    private class Plain(val id: UUID, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = jdbc.query(
        "SELECT id, entrance_id, notary_deed FROM registry.management_contract WHERE notary_deed IS NOT NULL ORDER BY recorded_at, id FOR UPDATE",
        { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
    ).sumOf { row ->
        val updated = jdbc.update(
            "UPDATE registry.management_contract SET notary_deed = NULL, notary_deed_sealed = ? WHERE id = ? AND notary_deed_sealed IS NULL",
            sealedAndOpened(cipher, row.entranceId, NOTARY_DEED, row.value), row.id,
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the registry.management_contract row ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        updated
    }
}
