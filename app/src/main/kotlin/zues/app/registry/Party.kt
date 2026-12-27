package zues.app.registry

import org.springframework.data.annotation.Id
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import java.util.UUID

/**
 * A person or legal entity the book records — the owner or user a charge is ultimately owed by
 * (Rule: PM-BOOK-002). Identity (ЕГН, БУЛСТАТ, …) is optional here and, when held, is **never**
 * placed in a list visible to other residents (Rule: PM-BOOK-011); the owners read exposes the
 * name only. The name, the identity number and the contact are personal data stored only sealed (PM-SEC-010), so none
 * is mapped here: they are written and read through [PartyIdentities] and the filing particulars, by SQL the sealing
 * gate reads — a mapped property would be written by Spring Data past it.
 */
@Table("party")
data class Party(
    @Id val id: UUID,
    val idType: String?,       // IdType, or null
    /** Provenance if adopted from a fee-sheet import (STAGE1-ADDENDUM §1); null if registered directly. */
    val importId: UUID? = null,
    /** The entrance whose book may name this party, and no other's (Rule: PM-BOOK-011, ADR-005); null only on a row
     *  from before BOOK-02e that no book named — no book can name it. */
    val entranceId: UUID? = null,
)

/** The identifier kinds чл. 7 keeps for a party. */
enum class IdType { EGN, LNCH, BULSTAT, PASSPORT }

interface PartyRepository : ListCrudRepository<Party, UUID> {
    fun findByImportId(importId: UUID): List<Party>
}
