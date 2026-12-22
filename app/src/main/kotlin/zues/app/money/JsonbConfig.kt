package zues.app.money

import org.postgresql.util.PGobject
import org.springframework.context.annotation.Configuration
import org.springframework.core.convert.converter.Converter
import org.springframework.data.convert.ReadingConverter
import org.springframework.data.convert.WritingConverter
import org.springframework.data.jdbc.repository.config.AbstractJdbcConfiguration

/** A JSON payload carried as its serialized text. Spring Data JDBC does not map `json`/`jsonb`
 *  out of the box; the converters below bridge it to a PostgreSQL `PGobject`. */
data class JsonbValue(val json: String)

/**
 * Rule: PM-SYS-010, PM-LAW-007 — sent as `json`, so a `json` column (every money `basis`) keeps the text byte for byte
 * and its `basis_hash` recomputes from storage; a `jsonb` column takes it by PostgreSQL's assignment cast, as before.
 * Sent as `jsonb`, the parameter would be parsed — keys reordered, respaced — before any column saw it.
 */
@WritingConverter
class JsonbWritingConverter : Converter<JsonbValue, PGobject> {
    override fun convert(source: JsonbValue): PGobject =
        PGobject().apply { type = "json"; value = source.json }
}

@ReadingConverter
class JsonbReadingConverter : Converter<PGobject, JsonbValue> {
    override fun convert(source: PGobject): JsonbValue = JsonbValue(source.value ?: "{}")
}

/**
 * Registers the jsonb converters. Extending AbstractJdbcConfiguration (Spring Boot backs off
 * its own when one is present) keeps the dialect's default conversions and adds these.
 */
@Configuration
class JdbcConfig : AbstractJdbcConfiguration() {
    override fun userConverters(): List<Any> = listOf(JsonbWritingConverter(), JsonbReadingConverter())
}
