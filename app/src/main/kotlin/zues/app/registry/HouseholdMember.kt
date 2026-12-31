package zues.app.registry

import org.springframework.data.annotation.Id
import org.springframework.data.relational.core.mapping.Column
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import java.time.LocalDate
import java.util.UUID

/**
 * A person residing in a unit — the headcount a per-person charge is built on (Rule:
 * PM-FEE-008). Children under six are flagged so they can be separated from the count
 * (Rule: PM-FEE-005). Residence is effective-dated; a member with no `validTo` is current.
 * Party identity is optional here (parties are not modelled yet), because the count does
 * not need a name.
 */
@Table("household_member")
data class HouseholdMember(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val partyId: UUID?,
    // The schema column is `is_child_under_6`; the default naming would map this property to
    // `is_child_under6` (as `areaM2` -> `area_m2` shows, no underscore before a digit), so the
    // column is named explicitly.
    @Column("is_child_under_6") val isChildUnder6: Boolean,
    val validFrom: LocalDate,
    val validTo: LocalDate?,
    /** Provenance if adopted from a fee-sheet import (STAGE1-ADDENDUM §1); null if registered directly. */
    val importId: UUID? = null,
    /** The day the system recorded the move-out; the retention window never starts before it (PM-BOOK-010). */
    val endRecordedOn: LocalDate? = null,
)

interface HouseholdMemberRepository : ListCrudRepository<HouseholdMember, UUID> {
    fun findByUnitId(unitId: UUID): List<HouseholdMember>
    fun findByImportId(importId: UUID): List<HouseholdMember>
    fun findByEntranceId(entranceId: UUID): List<HouseholdMember>
    fun findByPartyId(partyId: UUID): List<HouseholdMember>
}
