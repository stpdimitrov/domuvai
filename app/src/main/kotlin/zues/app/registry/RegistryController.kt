package zues.app.registry

import org.springframework.dao.DataIntegrityViolationException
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
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

/** A new building's [address], or the [condominiumId] of the building the entrance joins (PM-ORG-001). */
data class RegisterEntranceRequest(
    val address: String? = null,
    val label: String,
    val managementForm: String,
    val condominiumId: UUID? = null,
)

data class EntranceCreatedResponse(
    val entranceId: UUID,
    val condominiumId: UUID,
)

data class EntranceView(
    val id: UUID,
    val condominiumId: UUID,
    val label: String,
    val managementForm: String,
)

data class RegisterUnitsRequest(val units: List<NewUnitRequest>)

data class NewUnitRequest(
    val designation: String,
    val unitType: String,
    val areaM2: BigDecimal? = null,
    val idealParts: String? = null,  // exact decimal percent, e.g. "4.2000"; omit for every unit to derive from area (PM-ORG-003)
    val separateEntrance: Boolean = false,   // PM-ORG-009 — a separate street entrance
    val businessUse: Boolean = false,        // PM-FEE-010 — business or professional use; a fact apart from the entrance
)

data class UnitsCreatedResponse(val unitIds: List<UUID>)

data class UnitView(
    val id: UUID,
    val designation: String,
    val unitType: String,
    val areaM2: BigDecimal?,
    val idealParts: String,          // PM-ORG-002 — the exact decimal percent as stored, e.g. "33.3334"; a string, never a JSON number a client reads as a float (ADR-006)
    val separateEntrance: Boolean,
    val businessUse: Boolean,
    val idealPartsSource: String,    // PM-ORG-003 — DECLARED | DERIVED; a DERIVED value is shown with a warning
)

data class RegisterHouseholdRequest(val members: List<NewMemberRequest>)

data class NewMemberRequest(
    val isChildUnder6: Boolean = false,
    val validFrom: String? = null,   // ISO date; defaults to today
    val partyId: UUID? = null,       // PM-BOOK-002 — a registered party naming the resident; never a name or an ЕГН (PM-BOOK-011)
)

data class HouseholdRegisteredResponse(val memberIds: List<UUID>)

data class OwnerUserRightsRecordedResponse(val entryId: UUID)

data class TemporaryOccupantRecordedResponse(val entryId: UUID)

data class BirthMonthRecordedResponse(val entryId: UUID)

data class RegisterAnimalsRequest(val animals: List<NewAnimalRequest>)

data class NewAnimalRequest(
    val species: String,
    val vetPassportNo: String? = null,
    val validFrom: String? = null,
)

data class AnimalsRegisteredResponse(val animalIds: List<UUID>)

data class RegisterAbsencesRequest(val absences: List<NewAbsenceRequest>)

data class NewAbsenceRequest(
    val absentFrom: String,      // ISO date, inclusive
    val absentTo: String,        // ISO date, exclusive — the first day back
    val handedInOn: String? = null,   // ISO date the paper was handed in; none means today (PM-FEE-007)
)

data class AbsencesRegisteredResponse(val absenceIds: List<UUID>)

/** The day a resident or an animal left the unit, as declared — ISO date, the first day not there. */
data class EndStayRequest(val on: String)

data class StayEnded(val id: UUID, val validFrom: LocalDate, val validTo: LocalDate)

/**
 * The registry module's HTTP edge — entrances and their units. An entrance is registered by the administrator, and
 * listed to whoever holds a role in it; a unit, and who lives in it, is entered in the book by the manager or the
 * board, as the sign-in says who is asking; anybody else is a 403 (PM-SEC-001, PM-BOOK-005).
 */
@RestController
@RequestMapping("/api/registry/entrances")
class RegistryController(private val registrations: Registrations, private val book: BookEntries, private val who: WhoAsks) {

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun register(@RequestBody request: RegisterEntranceRequest, signedIn: JwtAuthenticationToken?): EntranceCreatedResponse {
        val created = registrations.entrance(
            RegisterEntrance(request.address, request.label, request.managementForm, request.condominiumId),
            who.of(signedIn),
        )
        return EntranceCreatedResponse(created.entranceId, created.condominiumId)
    }

    @GetMapping
    fun list(signedIn: JwtAuthenticationToken?): List<EntranceView> =
        registrations.entrances(who.of(signedIn)).map { EntranceView(it.id, it.condominiumId, it.label, it.managementForm) }

    @PostMapping("/{entranceId}/units")
    @ResponseStatus(HttpStatus.CREATED)
    fun registerUnits(
        @PathVariable entranceId: UUID,
        @RequestBody request: RegisterUnitsRequest,
        signedIn: JwtAuthenticationToken?,
    ): UnitsCreatedResponse {
        val ids = book.units(
            entranceId,
            request.units.map {
                RegisterUnit(it.designation, it.unitType, it.areaM2, it.idealParts, it.separateEntrance, it.businessUse)
            },
            who.of(signedIn),
        )
        return UnitsCreatedResponse(ids)
    }

