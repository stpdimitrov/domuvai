package zues.app.intake

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import java.util.UUID

/**
 * The firm's fee sheet plus the tariff it was built on. The dry-run recomputes and compares; it
 * stores nothing (persistence — the import record, commit and revert — is a later slice).
 *
 * [mapping] is the **confirmed** column → field mapping (ADR-012): supply it and the sheet is read
 * through it, so a layout the profiler cannot recognise parses once a human has confirmed it; omit it
 * and the profiler proposes one from the header, which is the standard-layout path. Confirm a proposal
 * with `POST …/fee-sheet/profile` first.
 */
data class FeeSheetDryRunRequest(
    val period: String,          // YYYY-MM
    val legalDate: String,       // the date the law is read at (PM-SYS-002)
    val businessMultiplier: Int? = null,
    val lines: List<TariffInput>,
    val csv: String,
    val mapping: Map<String, IntakeField>? = null,
    val businessMultiplierDecisionId: String? = null,   // the reasoned GA decision that chose the multiple (PM-FEE-010)
)

/** Just the sheet: the profiler reads its header row and proposes a column → field mapping to confirm. */
data class ProfileRequest(val csv: String)

/**
 * Intake's edge for Gate 1: does our engine reproduce the firm's spreadsheet to the cent? Owns no
 * rules — it enforces ORG and FEE on the way in (ADR-003).
 */
@RestController
@RequestMapping("/api/intake/entrances/{entranceId}/fee-sheet")
class IntakeController(
    private val guard: ImportGuard,
    private val who: WhoAsks,
    private val reproductions: FeeSheetReproductions,
    private val goLive: GoLiveGate,
) {

    /**
     * Propose a column → field mapping for a sheet's header (ADR-012, STAGE1-ADDENDUM §1): the caller
     * reviews it, corrects an unmapped or mis-guessed column, and returns the confirmed mapping on the
     * dry-run/record/commit. The entrance scopes the workflow; the proposal is a pure function of the
     * header, so nothing is stored and nothing is adopted here.
     */
    @PostMapping("/profile")
    fun profile(@PathVariable entranceId: UUID, @RequestBody request: ProfileRequest, signedIn: JwtAuthenticationToken?): ProposedMapping {
        guard.allowed(entranceId, who.of(signedIn))                               // the import's first step: the same people (PM-BOOK-005)
        return MappingProfiler.profile(headerColumns(request.csv))
    }

    @PostMapping("/dry-run")
    fun dryRun(@PathVariable entranceId: UUID, @RequestBody request: FeeSheetDryRunRequest, signedIn: JwtAuthenticationToken?): DryRunReport {
        guard.allowed(entranceId, who.of(signedIn))
        return IntakeDryRun.of(
            entranceId = entranceId.toString(),
            period = request.period,
            legalDate = request.legalDate,
            businessMultiplier = request.businessMultiplier,
            lines = request.lines,
            sheet = FeeSheet.parse(request.csv, request.mapping),
            businessMultiplierDecisionId = request.businessMultiplierDecisionId,   // Rule: PM-FEE-010
        )
    }

    /**
     * The go-live reproduction (ADR-012 §7): the dry-run, unchanged and on the same input, its answer appended as evidence
     * with the sheet's hash, who and when, and the versions it ran under — pass or fail. Gated as the dry-run is.
     */
    // Rule: PM-FEE-014
    @PostMapping("/reproductions")
    @ResponseStatus(HttpStatus.CREATED)
    fun reproduce(@PathVariable entranceId: UUID, @RequestBody request: FeeSheetDryRunRequest, signedIn: JwtAuthenticationToken?): ReproductionRecord {
        val asking = who.of(signedIn)
        guard.allowed(entranceId, asking)
        return reproductions.record(entranceId, request, asking.party)
    }

    /** The entrance's recorded reproductions, newest first. Gated as the dry-run is. */
    // Rule: PM-FEE-014
    @GetMapping("/reproductions")
    fun listReproductions(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<ReproductionRecord> {
        guard.allowed(entranceId, who.of(signedIn))
        return reproductions.list(entranceId)
    }

    /** Whether real billing is open for the entrance, as the gate itself answers (ADR-012 §7). Gated as the dry-run is. */
    // Rule: PM-FEE-014
    @GetMapping("/go-live")
    fun goLiveVerdict(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): GoLiveVerdict {
        guard.allowed(entranceId, who.of(signedIn))
        return goLive.verdict(entranceId)
    }

    /** The header row's columns, trimmed — an empty sheet yields no columns, so every required field is missing. */
    private fun headerColumns(csv: String): List<String> =
        csv.trim().lines().firstOrNull()?.split(",")?.map { it.trim() } ?: emptyList()

    /** A malformed tariff — an unknown cost stream, allocation key or named cost — is the caller's error. */
    @ExceptionHandler(IllegalArgumentException::class, IllegalStateException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid dry-run request"))

    /** Not the manager or the board of the entrance → 403, naming the rule. */
    @ExceptionHandler(ImportForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: ImportForbidden): Map<String, String> = mapOf("error" to "an entrance's book is entered by its manager or its board", "rule" to e.ruleId)
}
