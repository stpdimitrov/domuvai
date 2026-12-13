package zues.app.registry

import org.springframework.beans.factory.annotation.Value
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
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

/**
 * A closed complex's management contract (чл. 2 ал. 1–2 ЗУЕС): the notarised contract between developer and owners —
 * the [notaryDeed] and its [deedDate] —, the stored copy of it ([documentId], its [documentHash] as stored), and the
 * Registry Agency entry ([entryReference], [entryDate]) without which it is not opposable to later buyers. A contract
 * not yet entered has neither. Append-only: a correction or a new contract is a new record that [supersedes] the latest.
 * [loginIssuer] and [loginSubject] say who recorded it — null with sign-in off.
 */
@Table("management_contract")
data class ManagementContract(
    @Id val id: UUID,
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

interface ManagementContractRepository : ListCrudRepository<ManagementContract, UUID> {
    fun findByEntranceId(entranceId: UUID): List<ManagementContract>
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

/** The registry's published answer for another module: how a closed complex's management contract stands on a day. */
interface ClosedComplexContracts {
    // Rule: PM-ORG-007
    fun standing(entranceId: UUID, on: LocalDate): ContractStanding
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
    private val aggregates: JdbcAggregateTemplate,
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
        return aggregates.insert(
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