    // Rule: PM-BOOK-002, PM-GA-009 — a member named by a registered party
    @PostMapping("/{entranceId}/units/{unitId}/household")
    @ResponseStatus(HttpStatus.CREATED)
    fun registerHousehold(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @RequestBody request: RegisterHouseholdRequest,
        signedIn: JwtAuthenticationToken?,
    ): HouseholdRegisteredResponse {
        val ids = book.household(
            entranceId,
            unitId,
            request.members.map { RegisterMember(it.isChildUnder6, it.validFrom, it.partyId) },
            who.of(signedIn),
        )
        return HouseholdRegisteredResponse(ids)
    }

    /** Rights a unit's owner and user agreed — a dated entry, never edited; a correction names the entry it replaces. */
    // Rule: PM-BOOK-002
    @PostMapping("/{entranceId}/units/{unitId}/owner-user-rights")
    @ResponseStatus(HttpStatus.CREATED)
    fun recordOwnerUserRights(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @RequestBody request: RecordOwnerUserRights,
        signedIn: JwtAuthenticationToken?,
    ): OwnerUserRightsRecordedResponse = OwnerUserRightsRecordedResponse(book.ownerUserRights(entranceId, unitId, request, who.of(signedIn)))

    /** A temporary occupant of a unit — a display name and the stay's days, never edited; a correction names the entry it replaces. */
    // Rule: PM-BOOK-002
    @PostMapping("/{entranceId}/units/{unitId}/temporary-occupants")
    @ResponseStatus(HttpStatus.CREATED)
    fun recordTemporaryOccupant(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @RequestBody request: RecordTemporaryOccupant,
        signedIn: JwtAuthenticationToken?,
    ): TemporaryOccupantRecordedResponse = TemporaryOccupantRecordedResponse(book.temporaryOccupant(entranceId, unitId, request, who.of(signedIn)))

    @PostMapping("/{entranceId}/units/{unitId}/animals")
    @ResponseStatus(HttpStatus.CREATED)
    fun registerAnimals(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @RequestBody request: RegisterAnimalsRequest,
        signedIn: JwtAuthenticationToken?,
    ): AnimalsRegisteredResponse {
        val ids = book.animals(
            entranceId,
            unitId,
            request.animals.map { RegisterAnimal(it.species, it.vetPassportNo, it.validFrom) },
            who.of(signedIn),
        )
        return AnimalsRegisteredResponse(ids)
    }

    @PostMapping("/{entranceId}/units/{unitId}/absences")
    @ResponseStatus(HttpStatus.CREATED)
    fun registerAbsences(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @RequestBody request: RegisterAbsencesRequest,
        signedIn: JwtAuthenticationToken?,
    ): AbsencesRegisteredResponse {
        val ids = book.absences(
            entranceId,
            unitId,
            request.absences.map { RegisterAbsence(it.absentFrom, it.absentTo, it.handedInOn) },
            who.of(signedIn),
        )
        return AbsencesRegisteredResponse(ids)
    }

    @PostMapping("/{entranceId}/units/{unitId}/household/{memberId}/end")
    fun endHouseholdStay(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @PathVariable memberId: UUID,
        @RequestBody request: EndStayRequest,
        signedIn: JwtAuthenticationToken?,
    ): StayEnded =
        book.endHouseholdStay(entranceId, unitId, memberId, request.on, who.of(signedIn))

    @PostMapping("/{entranceId}/units/{unitId}/household/{memberId}/birth-month")
    @ResponseStatus(HttpStatus.CREATED)
    fun recordBirthMonth(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @PathVariable memberId: UUID,
        @RequestBody request: RecordBirthMonth,
        signedIn: JwtAuthenticationToken?,
    ): BirthMonthRecordedResponse = BirthMonthRecordedResponse(book.birthMonth(entranceId, unitId, memberId, request, who.of(signedIn)))

    @PostMapping("/{entranceId}/units/{unitId}/animals/{animalId}/end")
    fun endAnimalStay(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @PathVariable animalId: UUID,
        @RequestBody request: EndStayRequest,
        signedIn: JwtAuthenticationToken?,
    ): StayEnded =
        book.endAnimalStay(entranceId, unitId, animalId, request.on, who.of(signedIn))

    // Rule: PM-ORG-002
    @GetMapping("/{entranceId}/units")
    fun listUnits(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<UnitView> =
        book.listUnits(entranceId, who.of(signedIn)).map {
            UnitView(it.id, it.designation, it.unitType, it.areaM2, it.idealPartsPct.toPlainString(), it.separateEntrance, it.businessUse, it.idealPartsSource)
        }

    /**
     * Ideal parts that do not sum to 100%, or a malformed value, are a bad request (PM-ORG-002); so
     * are a malformed date and a move-out not after the move-in.
     */
    @ExceptionHandler(IllegalStateException::class, IllegalArgumentException::class, DateTimeParseException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    /** A unit set aimed at an entrance that does not exist. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A label its building already uses for another entrance, or a designation its entrance already has. */
    @ExceptionHandler(DataIntegrityViolationException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onIntegrity(e: DataIntegrityViolationException): Map<String, String> =
        mapOf("error" to "already registered: an entrance label repeats in its building, or a unit designation in its entrance")
}
