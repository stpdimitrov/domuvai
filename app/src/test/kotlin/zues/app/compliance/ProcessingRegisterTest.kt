package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The records-of-processing register (PM-SEC-005) against what the migrations actually create. */
class ProcessingRegisterTest {

    private val sql: String by lazy {
        val migrations = checkNotNull(javaClass.getResource("/db/migration")) { "the migrations are on the classpath" }
        java.io.File(migrations.toURI()).listFiles().orEmpty().sortedBy { it.name }.joinToString("\n") { it.readText() }
    }

    private val tables: Map<String, Set<String>> by lazy { tablesIn(sql) }

    /** Every table the DDL creates, schema-qualified, with its columns — those added later included. The body runs to
     *  its own closing bracket, so a table written on one line counts like any other (T-16). */
    private fun tablesIn(ddl: String): Map<String, Set<String>> = columnsIn(ddl).mapValues { it.value.keys }

    /** As [tablesIn], each column with the first word of its type. */
    private fun columnsIn(ddl: String): Map<String, Map<String, String>> {
        val plain = ddl.replace(Regex("""--[^\n]*|'(?:[^']|'')*'"""), " ")   // a comment or a literal may hold a bracket or a comma
        val created = Regex("""(?i)\bcreate\s+table\s+(?:if\s+not\s+exists\s+)?(\w+\.\w+)\s*\(""").findAll(plain).associate { m ->
            m.groupValues[1].lowercase() to items(plain, m.range.last + 1)
                .mapNotNull { Regex("""^\s*([a-z_][a-z0-9_]*)\s+(\w+)""").find(it)?.let { c -> c.groupValues[1] to c.groupValues[2].lowercase() } }.toMap()
        }
        val added = Regex("""(?is)alter table (?:if exists )?(\w+\.\w+)(.*?);""").findAll(plain).flatMap { m ->
            Regex("""(?i)add column (?:if not exists )?(\w+)\s+(\w+)""").findAll(m.groupValues[2])
                .map { m.groupValues[1].lowercase() to (it.groupValues[1].lowercase() to it.groupValues[2].lowercase()) }
        }.groupBy({ it.first }, { it.second })
        return created.mapValues { (t, cols) -> cols + added[t].orEmpty() }
    }

    /** The comma-separated items from [start] to the bracket that closes them. */
    private fun items(text: String, start: Int): List<String> {
        val out = mutableListOf(StringBuilder())
        var depth = 0
        for (c in text.substring(start)) {
            if (c == ')' && depth == 0) return out.map { it.toString() }
            if (c == '(') depth++ else if (c == ')') depth--
            if (c == ',' && depth == 0) out += StringBuilder() else out.last().append(c)
        }
        error("a CREATE TABLE is never closed")
    }

    /** A column that names or points at a person, a login or a unit. */
    private fun personal(column: String) =
        column in setOf("unit_id", "actor", "full_name", "contact", "id_value", "display_name", "holder_name", "iban", "officer_name", "custodian", "signature") ||
            column.endsWith("_party_id") || column.endsWith("_party") || column == "party_id" || column.endsWith("_by") ||
            column.startsWith("login_") || column.startsWith("by_")

    @Test
    fun `PM-SEC-005 purpose is attached to each data category`() {
        assertThat(Register.ENTRIES.map { it.category }).containsExactlyInAnyOrder(*DataCategory.entries.toTypedArray())
        Register.ENTRIES.forEach { entry ->
            assertThat(entry.holds).describedAs("what ${entry.category} holds").isNotBlank()
            assertThat(entry.purposes).describedAs("the purposes of ${entry.category}").isNotEmpty
            entry.purposes.forEach { purpose ->
                assertThat(purpose.text).isNotBlank()
                assertThat(purpose.rules).describedAs("the rules behind '${purpose.text}'").isNotEmpty.allMatch { it.matches(Regex("""PM-[A-Z]+-\d{3}""")) }
            }
        }
    }

    @Test
    fun `PM-SEC-005 no legal basis is chosen in code - every purpose waits on counsel`() {
        assertThat(Register.ENTRIES.flatMap { it.purposes }.map { it.legalBasis }).containsOnly(LegalBasis.PENDING_COUNSEL)
        assertThat(Register.BASIS_QUESTION).isEqualTo("#787")
    }

