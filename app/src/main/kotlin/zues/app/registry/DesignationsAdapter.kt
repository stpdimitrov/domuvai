package zues.app.registry

import org.springframework.stereotype.Component
import zues.app.intake.EntranceDesignations
import java.util.UUID

/** The units [EntranceDesignations] asks for, by designation alone — never who holds or lives in one. */
@Component
class DesignationsAdapter(private val units: PropertyUnitRepository) : EntranceDesignations {
    // Rule: PM-FEE-014
    override fun of(entranceId: UUID): List<String> = units.findByEntranceId(entranceId).map { it.designation }
}
