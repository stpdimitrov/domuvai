package zues.app.agent

import zues.app.FieldCipher
import zues.app.PersonalField
import java.util.UUID

/**
 * A raw row of an agent [table] as a reviewer reads it: each `<column>_sealed` opened under the row's entrance's key into
 * `<column>` (PM-SEC-010, PM-AI-007). In a scope that holds the entrance.
 */
internal fun FieldCipher.opened(table: String, row: Map<String, Any?>): Map<String, Any?> {
    val entrance = row["entrance_id"] as UUID
    val open = row.filterKeys { it.endsWith("_sealed") }.mapNotNull { (column, sealed) ->
        val plain = column.removeSuffix("_sealed")
        (sealed as ByteArray?)?.let { plain to open(entrance, PersonalField("$table.$plain"), it) }
    }
    return row + open
}
