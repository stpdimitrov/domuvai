package zues.app.maintenance

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.assembly.GaDecisions
import zues.app.evidence.Documents
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION

/** Who approved a tender: the general assembly, by its decision, or the board, by its own. */
enum class ApprovingBody { GENERAL_ASSEMBLY, BOARD }

/**
 * The entrance's own tender setting from [effectiveFrom] (PM-MNT-013): an approval of more than [thresholdMinor] EUR
 * minor units needs at least [quotesRequired] quotes. Practice, not statute — the entrance's number, never a legal one.
 */
data class TenderSetting(val settingId: UUID, val effectiveFrom: LocalDate, val thresholdMinor: Long, val quotesRequired: Int, val recordedAt: Instant)

data class RecordTenderSetting(val effectiveFrom: LocalDate? = null, val thresholdMinor: Long? = null, val quotesRequired: Int? = null)
data class AttachQuote(val contractor: String? = null, val amountMinor: Long? = null, val documentId: UUID? = null)
data class ApproveTender(val body: ApprovingBody? = null, val decisionRef: String? = null, val decisionDocumentId: UUID? = null, val quoteId: UUID? = null)

data class Quote(val quoteId: UUID, val contractor: String, val amountMinor: Long, val documentId: UUID, val recordedAt: Instant)

data class TenderApproval(
    val body: ApprovingBody, val decisionRef: String, val decisionDocumentId: UUID?, val quoteId: UUID, val approvedOn: LocalDate,
    val quotesAttached: Int, val settingId: UUID?, val basisHash: String, val lawVersion: String, val engineVersion: String, val recordedAt: Instant,
)

/**
 * A work order's tender, for comparison: its quotes from the lowest amount up, the setting in force today, how many
 * more quotes an approval of the lowest would still need, and the approval once recorded.
 */
data class Tender(val workOrderId: UUID, val quotes: List<Quote>, val setting: TenderSetting?, val lowestQuoteId: UUID?, val quotesShort: Int, val approval: TenderApproval?)

/** Too few quotes for an approval above the entrance's threshold: nothing is stored (Rule: PM-MNT-013) → 409. */
class TooFewQuotes(message: String) : RuntimeException(message) { val ruleId = "PM-MNT-013" }

/** The entrance's setting in force on [day]: the latest effective by then, the later recorded on a tie; none → null. */
// Rule: PM-MNT-013
fun tenderSettingOn(settings: List<TenderSetting>, day: LocalDate): TenderSetting? =
    settings.filter { !it.effectiveFrom.isAfter(day) }.maxWithOrNull(compareBy<TenderSetting>({ it.effectiveFrom }, { it.recordedAt }))

/** How many more quotes an approval of [amountMinor] with [attached] quotes needs under [setting] — 0 when none (Rule: PM-MNT-013). */
// Rule: PM-MNT-013
fun quotesShort(amountMinor: Long, attached: Int, setting: TenderSetting?): Int =
    if (setting == null || amountMinor <= setting.thresholdMinor) 0 else maxOf(0, setting.quotesRequired - attached)

