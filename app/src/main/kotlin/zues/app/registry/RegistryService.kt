package zues.app.registry

import org.springframework.context.ApplicationEventPublisher
import org.springframework.core.NestedExceptionUtils
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.EntranceKeys
import zues.app.RegisteredEntrances
import zues.kernel.IdealParts
import zues.kernel.toSofiaDate
import java.math.BigDecimal
import java.sql.SQLException
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * What the caller asks for. An entrance founds a new building at [address], or joins the existing
 * building [condominiumId] — one or the other (Rule: PM-ORG-001). [managementForm] is one of
 * [MANAGEMENT_FORMS] (PM-GOV-001); the database CHECK is the backstop.
 */
data class RegisterEntrance(
    val address: String?,
    val label: String,
    val managementForm: String,
    val condominiumId: UUID? = null,
)

/** What the caller gets back — the ids the two inserts produced. */
data class EntranceCreated(
    val entranceId: UUID,
    val condominiumId: UUID,
)

/**
 * One unit to register under an entrance. Ideal parts is an exact decimal percent string, or null
 * when the title deed does not state it — then the whole set's parts are derived (PM-ORG-003).
 */
data class RegisterUnit(
    val designation: String,
    val unitType: String,
    val areaM2: BigDecimal? = null,
    val idealParts: String?,
    val separateEntrance: Boolean = false,
    /** Rule: PM-FEE-010 — business or professional use, whether or not through a separate entrance (PM-ORG-009) */
    val businessUse: Boolean = false,
)

/**
 * One unit as a committed import delivers it (S-41b): the unit, and what the sheet said about its
 * household and owner. [occupants] are the persons the firm charged (PM-FEE-008); [childrenUnder6]
 * live there on top and are never charged (PM-FEE-005); [ownerName] is a name only (PM-BOOK-011).
 */
data class ImportedUnit(
    val unit: RegisterUnit,
    val occupants: Int = 0,
    val childrenUnder6: Int = 0,
    val ownerName: String? = null,
)

/**
 * One resident to register in a unit's household. `validFrom` defaults to today in Sofia (PM-SYS-004).
 * [partyId] names the resident by a party already registered — the name stays in `party` alone
 * (PM-BOOK-011); null enters a resident the headcount counts and nobody can name.
 */
data class RegisterMember(
    val isChildUnder6: Boolean = false,
    val validFrom: String? = null,
    val partyId: UUID? = null,
)

/** One animal to register in a unit. `validFrom` defaults to today in Sofia (PM-SYS-004). */
data class RegisterAnimal(
    val species: String,
    val vetPassportNo: String? = null,
    val validFrom: String? = null,
)

/**
 * One filed absence to record for a unit — a closed span `[absentFrom, absentTo)` of non-use
 * (Rule: PM-FEE-006/007). Both bounds are required. [handedInOn] is the day the paper declaration
 * was handed in, when that was before today; the day of entry is stamped by the system.
 */
data class RegisterAbsence(
    val absentFrom: String,
    val absentTo: String,
    val handedInOn: String? = null,
)

/**
 * The registry module's one public operation for the walking skeleton: create a
 * condominium and its first entrance, then raise [EntranceRegistered]. The insert and the
 * event share one transaction, so the outbox row cannot outlive a rolled-back write.
 */
