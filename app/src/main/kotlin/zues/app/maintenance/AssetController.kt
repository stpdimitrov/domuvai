package zues.app.maintenance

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
import zues.app.policy.WhoIsAsking
import java.util.UUID

/** An entrance's asset register. Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/maintenance/entrances/{entranceId}/assets")
class AssetController(private val assets: Assets, private val who: WhoIsAsking) {

    // Rule: PM-MNT-006, PM-MNT-007, PM-MNT-008, PM-MNT-009, PM-MNT-010
    @GetMapping
    fun register(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): AssetRegister = assets.register(who.of(signedIn), entranceId)

    // Rule: PM-MNT-008, PM-MNT-009, PM-MNT-010, PM-SEC-009
    @PostMapping
    fun add(@PathVariable entranceId: UUID, @RequestBody asset: RegisterAsset, signedIn: JwtAuthenticationToken?): AssetStanding =
        assets.register(who.of(signedIn), entranceId, asset)

    // Rule: PM-MNT-010
    @PostMapping("/profile")
    fun profile(@PathVariable entranceId: UUID, @RequestBody profile: RecordFeatureProfile, signedIn: JwtAuthenticationToken?): AssetRegister =
        assets.profile(who.of(signedIn), entranceId, profile)

    // Rule: PM-MNT-007
    @PostMapping("/{assetId}/contracts")
    fun contract(@PathVariable entranceId: UUID, @PathVariable assetId: UUID, @RequestBody contract: RecordServiceContract, signedIn: JwtAuthenticationToken?): AssetStanding =
        assets.contract(who.of(signedIn), entranceId, assetId, contract)

    // Rule: PM-MNT-006, PM-MNT-007, PM-MNT-008, PM-MNT-009
    @PostMapping("/{assetId}/inspections")
    fun inspect(@PathVariable entranceId: UUID, @PathVariable assetId: UUID, @RequestBody inspection: RecordInspection, signedIn: JwtAuthenticationToken?): AssetStanding =
        assets.inspect(who.of(signedIn), entranceId, assetId, inspection)

    @ExceptionHandler(WorkOrderForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: WorkOrderForbidden): Map<String, String> = mapOf("error" to "recorded by the entrance's manager and board, read by them and its controller", "rule" to e.ruleId)

    @ExceptionHandler(SurveillanceRefused::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: SurveillanceRefused): Map<String, String> = mapOf("error" to (e.message ?: "conflict"), "rule" to "PM-SEC-009")

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