/** The approval's basis as canonical JSON — keys sorted, byte-stable — and its SHA-256. */
internal object TenderBasis {
    private val mapper = ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
    fun of(entranceId: UUID, workOrderId: UUID, a: TenderApproval, chosen: Quote, quotes: List<Quote>, setting: TenderSetting?): String = mapper.writeValueAsString(
        sortedMapOf(
            "rule" to "PM-MNT-013", "entranceId" to entranceId.toString(), "workOrderId" to workOrderId.toString(), "body" to a.body.name,
            "decisionRef" to a.decisionRef, "decisionDocumentId" to a.decisionDocumentId?.toString(), "approvedOn" to a.approvedOn.toString(),
            "quoteId" to chosen.quoteId.toString(), "amountMinor" to chosen.amountMinor, "quoteIds" to quotes.map { it.quoteId.toString() }.sorted(),
            "settingId" to setting?.settingId?.toString(), "thresholdMinor" to setting?.thresholdMinor, "quotesRequired" to setting?.quotesRequired,
        ),
    )
    fun hash(basis: String): String = MessageDigest.getInstance("SHA-256").digest(basis.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

// Rule: PM-SEC-010
internal val CONTRACTOR_OF_QUOTE = PersonalField("maintenance.work_quote.contractor")

/** The module's tender tables, added to and read; all append-only — the database sees to that. */
@Repository
class TenderStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    fun addSetting(entranceId: UUID, s: TenderSetting, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.tender_setting (id, entrance_id, effective_from, threshold_minor, quotes_required, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?)")
            .params(s.settingId, entranceId, s.effectiveFrom, s.thresholdMinor, s.quotesRequired, Timestamp.from(s.recordedAt), actedBy).update()
    }

    fun settings(entranceId: UUID): List<TenderSetting> =
        jdbc.sql("SELECT id, effective_from, threshold_minor, quotes_required, recorded_at FROM maintenance.tender_setting WHERE entrance_id = ? ORDER BY effective_from, recorded_at")
            .param(entranceId).query { rs, _ ->
                TenderSetting(rs.getObject("id", UUID::class.java), rs.getObject("effective_from", LocalDate::class.java), rs.getLong("threshold_minor"), rs.getInt("quotes_required"), rs.getTimestamp("recorded_at").toInstant())
            }.list()

    // Rule: PM-SEC-010
    fun addQuote(entranceId: UUID, workOrderId: UUID, q: Quote, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.work_quote (id, work_order_id, entrance_id, contractor_sealed, amount_minor, document_id, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
            .params(q.quoteId, workOrderId, entranceId, cipher.seal(entranceId, CONTRACTOR_OF_QUOTE, q.contractor), q.amountMinor, q.documentId, Timestamp.from(q.recordedAt), actedBy).update()
    }

    fun quotes(entranceId: UUID, workOrderId: UUID): List<Quote> =
        jdbc.sql("SELECT id, contractor, contractor_sealed, amount_minor, document_id, recorded_at FROM maintenance.work_quote WHERE entrance_id = ? AND work_order_id = ? ORDER BY amount_minor, recorded_at, id")
            .params(entranceId, workOrderId).query { rs, _ ->
                Quote(rs.getObject("id", UUID::class.java), rs.personal(cipher, entranceId, CONTRACTOR_OF_QUOTE)!!, rs.getLong("amount_minor"), rs.getObject("document_id", UUID::class.java), rs.getTimestamp("recorded_at").toInstant())
            }.list()

    fun approve(entranceId: UUID, workOrderId: UUID, a: TenderApproval, basis: String, actedBy: UUID?) {
        jdbc.sql(
            "INSERT INTO maintenance.tender_approval (work_order_id, entrance_id, body, decision_ref, decision_document_id, quote_id, approved_on, quotes_attached, setting_id, " +
                "basis, basis_hash, law_version, engine_version, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(
            workOrderId, entranceId, a.body.name, a.decisionRef, a.decisionDocumentId, a.quoteId, a.approvedOn, a.quotesAttached, a.settingId,
            basis, a.basisHash, a.lawVersion, a.engineVersion, Timestamp.from(a.recordedAt), actedBy,
        ).update()
    }

    fun approval(entranceId: UUID, workOrderId: UUID): TenderApproval? =
        jdbc.sql(
            "SELECT body, decision_ref, decision_document_id, quote_id, approved_on, quotes_attached, setting_id, basis_hash, law_version, engine_version, recorded_at " +
                "FROM maintenance.tender_approval WHERE entrance_id = ? AND work_order_id = ?",
        ).params(entranceId, workOrderId).query { rs, _ ->
            TenderApproval(
                ApprovingBody.valueOf(rs.getString("body")), rs.getString("decision_ref"), rs.getObject("decision_document_id", UUID::class.java),
                rs.getObject("quote_id", UUID::class.java), rs.getObject("approved_on", LocalDate::class.java), rs.getInt("quotes_attached"),
                rs.getObject("setting_id", UUID::class.java), rs.getString("basis_hash"), rs.getString("law_version"), rs.getString("engine_version"),
                rs.getTimestamp("recorded_at").toInstant(),
            )
        }.optional().orElse(null)
}

/**
 * Tendering on an entrance's work orders (MNT-10, Rule: PM-MNT-013): quotes attached to an order — the contractor, the
 * amount in EUR minor units, the evidence document — compared from the lowest up, and one approval recorded, by the
 * general assembly's decision (read through its published port, ADR-003) or the board's. Above the entrance's own
 * threshold an approval needs the entrance's own number of quotes; both are a dated setting of the entrance — practice,
 * not statute, so neither is a legal number and neither lives in zues.law; with no setting in force no minimum applies.
 * Recorded by the manager and the board, read by them and the controller — the work orders' access, no line of its own.
 * The rule is scoped PMC; nothing in it is commercial, so it serves BOTH modes.
 */
@Service
class Tenders(
    private val store: TenderStore, private val orders: WorkOrderStore, private val decisions: GaDecisions,
    private val documents: Documents, private val policy: Policy, private val clock: Clock,
) {

    // Rule: PM-MNT-013
    @Transactional
    fun recordSetting(by: Asking, entranceId: UUID, r: RecordTenderSetting): TenderSetting {
        gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val from = requireNotNull(r.effectiveFrom) { "the day the setting takes effect is required (PM-MNT-013)" }
        val threshold = requireNotNull(r.thresholdMinor) { "the amount above which quotes are needed, in EUR minor units, is required (PM-MNT-013)" }
        require(threshold >= 0) { "the threshold is an amount in EUR minor units, from 0 (PM-MNT-013)" }
        val required = requireNotNull(r.quotesRequired) { "the number of quotes needed above the threshold is required (PM-MNT-013)" }
        require(required in 1..100) { "the number of quotes is a whole number, from 1 (PM-MNT-013)" }   // not-legal: 100 bounds the input
        val setting = TenderSetting(UUID.randomUUID(), from, threshold, required, now())
        store.addSetting(entranceId, setting, by.party)
        return setting
    }

    // Rule: PM-MNT-013
    @Transactional(readOnly = true)
    fun settings(by: Asking, entranceId: UUID): List<TenderSetting> {
        gate(by, Action.READ_WORK_ORDERS, entranceId)
        return store.settings(entranceId)
    }

    // Rule: PM-MNT-013
    @Transactional
    fun attach(by: Asking, entranceId: UUID, workOrderId: UUID, q: AttachQuote): Tender {
        gate(by, Action.RECORD_WORK_ORDER, entranceId)
        order(entranceId, workOrderId)
        check(store.approval(entranceId, workOrderId) == null) { "the tender of work order $workOrderId is approved: no quote is added after (PM-MNT-013)" }
        val contractor = q.contractor.orEmpty().filterNot { it.isISOControl() }.trim()
        require(contractor.isNotEmpty() && contractor.length <= 200) { "the contractor who quotes is named, in at most 200 characters (PM-MNT-013)" }   // not-legal: a column width
        val amount = requireNotNull(q.amountMinor) { "the quote's amount, in EUR minor units, is required (PM-MNT-013, PM-FEE-016)" }
        require(amount > 0) { "a quote's amount is more than 0 EUR minor units (PM-MNT-013)" }
        val documentId = requireNotNull(q.documentId) { "a quote is attached as its evidence document (PM-MNT-013)" }
        documents.find(entranceId, documentId) ?: throw NoSuchElementException("no document $documentId in entrance $entranceId")
        store.addQuote(entranceId, workOrderId, Quote(UUID.randomUUID(), contractor, amount, documentId, now()), by.party)
        return tender(entranceId, workOrderId, today())
    }

    // Rule: PM-MNT-013
    @Transactional(readOnly = true)
    fun tender(by: Asking, entranceId: UUID, workOrderId: UUID): Tender {
        val today = gate(by, Action.READ_WORK_ORDERS, entranceId)
        order(entranceId, workOrderId)
        return tender(entranceId, workOrderId, today)
    }

    /**
     * The tender is approved, once (Rule: PM-MNT-013): by the general assembly — its decision passed — or by the board —
     * its decision's reference and the evidence document of its minutes, and only for works the assembly does not decide
     * (those under its standing authorisation) — choosing one of the order's quotes. Above the
     * threshold of the setting in force today in Sofia, refused unless at least its number of quotes is attached.
     */
    // Rule: PM-MNT-013
    @Transactional
    fun approve(by: Asking, entranceId: UUID, workOrderId: UUID, a: ApproveTender): Tender {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val order = order(entranceId, workOrderId)
        val body = requireNotNull(a.body) { "the approving body is required: ${ApprovingBody.entries} (PM-MNT-013)" }
        // the board approves only works the assembly does not decide: those taken under its standing authorisation (PM-MNT-003)
        require(body == ApprovingBody.GENERAL_ASSEMBLY || order.route.approval == Approval.STANDING_AUTHORISATION) {
            "works of class ${order.workClass} are decided by the general assembly: the board does not approve their tender (PM-MNT-013, PM-MNT-002)"
        }
        val ref = a.decisionRef?.filterNot { it.isISOControl() }?.trim().orEmpty()
        require(ref.isNotEmpty() && ref.length <= 100) { "the approving decision is named by its reference, in at most 100 characters (PM-MNT-013)" }   // not-legal: a column width
        when (body) {
            ApprovingBody.GENERAL_ASSEMBLY -> require(decisions.passed(entranceId, ref)) { "decision $ref is no decision the entrance's general assembly passed (PM-MNT-013)" }
            ApprovingBody.BOARD -> {
                val doc = requireNotNull(a.decisionDocumentId) { "the board's decision is attached as the evidence document of its minutes (PM-MNT-013)" }
                documents.find(entranceId, doc) ?: throw NoSuchElementException("no document $doc in entrance $entranceId")
            }
        }
        val quotes = store.quotes(entranceId, workOrderId)
        val quoteId = requireNotNull(a.quoteId) { "the approval chooses one of the order's quotes (PM-MNT-013)" }
        val chosen = quotes.firstOrNull { it.quoteId == quoteId } ?: throw NoSuchElementException("no quote $quoteId on work order $workOrderId")
        val setting = tenderSettingOn(store.settings(entranceId), today)
        val short = quotesShort(chosen.amountMinor, quotes.size, setting)
        if (short > 0) {
            throw TooFewQuotes("an approval of ${chosen.amountMinor} EUR minor units, above the entrance's threshold of ${setting!!.thresholdMinor}, needs ${setting.quotesRequired} quotes: ${quotes.size} attached (PM-MNT-013)")
        }
        val draft = TenderApproval(
            body, ref, if (body == ApprovingBody.BOARD) a.decisionDocumentId else null, quoteId, today, quotes.size, setting?.settingId, "", CATALOGUE_VERSION, ENGINE_VERSION, now(),
        )
        val basis = TenderBasis.of(entranceId, workOrderId, draft, chosen, quotes, setting)
        try {
            store.approve(entranceId, workOrderId, draft.copy(basisHash = TenderBasis.hash(basis)), basis, by.party)
        } catch (e: DuplicateKeyException) {
            throw IllegalStateException("the tender of work order $workOrderId is already approved (PM-MNT-013)")
        }
        return tender(entranceId, workOrderId, today)
    }

    private fun tender(entranceId: UUID, workOrderId: UUID, today: LocalDate): Tender {
        val quotes = store.quotes(entranceId, workOrderId)
        val setting = tenderSettingOn(store.settings(entranceId), today)
        val lowest = quotes.firstOrNull()
        return Tender(workOrderId, quotes, setting, lowest?.quoteId, lowest?.let { quotesShort(it.amountMinor, quotes.size, setting) } ?: (setting?.quotesRequired ?: 0), store.approval(entranceId, workOrderId))
    }

    private fun order(entranceId: UUID, workOrderId: UUID): WorkOrder =
        orders.orders(entranceId).singleOrNull { it.workOrderId == workOrderId } ?: throw NoSuchElementException("no work order $workOrderId in entrance $entranceId")

    /** Today in Sofia when the policy allows; otherwise refused. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = today()
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return today
    }

    private fun today(): LocalDate = LocalDate.parse(toSofiaDate(clock.instant()))

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