    @Test
    fun `PM-SEC-005 a table written on one line is read with its columns, like one written over several`() {
        val oneLine = "CREATE TABLE a.one (id uuid PRIMARY KEY, share numeric(9,6) CHECK (share IN (1, 2)), actor text); -- by hand (x"
        val several = "CREATE TABLE IF NOT EXISTS a.two (\n  id uuid, -- the id, (its own\n  note text DEFAULT 'a, (b'\n);\nALTER TABLE a.two ADD COLUMN party_id uuid;"
        assertThat(tablesIn("$oneLine\n$several")).isEqualTo(mapOf("a.one" to setOf("id", "share", "actor"), "a.two" to setOf("id", "note", "party_id")))
    }

    @Test
    fun `PM-SEC-005 every table the migrations create has a register category or is declared to hold no personal data`() {
        val classified = Register.TABLES.values.flatten()
        assertThat(classified).doesNotHaveDuplicates()
        assertThat(classified.intersect(Register.NO_PERSONAL_DATA)).isEmpty()
        assertThat(tables.keys.map { it.substringBefore('.') }.toSet()).describedAs("a schema the register does not cover").isSubsetOf(Register.SCHEMAS)
        val unclassified = tables.keys.filter { it.substringBefore('.') in Register.SCHEMAS } - classified.toSet() - Register.NO_PERSONAL_DATA
        assertThat(unclassified).describedAs("tables with no register category").isEmpty()
        assertThat(classified + Register.NO_PERSONAL_DATA).describedAs("register names a table no migration creates").allMatch { it in tables.keys || it in Register.FRAMEWORK_TABLES }
    }

    @Test
    fun `PM-SEC-005 a table declared to hold no personal data has no column naming a person, a login or a unit`() {
        Register.NO_PERSONAL_DATA.forEach { table ->
            assertThat(tables.getValue(table).filter(::personal)).describedAs("personal columns of $table").isEmpty()
        }
    }

    @Test
    fun `PM-SEC-005 a household member's month of birth is registered under occupants, with the purpose of the children's count`() {
        assertThat(Register.TABLES.getValue(DataCategory.OCCUPANTS)).contains("registry.household_member_birth")
        val occupants = Register.ENTRIES.single { it.category == DataCategory.OCCUPANTS }
        assertThat(occupants.holds).contains("месецът и годината им на раждане")
        assertThat(occupants.purposes.filter { "PM-FEE-005" in it.rules }.map { it.text }).containsExactly("децата под шест години не се броят за разходите за управление и поддържане")
    }

    @Test
    fun `PM-SEC-005 the catalogue of common parts is registered under management bodies, with the purpose of PM-ORG-008`() {
        assertThat(Register.TABLES.getValue(DataCategory.MANAGEMENT_BODIES)).contains("registry.common_part_entry")
        val bodies = Register.ENTRIES.single { it.category == DataCategory.MANAGEMENT_BODIES }
        assertThat(bodies.purposes.filter { "PM-ORG-008" in it.rules }.map { it.text }).containsExactly("каталогът на общите части на етажната собственост и кой е вписал всяка")
    }

    @Test
    fun `PM-SEC-005 the outbox is a registered processing, under the book's entries for the owners' names it can carry`() {
        assertThat(Register.TABLES.getValue(DataCategory.BOOK_ENTRIES)).contains("registry.event_publication")
        assertThat(Register.FRAMEWORK_TABLES).containsExactly("registry.event_publication")
    }

    /** The application's own sources, file by file: where a personal field's table is written. */
    private val sources: Map<String, String> by lazy {
        val root = listOf(java.io.File("src/main/kotlin"), java.io.File("app/src/main/kotlin")).first { it.isDirectory }
        root.walkTopDown().filter { it.extension == "kt" }.associate { it.path to it.readText() }
    }

