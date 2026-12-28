package zues.app.money

import org.springframework.jdbc.core.JdbcTemplate
import java.util.UUID

/** A copy of the row [id] of [table] as it was written before the field cipher: [changes] laid over it, under a new id. */
fun JdbcTemplate.legacyCopy(table: String, id: UUID, changes: Map<String, Any?>): UUID = UUID.randomUUID().also { copy ->
    update(
        "INSERT INTO $table SELECT (jsonb_populate_record(r, ?::jsonb)).* FROM $table r WHERE r.id = ?",
        com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(changes + ("id" to copy.toString())), id,
    )
}

/** The row [id] of [table] as an operator or a stolen backup would see it, every column as text. */
fun JdbcTemplate.asStored(table: String, id: UUID): String = queryForObject("SELECT row_to_json(r)::text FROM $table r WHERE id = ?", String::class.java, id)!!
