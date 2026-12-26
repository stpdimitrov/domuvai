package zues.app.identity_org

import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.kernel.Language
import java.util.UUID

/** In which language to generate the agreement: Bulgarian, the statutory language, by default (PM-SYS-003). */
data class GenerateAgreementDocument(val language: Language? = null)

/**
 * The owners' association's founding agreement (PM-GOV-011, PM-GOV-013): recorded by the deployment's administrator,
 * as a mandate is; read, as stored, by whoever reads the mandates. Anybody else is a 403.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/association")
class AssociationController(private val associations: Associations, private val generation: AssociationAgreementGeneration, private val who: WhoAsks) {

    /** The agreement's document, generated from the stored agreement in Bulgarian and kept as evidence with its hash: 201 when stored now, 200 when it already was. */
    // Rule: PM-GOV-013
    // Rule: PM-SYS-003
    @PostMapping("/document")
    fun generate(@PathVariable entranceId: UUID, @RequestBody(required = false) request: GenerateAgreementDocument?, signedIn: JwtAuthenticationToken?): ResponseEntity<GeneratedAgreement> =
        generation.generate(who.of(signedIn), entranceId, request?.language).let { ResponseEntity.status(if (it.stored) HttpStatus.CREATED else HttpStatus.OK).body(it) }


    // Rule: PM-GOV-011
    // Rule: PM-GOV-013
    @PostMapping
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordAssociation, signedIn: JwtAuthenticationToken?): AssociationAgreement =
        when (val answer = associations.record(who.of(signedIn), entranceId, request)) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw MandateAdministrationForbidden(answer.ruleId)
        }

    /** The association's BULSTAT registration, recorded after its agreement; a correction supersedes the last. */
    // Rule: PM-REG-005
    @PostMapping("/bulstat")
    fun recordBulstat(@PathVariable entranceId: UUID, @RequestBody request: RecordAssociationBulstat, signedIn: JwtAuthenticationToken?): AssociationBulstat =
        when (val answer = associations.recordBulstat(who.of(signedIn), entranceId, request)) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw MandateAdministrationForbidden(answer.ruleId)
        }

    /** The agreement as stored, with its BULSTAT registration and grant-applicant standing; 204 where none is recorded. */
    // Rule: PM-GOV-013
    // Rule: PM-REG-005
    @GetMapping
    fun read(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): ResponseEntity<AssociationAgreement> =
        when (val answer = associations.read(who.of(signedIn), entranceId)) {
            is MandateAnswer.Done -> answer.value?.let { ResponseEntity.ok(it) } ?: ResponseEntity.noContent().build()
            is MandateAnswer.Refused -> throw MandatesReadForbidden(answer.ruleId)
        }

    /** The founders hold less than the threshold, or units that cannot be weighed → 422 naming the rule; nothing is stored. */
    // Rule: PM-GOV-011
    @ExceptionHandler(FoundingThresholdNotReached::class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    fun onShort(e: FoundingThresholdNotReached): Map<String, String> = mapOf("error" to (e.message ?: "founding threshold not reached"), "rule" to "PM-GOV-011")

    /** Not an entrance an association manages, its agreement already recorded, or a BULSTAT with no agreement → 409; nothing is stored. */
    @ExceptionHandler(AssociationNotRecordable::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: AssociationNotRecordable): Map<String, String> = mapOf("error" to (e.message ?: "not recordable"), "rule" to e.ruleId)

    /** A second agreement recorded at the same moment: the entrance's one agreement stands → 409, nothing more stored. */
    @ExceptionHandler(DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onRace(e: DuplicateKeyException): Map<String, String> = mapOf("error" to "the entrance's association agreement is already recorded", "rule" to "PM-GOV-013")

    /** The stored agreement lacks a field the rule says it records → 409 naming the fields; no document generated. */
    // Rule: PM-GOV-013
    @ExceptionHandler(AssociationAgreementIncomplete::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onIncomplete(e: AssociationAgreementIncomplete): Map<String, Any> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-GOV-013", "missing" to e.missing)

    @ExceptionHandler(AgreementGenerationRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onGenerationRefused(e: AgreementGenerationRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(MandateAdministrationForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: MandateAdministrationForbidden): Map<String, String> = mapOf("error" to "an association's agreement is recorded by the deployment's administrator", "rule" to e.ruleId)

    @ExceptionHandler(MandatesReadForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onReadForbidden(e: MandatesReadForbidden): Map<String, String> =
        mapOf("error" to "the association's agreement is read by whoever reads the entrance's mandates", "rule" to e.ruleId)

    /** No such entrance → 404, said only to the administrator. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** Something the agreement lacks → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