    /**
     * Where the register's personal fields, the migrations' columns and the code's writes disagree (PM-SEC-005,
     * PM-SEC-010; ADR-017 §2.4): a marked field not stored as `<column>_sealed bytea`, a `_sealed` or `_index` column the
     * register does not mark, or a write of a marked table that is not through the field cipher. Empty when they agree.
     */
    internal fun sealingBreaks(fields: Set<String>, columns: Map<String, Map<String, String>>, code: Map<String, String>): List<String> {
        val breaks = mutableListOf<String>()
        fields.forEach { field ->
            val table = field.substringBeforeLast('.')
            val column = field.substringAfterLast('.')
            if (columns[table]?.get("${column}_sealed") != "bytea") breaks += "$field is not stored as ${column}_sealed bytea"
        }
        columns.forEach { (table, cols) ->
            cols.filter { (c, _) -> c.endsWith("_sealed") || c.endsWith("_index") }.forEach { (c, type) ->
                if ("$table.${c.substringBeforeLast('_')}" !in fields) breaks += "$table.$c is sealed or indexed, and the register marks no $table.${c.substringBeforeLast('_')}"
                if (type != "bytea") breaks += "$table.$c is $type, not bytea"
            }
        }
        fields.groupBy { it.substringBeforeLast('.') }.forEach { (table, marked) ->
            val plain = marked.map { it.substringAfterLast('.') }
            code.forEach { (file, text) ->
                Regex("""(?is)insert\s+into\s+${Regex.escape(table)}\s*\(([^)]*)\)""").findAll(text).forEach { insert ->
                    val written = insert.groupValues[1].split(',').map { it.trim().lowercase() }
                    plain.filter { it in written }.forEach { breaks += "$file writes $table.$it in plaintext" }
                    plain.filter { "${it}_sealed" in written }.forEach { c ->
                        if ("PersonalField(\"$table.$c\"" !in text || "cipher.seal(" !in text) breaks += "$file writes $table.${c}_sealed, not through the field cipher"
                    }
                }
                Regex("""(?is)update\s+${Regex.escape(table)}\s+set\s+(.*?)\s+where""").findAll(text).forEach { update ->
                    update.groupValues[1].split(',').map { it.trim().lowercase() }.forEach { set ->
                        val c = set.substringBefore('=').trim()
                        if (c in plain && set.substringAfter('=').trim() != "null") breaks += "$file sets $table.$c to a value in plaintext"
                    }
                }
            }
        }
        return breaks
    }

    @Test
    fun `PM-SEC-005 every field the register marks personal is sealed, and every sealed field is in the register`() {
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // each marked field is a column of a table the register files under a category of personal data
        Register.PERSONAL_FIELDS.forEach { field ->
            assertThat(Register.TABLES.values.flatten()).describedAs("the table of $field").contains(field.substringBeforeLast('.'))
            assertThat(tables.getValue(field.substringBeforeLast('.'))).contains(field.substringAfterLast('.'))
        }
        assertThat(Register.PERSONAL_FIELDS).contains("registry.party_contact_entry.phone", "registry.party_contact_entry.email")
    }

    @Test
    fun `PM-SEC-005 the sealing gate fires on a field not sealed, a sealed column not registered, and a write in plaintext`() {
        val columns = columnsIn("CREATE TABLE a.t (id uuid, phone text, phone_sealed bytea, note_sealed bytea, mail_sealed text);")
        val sealedWrite = "val F = PersonalField(\"a.t.phone\") ... cipher.seal(e, F, v) ... INSERT INTO a.t (id, phone_sealed) VALUES (?, ?)"
        assertThat(sealingBreaks(setOf("a.t.phone"), columnsIn("CREATE TABLE a.t (id uuid, phone_sealed bytea);"), mapOf("ok.kt" to sealedWrite))).isEmpty()
        assertThat(sealingBreaks(setOf("a.t.phone", "a.t.mail", "a.t.name"), columns, mapOf(
            "plain.kt" to "INSERT INTO a.t (id, phone) VALUES (?, ?)",
            "bypass.kt" to "INSERT INTO a.t (id, phone_sealed) VALUES (?, ?)",
            "set.kt" to "UPDATE a.t SET phone = ? WHERE id = ?",
            "empty.kt" to "UPDATE a.t SET phone = NULL, phone_sealed = ? WHERE id = ?",
        ))).containsExactlyInAnyOrder(
            "a.t.mail is not stored as mail_sealed bytea",
            "a.t.name is not stored as name_sealed bytea",
            "a.t.note_sealed is sealed or indexed, and the register marks no a.t.note",
            "a.t.mail_sealed is text, not bytea",
            "plain.kt writes a.t.phone in plaintext",
            "bypass.kt writes a.t.phone_sealed, not through the field cipher",
            "set.kt sets a.t.phone to a value in plaintext",
        )
    }
}
