package zues.app

import java.util.UUID

/** An access-log row read raw, for a test: its sealed purpose (PM-SEC-010) opened, every other column as stored. */
fun FieldCipher.opened(entranceId: UUID, row: Map<String, Any?>): Map<String, Any?> = row.mapValues { (_, value) ->
    if (value !is ByteArray) value
    else EntranceScope.within(EntranceScope.of(entranceId)) { open(entranceId, PersonalField("registry.book_access.purpose"), value) }
}