@Service
class RegistryService(
    private val aggregates: JdbcAggregateTemplate,
    private val entrances: EntranceRepository,
    private val units: PropertyUnitRepository,
    private val household: HouseholdMemberRepository,
    private val titles: TitleRepository,
    private val parties: PartyRepository,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
    private val keys: EntranceKeys,
    private val identities: PartyIdentities,
    private val pets: AnimalRepository,
) : RegisteredEntrances {
    /** Every entrance the scope sees — at start, in a SYSTEM scope, all of them (the keyring's assertion 4, ADR-017 §2.4). */
    override fun ids(): List<UUID> = entrances.findAll().map { it.id }

    /**
     * Writes the entrance [entranceId] and, for a new building, its building. Under row-level security (REG-13) the
     * building is reached only through an entrance the scope names, so the caller runs this in [entranceId]'s scope —
     * or a SYSTEM one — and the entrance is written first: the building is then seen and written through it.
     */
    // Rule: PM-PMC-007
    // Rule: PM-SEC-001
    @Transactional
    fun registerEntrance(command: RegisterEntrance, entranceId: UUID = UUID.randomUUID()): EntranceCreated {
        // Rule: PM-ORG-001 — a building's entrances may each run their own assembly, manager and
        // accounts, so a second entrance joins its building instead of founding another; each
        // entrance stays its own isolation unit (ADR-005) with its own 100% of ideal parts.
        require((command.address == null) != (command.condominiumId == null)) {
            "give a new building's address or an existing building's condominiumId — one of the two"
        }
        // Rule: PM-GOV-001 — any other form is refused before anything is written.
        require(command.managementForm in MANAGEMENT_FORMS) {
            "PM-GOV-001: managementForm must be one of ${MANAGEMENT_FORMS.joinToString()}"
        }
        val condominiumId = command.condominiumId ?: UUID.randomUUID()
        // the entrance's foreign key to its building is checked at commit (V202612251138), so the entrance goes first
        val entrance = aggregates.insert(Entrance(entranceId, condominiumId, command.label, command.managementForm))
        if (command.condominiumId == null) {
            aggregates.insert(Condominium(condominiumId, command.address!!))
        } else if (!aggregates.existsById(condominiumId, Condominium::class.java)) {
            throw NoSuchElementException("no building $condominiumId")   // the transaction, and the entrance, roll back
        }
        // Rule: PM-SEC-010 — its KEK and wrapped DEK in the same transaction: no entrance is ever without its key (ADR-017 §2.4)
        keys.provision(entrance.id)
        events.publishEvent(EntranceRegistered(entrance.id, condominiumId, clock.instant()))
        return EntranceCreated(entrance.id, condominiumId)
    }

    @Transactional(readOnly = true)
    fun listEntrances(): List<Entrance> = entrances.findAll()

    /**
     * Register the complete set of units for an entrance. Rule: PM-ORG-002 — their ideal
     * parts must sum to 100%, checked here before the writes and again by the deferred DB
     * trigger at commit. The whole set is inserted in one transaction so a mid-set state
     * that does not yet sum to 100% never has to be valid.
     */
    @Transactional
    fun registerUnits(entranceId: UUID, commands: List<RegisterUnit>): List<UUID> {
        if (!entrances.existsById(entranceId)) {
            throw NoSuchElementException("no entrance $entranceId")
        }
        entrances.lockById(entranceId)   // a concurrent set for this entrance waits, then sees these units
        val (parts, source) = idealPartsFor(entranceId, commands)
        return commands.mapIndexed { i, command ->
            aggregates.insert(
                PropertyUnit(
                    id = UUID.randomUUID(),
                    entranceId = entranceId,
                    designation = command.designation,
                    unitType = command.unitType,
                    areaM2 = command.areaM2,
                    idealPartsPct = UnitValidation.toColumn(parts[i]),
                    separateEntrance = command.separateEntrance,
                    businessUse = command.businessUse,
                    idealPartsSource = source.name,
                ),
            ).id
        }
    }

    /**
     * The set's ideal parts: as the title deeds declare them (PM-ORG-002), or — when no unit's deed
     * states them — derived from the built-up area ratio and marked DERIVED (Rule: PM-ORG-003). The
     * derivation covers a whole entrance at once: a set mixing declared and missing parts, a set
     * added to an entrance that already has units, or a unit without its area is refused, because
     * no rule says how declared and derived shares combine.
     */
    private fun idealPartsFor(entranceId: UUID, commands: List<RegisterUnit>): Pair<List<IdealParts>, IdealPartsSource> {
        val declared = commands.mapNotNull { it.idealParts }
        if (declared.size == commands.size) {
            UnitValidation.requirePartsSumTo100(declared)
            return declared.map(IdealParts::of) to IdealPartsSource.DECLARED
        }
        require(declared.isEmpty()) {
            "ideal parts are declared for some units and missing for others; declare all, or none to derive them from area (PM-ORG-003)"
        }
        require(units.findByEntranceId(entranceId).isEmpty()) {
            "entrance $entranceId already has units; ideal parts are derived for a whole entrance at once (PM-ORG-003)"
        }
        val areas = commands.map {
            requireNotNull(it.areaM2) { "unit ${it.designation} has no area; ideal parts cannot be derived without it (PM-ORG-003)" }
        }
        return IdealPartsDerivation.byArea(areas) to IdealPartsSource.DERIVED
    }

    @Transactional(readOnly = true)
    fun listUnits(entranceId: UUID): List<PropertyUnit> = units.findByEntranceId(entranceId)

    /**
     * Adopt the units of a committed fee-sheet import into the book, each stamped with its
     * [importId] so the whole import is revertible as a unit (STAGE1-ADDENDUM §1, step 6). The
     * same PM-ORG-002 invariant registerUnits enforces applies: the set must sum to 100%, checked
     * here and again by the deferred DB trigger at commit. Idempotent on [importId] — delivery of
     * ImportCommitted is at least once, so a redelivery adopts nothing twice. Called by the
     * registry's own event listener, never by intake directly (ADR-003; MODULE-TEMPLATE law 3).
     *
     * Each unit's household and owner come with it (S-41b), valid from [effectiveFrom] — the
     * import's legal date (PM-ORG-011) — and stamped with [importId] like the unit: household
     * members for the persons charged and the children on top (PM-BOOK-002), and a name-only party
     * holding an OWN title, share 1. Rows are never merged across units: two people share names.
     */
    @Transactional
    fun adoptImport(entranceId: UUID, importId: UUID, effectiveFrom: LocalDate, imported: List<ImportedUnit>): List<UUID> {
        if (!entrances.existsById(entranceId)) throw NoSuchElementException("no entrance $entranceId")
        entrances.lockById(entranceId)
        if (units.findByImportId(importId).isNotEmpty()) return emptyList()   // already adopted
        val importedParts = imported.map { requireNotNull(it.unit.idealParts) { "an imported unit carries its ideal parts" } }
        UnitValidation.requirePartsSumTo100(importedParts)
        return imported.mapIndexed { i, row ->
            val command = row.unit
            val unitId = aggregates.insert(
                PropertyUnit(
                    id = UUID.randomUUID(),
                    entranceId = entranceId,
                    designation = command.designation,
                    unitType = command.unitType,
                    areaM2 = command.areaM2,
                    idealPartsPct = UnitValidation.toColumn(IdealParts.of(importedParts[i])),
                    separateEntrance = command.separateEntrance,
                    businessUse = command.businessUse,
                    importId = importId,
                ),
            ).id
            val members = List(row.occupants) { false } + List(row.childrenUnder6) { true }
            members.forEach { child ->
                aggregates.insert(
                    HouseholdMember(
                        id = UUID.randomUUID(), entranceId = entranceId, unitId = unitId, partyId = null,
                        isChildUnder6 = child, validFrom = effectiveFrom, validTo = null, importId = importId,
                    ),
                )
            }
            row.ownerName?.let { name ->
                // Rule: PM-SEC-010 — the owner's name is stored sealed, under the entrance's key
                val partyId = identities.register(NewParty(UUID.randomUUID(), entranceId, name, importId = importId))
                aggregates.insert(
                    Title(
                        id = UUID.randomUUID(), entranceId = entranceId, unitId = unitId, partyId = partyId,
                        titleRole = TitleRole.OWN.name, share = BigDecimal.ONE, validFrom = effectiveFrom, validTo = null,
                        importId = importId,
                    ),
                )
            }
            unitId
        }
    }

    /**
     * Undo an import: drop every row that carried its [importId] (STAGE1-ADDENDUM §1) — the rows
     * that point at a unit first, then the units. A record added later and pointing at an imported
     * unit is not the import's to drop: the unit's delete then fails and nothing is removed. The same
     * holds for an imported party since named as the reader in the book's access log (PM-BOOK-007):
     * the log keeps its entries, so that party — and with it the import — stays.
     * The reaction to a revert calls this through [ImportSavepoint], in a savepoint, and reports a refusal.
     */
    @Transactional
    fun revertImport(importId: UUID) {
        household.deleteAll(household.findByImportId(importId))
        titles.deleteAll(titles.findByImportId(importId))
        parties.deleteAll(parties.findByImportId(importId))
        units.deleteAll(units.findByImportId(importId))
    }

    /**
     * Register residents in a unit's household — the headcount a per-person charge builds on
     * (Rule: PM-FEE-008). Children under six are flagged for separate treatment (Rule:
     * PM-FEE-005). The unit must exist and belong to the entrance. A member may be named by a registered
     * party, so the book names who lives there (Rule: PM-BOOK-002) and a household proxy can be checked
     * (Rule: PM-GA-009); an unknown party, a party named twice, or one already a member of the unit for an
     * overlapping stay refuses the whole list, nothing stored (#442).
     */
    // Rule: PM-BOOK-002, PM-BOOK-011
    @Transactional
    fun registerHousehold(entranceId: UUID, unitId: UUID, members: List<RegisterMember>): List<UUID> {
        // one answer whether the unit is missing or in another entrance: a manager here learns nothing of other entrances
        units.findById(unitId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no unit $unitId in entrance $entranceId")
        // Rule: PM-BOOK-002 — every named party is checked before any member is stored; one of another entrance is
        // answered as one unknown, so an id from elsewhere tells nothing (Rule: PM-ORG-001, ADR-005)
        val named = members.mapNotNull { it.partyId }.distinct()
        val known = parties.findAllById(named).filter { it.entranceId == entranceId }.map { it.id }.toSet()
        require(known.containsAll(named)) { "PM-ORG-001: no party ${(named - known).joinToString()}" }
        val today = LocalDate.parse(toSofiaDate(clock.instant()))               // a Sofia calendar day (PM-SYS-004)
        val entered = members.map { member ->
            HouseholdMember(
                id = UUID.randomUUID(),
                entranceId = entranceId,
                unitId = unitId,
                partyId = member.partyId,
                isChildUnder6 = member.isChildUnder6,
                validFrom = member.validFrom?.let { LocalDate.parse(it) } ?: today,
                validTo = null,
            )
        }
        // Rule: PM-BOOK-002, PM-FEE-008 — a member is a person and the headcount counts persons: a party
        // named twice in the list, or already a member of the unit for a stay the new open-ended one
        // overlaps, would count one person twice. Stays are half-open [validFrom, validTo), as `current`
        // reads them, so one whose stay ended on or before the new validFrom may be entered again. An
        // unnamed member is never checked — a headcount needs no name.
        val repeated = entered.mapNotNull { it.partyId }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        require(repeated.isEmpty()) { "PM-BOOK-002: party ${repeated.joinToString()} named more than once" }
        // Two concurrent entries can both pass this read; the table's exclusion constraint refuses the second (BOOK-02d).
        val stays = household.findByUnitId(unitId).filter { it.partyId != null }.groupBy { it.partyId }
        val already = entered.filter { it.partyId != null }.filter { new ->
            stays[new.partyId].orEmpty().any { it.validTo == null || it.validTo > new.validFrom }
        }.map { it.partyId }
        require(already.isEmpty()) { "PM-BOOK-002: party ${already.joinToString()} is already a member of unit $unitId" }
        return entered.map { member -> oneStayAtATime(unitId, member.partyId) { aggregates.insert(member).id } }
    }

    /**
     * Record animals kept in a unit — a separate section of the book with veterinary passport
     * data (Rule: PM-BOOK-005). Each becomes an occupant-equivalent in a per-person charge
     * (Rule: PM-FEE-009). The unit must exist and belong to the entrance.
     */
    @Transactional
    fun registerAnimals(entranceId: UUID, unitId: UUID, animals: List<RegisterAnimal>): List<UUID> {
        // one answer whether the unit is missing or in another entrance: a manager here learns nothing of other entrances
        units.findById(unitId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no unit $unitId in entrance $entranceId")
        val today = LocalDate.parse(toSofiaDate(clock.instant()))               // a Sofia calendar day (PM-SYS-004)
        return animals.map { animal ->
            pets.insert(
                Animal(
                    id = UUID.randomUUID(),
                    entranceId = entranceId,
                    unitId = unitId,
                    species = animal.species,
                    vetPassportNo = animal.vetPassportNo,
                    validFrom = animal.validFrom?.let { LocalDate.parse(it) } ?: today,
                    validTo = null,
                ),
            ).id
        }
    }

    /**
     * File absence declarations for a unit — the record a per-person exemption requires (Rule:
     * PM-FEE-007; the exemption itself is PM-FEE-006). Each is a closed span; `filedOn`, the day
     * of entry, is stamped from the clock as the Sofia calendar day (PM-SYS-004). The manager states
     * the day the paper was handed in, on which timeliness turns; it may not be after the day of
     * entry, and with none stated it is that day. One refused refuses them all, and nothing is
     * stored. The unit must exist and belong to the entrance.
     */
    @Transactional
    // Rule: PM-SEC-004 — `recordedBy` is the sign-in's party, passed by the caller, never read from a request body
    fun registerAbsence(entranceId: UUID, unitId: UUID, declarations: List<RegisterAbsence>, recordedBy: UUID? = null): List<UUID> {
        // one answer whether the unit is missing or in another entrance: a manager here learns nothing of other entrances
        units.findById(unitId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no unit $unitId in entrance $entranceId")
        val filedOn = LocalDate.parse(toSofiaDate(clock.instant()))             // a Sofia calendar day (PM-SYS-004)
        val rows = declarations.map { declaration ->
            val from = LocalDate.parse(declaration.absentFrom)
            val to = LocalDate.parse(declaration.absentTo)
            require(to.isAfter(from)) { "absentTo ($to) must be after absentFrom ($from)" }
            val handedInOn = declaration.handedInOn?.let(LocalDate::parse) ?: filedOn
            require(!handedInOn.isAfter(filedOn)) { "PM-FEE-007: handedInOn ($handedInOn) must not be after the day it is entered ($filedOn)" }
            AbsenceDeclaration(
                id = UUID.randomUUID(),
                entranceId = entranceId,
                unitId = unitId,
                absentFrom = from,
                absentTo = to,
                filedOn = filedOn,
                handedInOn = handedInOn,
                recordedBy = recordedBy,
            )
        }
        return rows.map { aggregates.insert(it).id }
    }

    /**
     * Record the day a resident left: their occupancy range closes there, so the fee engine stops
     * counting them from that day (Rule: PM-BOOK-008). The day is the one declared; ending again
     * corrects it. The day it was recorded is stamped too, as the Sofia day (PM-SYS-004): the book's
     * retention window (PM-BOOK-010) never starts before it, so a backdated move-out cannot bring
     * anonymisation forward. The resident must be in the unit and the entrance.
     */
    @Transactional
    fun endHouseholdStay(entranceId: UUID, unitId: UUID, memberId: UUID, on: LocalDate): HouseholdMember {
        val member = household.findById(memberId).orElse(null)
            ?.takeIf { it.entranceId == entranceId && it.unitId == unitId }
            ?: throw NoSuchElementException("no resident $memberId in unit $unitId")
        require(on > member.validFrom) { "the move-out ($on) must be after the move-in (${member.validFrom})" }
        // Rule: PM-BOOK-002 — a corrected move-out that runs into a later stay of the same party is refused by the table
        return oneStayAtATime(unitId, member.partyId) {
            aggregates.update(member.copy(validTo = on, endRecordedOn = LocalDate.parse(toSofiaDate(clock.instant()))))
        }
    }

    /**
     * Rule: PM-BOOK-002, PM-FEE-008 — the table's refusal of two overlapping stays of one party in one unit
     * (`household_member_party_stays_no_overlap`), said as a 400 naming the rule and the party; nothing is stored, the
     * transaction rolls back. Any other refusal is passed on.
     */
    private fun <T> oneStayAtATime(unitId: UUID, partyId: UUID?, write: () -> T): T = try {
        write()
    } catch (e: RuntimeException) {      // Spring Data JDBC wraps the violation in a DbActionExecutionException, no DataAccessException
        val cause = NestedExceptionUtils.getRootCause(e) as? SQLException
        if (cause?.sqlState != EXCLUSION_VIOLATION || STAYS_NO_OVERLAP !in cause.message.orEmpty()) throw e
        throw IllegalArgumentException("PM-BOOK-002: party $partyId already has a stay in unit $unitId that this one overlaps")
    }

    private companion object {
        const val EXCLUSION_VIOLATION = "23P01"
        const val STAYS_NO_OVERLAP = "household_member_party_stays_no_overlap"
    }

    /** Record, or correct, the day an animal left the unit — as for a resident (Rule: PM-BOOK-005, PM-BOOK-008). */
    @Transactional
    fun endAnimalStay(entranceId: UUID, unitId: UUID, animalId: UUID, on: LocalDate): Animal {
        val animal = pets.findById(animalId)
            ?.takeIf { it.entranceId == entranceId && it.unitId == unitId }
            ?: throw NoSuchElementException("no animal $animalId in unit $unitId")
        require(on > animal.validFrom) { "the move-out ($on) must be after the move-in (${animal.validFrom})" }
        return pets.update(animal.copy(validTo = on, endRecordedOn = LocalDate.parse(toSofiaDate(clock.instant()))))
    }
}
