package zues.app.intake

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * One recorded go-live reproduction (ADR-012 §7): the sheet's hash, the dry-run's whole report, who and when, and the
 * basis, catalogue and engine versions it ran under. A run that did not reproduce is kept as well — it is evidence.
 */
data class ReproductionRecord(
    val id: UUID,
    val entranceId: UUID,
    val sheetSha256: String,
    val period: String,
    val legalDate: String,
    val report: DryRunReport,
    /** the sign-in's party; none only with sign-in switched off */
    val recordedBy: UUID?,
    val recordedAt: Instant,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

/**
 * The go-live reproduction of a real fee sheet (ADR-012 §7): the dry-run runs unchanged — [IntakeDryRun], the same
 * input the stateless path takes — and its answer is appended, pass or fail. Nothing here is ever updated or removed;
 * the database refuses it (PM-SEC-004).
 */
@Service
class FeeSheetReproductions(private val jdbc: JdbcClient, private val json: ObjectMapper, private val clock: Clock) {

    /** A malformed tariff throws (400) before anything is stored, as in the dry-run; a sheet that does not reproduce is recorded. */
    // Rule: PM-FEE-014
    @Transactional
    fun record(entranceId: UUID, request: FeeSheetDryRunRequest, recordedBy: UUID?): ReproductionRecord {
        val legalDate = runCatching { LocalDate.parse(request.legalDate) }.getOrElse { throw IllegalArgumentException("legalDate is a date, YYYY-MM-DD") }
        val report = IntakeDryRun.of(
            entranceId = entranceId.toString(),
            period = request.period,
            legalDate = request.legalDate,
            businessMultiplier = request.businessMultiplier,
            lines = request.lines,
            sheet = FeeSheet.parse(request.csv, request.mapping),
            businessMultiplierDecisionId = request.businessMultiplierDecisionId,   // Rule: PM-FEE-010
        )
        val sheetSha = ReproductionBasis.sha256(request.csv)
        val basis = ReproductionBasis.of(entranceId, request, sheetSha)
        val record = ReproductionRecord(
            UUID.randomUUID(), entranceId, sheetSha, request.period, legalDate.toString(), report,
            recordedBy, clock.instant(), ReproductionBasis.sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION,
        )
        jdbc.sql(
            "INSERT INTO intake.fee_sheet_reproduction (id, entrance_id, sheet_sha256, period, legal_date, rows_parsed, matched, differing, " +
                "reproduced, report, recorded_by, recorded_at, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?::json, ?, ?, ?)",
        ).params(
            record.id, entranceId, sheetSha, record.period, legalDate, report.rowsParsed, report.matched, report.differing,
            report.reproduced, json.writeValueAsString(report), recordedBy, Timestamp.from(record.recordedAt), basis, record.basisHash,
            record.lawVersion, record.engineVersion,
        ).update()
        return record
    }

    /** The entrance's reproductions, newest first. */
    // Rule: PM-FEE-014
    @Transactional(readOnly = true)
    fun list(entranceId: UUID): List<ReproductionRecord> =
        jdbc.sql(
            "SELECT id, entrance_id, sheet_sha256, period, legal_date, report, recorded_by, recorded_at, basis_hash, law_version, engine_version " +
                "FROM intake.fee_sheet_reproduction WHERE entrance_id = ? ORDER BY recorded_at DESC, id DESC",
        ).param(entranceId).query { rs, _ ->
            ReproductionRecord(
                rs.getObject("id", UUID::class.java), rs.getObject("entrance_id", UUID::class.java), rs.getString("sheet_sha256"),
                rs.getString("period"), rs.getObject("legal_date", LocalDate::class.java).toString(),
                json.readValue(rs.getString("report"), DryRunReport::class.java), rs.getObject("recorded_by", UUID::class.java),
                rs.getTimestamp("recorded_at").toInstant(), rs.getString("basis_hash"), rs.getString("law_version"), rs.getString("engine_version"),
            )
        }.list()
}

/**
 * Intake's published answer to the go-live question (ADR-012 §7): has a real fee sheet of this entrance reproduced to
 * the cent through the dry-run? `money` will ask it before a real charge run; nothing enforces it yet. Read under the
 * caller's entrance scope: a scope that does not name the entrance sees no record, so the answer is `false` — closed.
 */
@Service
class GoLiveGate(private val jdbc: JdbcClient) {

    // Rule: PM-FEE-014
    @Transactional(readOnly = true)
    fun reproducedFor(entranceId: UUID): Boolean =
        jdbc.sql("SELECT EXISTS (SELECT 1 FROM intake.fee_sheet_reproduction WHERE entrance_id = ? AND reproduced)")
            .param(entranceId).query(Boolean::class.java).single()
}

/** A reproduction's basis — what it was run from, the sheet by its hash — as canonical JSON (keys sorted, byte-stable), and SHA-256. */
internal object ReproductionBasis {
    private val mapper = ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)

    fun of(entranceId: UUID, r: FeeSheetDryRunRequest, sheetSha256: String): String = mapper.writeValueAsString(
        sortedMapOf(
            "entranceId" to entranceId.toString(), "period" to r.period, "legalDate" to r.legalDate, "sheetSha256" to sheetSha256,
            "businessMultiplier" to r.businessMultiplier, "businessMultiplierDecisionId" to r.businessMultiplierDecisionId,
            "mapping" to r.mapping?.mapValues { it.value.name }?.toSortedMap(),
            "lines" to r.lines.map {
                sortedMapOf(
                    "stream" to it.stream, "key" to it.key, "decisionId" to it.decisionId, "rateMinor" to it.rateMinor,
                    "totalMinor" to it.totalMinor, "item" to it.item,
                )
            },
        ),
    )

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
