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
     * PM-SEC-010; ADR-017 §2.4): a marked field not stored as `<column>_sealed bytea`; a `_sealed` or `_index` column, or
     * a `PersonalField` the cipher is handed, that the register does not mark; a marked table no write of which is found;
     * or a write of one that is not through the field cipher — a plaintext column given a value, or a `_sealed` column
     * whose value is not sealed under its own field's constant. Empty when they agree.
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
        // the cipher is used on no field the register does not list
        code.forEach { (file, text) ->
            Regex("""PersonalField\(\s*"([^"]*)"""").findAll(text).map { it.groupValues[1] }.filterNot { it in fields }
                .forEach { breaks += "$file hands the field cipher $it, which the register does not mark" }
        }
        fields.groupBy { it.substringBeforeLast('.') }.forEach { (table, marked) ->
            val plain = marked.map { it.substringAfterLast('.') }
            val t = Regex.escape(table)
            var writes = 0
            code.forEach { (file, text) ->
                /** Sealed per value: under the constant that names this very field, passed as a seal's field. */
                fun sealedHere(c: String): Boolean = Regex("""(\w+)\s*=\s*PersonalField\(\s*"${Regex.escape("$table.$c")}"""").findAll(text)
                    .any { const -> Regex("""\bseal\w*\([^()]*?,\s*${const.groupValues[1]}\s*,""").containsMatchIn(text) }
                val sets = mutableListOf<Pair<String, String>>()
                Regex("""(?is)insert\s+into\s+$t\s*\(([^)]*)\)(.*?)(?:""\"|;|$)""").findAll(text).forEach { insert ->
                    writes++
                    insert.groupValues[1].split(',').forEach { sets += it.trim().lowercase() to "?" }
                    Regex("""(?is)on\s+conflict.*?do\s+update\s+set\s+(.*)""").find(insert.groupValues[2])?.let { sets += assignments(it.groupValues[1]) }
                }
                Regex("""(?is)update\s+$t\s+set\s+(.*?)(?:\s+where\b|""\"|"|;|$)""").findAll(text).forEach { update ->
                    writes++
                    sets += assignments(update.groupValues[1])
                }
                sets.forEach { (c, value) ->
                    if (c in plain && value != "null") breaks += "$file writes $table.$c in plaintext"
                    if (c.endsWith("_sealed") && c.removeSuffix("_sealed") in plain && value != "null" && !sealedHere(c.removeSuffix("_sealed")))
                        breaks += "$file writes $table.$c, not through the field cipher"
                }
            }
            if (writes == 0) breaks += "no write of $table is found: the gate would check nothing"
        }
        return breaks
    }

    /** `a = x, b = NULL` as column to value, lower-cased; a value cut at a bracket's comma is good enough for a column name. */
    private fun assignments(set: String): List<Pair<String, String>> =
        set.split(',').filter { '=' in it }.map { it.substringBefore('=').trim().lowercase() to it.substringAfter('=').trim().lowercase() }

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
        val ok = columnsIn("CREATE TABLE a.t (id uuid, phone text, phone_sealed bytea);")
        val field = "val F = PersonalField(\"a.t.phone\")\n"
        val sealedWrite = field + "INSERT INTO a.t (id, phone_sealed) VALUES (?, ?)\", id, cipher.seal(e, F, v))"
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("ok.kt" to sealedWrite))).isEmpty()
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("ok.kt" to field + "UPDATE a.t SET phone = NULL, phone_sealed = ? WHERE id = ?\", sealed(e, F, v)"))).isEmpty()
        assertThat(sealingBreaks(setOf("a.t.phone", "a.t.mail", "a.t.name"), columns, mapOf(
            "plain.kt" to "INSERT INTO a.t (id, phone) VALUES (?, ?)",
            "bypass.kt" to "val F = PersonalField(\"a.t.phone\")\ncipher.seal(e, F, v)\nINSERT INTO a.t (id, phone_sealed) VALUES (?, ?)\", id, other.toByteArray())".replace("cipher.seal(e, F, v)", "cipher.seal(e, G, v)"),
            "set.kt" to "UPDATE a.t SET phone = ? WHERE id = ?",
            "empty.kt" to "UPDATE a.t SET phone = NULL, phone_sealed = ? WHERE id = ?",
            "upsert.kt" to "INSERT INTO a.t (id) VALUES (?) ON CONFLICT (id) DO UPDATE SET phone = EXCLUDED.id",
            "other.kt" to "val X = PersonalField(\"a.t.notes\")\ncipher.seal(e, X, v)",
        ))).containsExactlyInAnyOrder(
            "a.t.mail is not stored as mail_sealed bytea",
            "a.t.name is not stored as name_sealed bytea",
            "a.t.note_sealed is sealed or indexed, and the register marks no a.t.note",
            "a.t.mail_sealed is text, not bytea",
            "plain.kt writes a.t.phone in plaintext",
            "bypass.kt writes a.t.phone_sealed, not through the field cipher",
            "empty.kt writes a.t.phone_sealed, not through the field cipher",
            "set.kt writes a.t.phone in plaintext",
            "upsert.kt writes a.t.phone in plaintext",
            "other.kt hands the field cipher a.t.notes, which the register does not mark",
        )
        // a marked table nothing writes leaves the gate nothing to check: that is a break, not a pass
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("none.kt" to "SELECT phone_sealed FROM a.t"))).containsExactly("no write of a.t is found: the gate would check nothing")
    }

    @Test
    fun `PM-SEC-005 the party contact is in the register and sealed`() {
        val field = "registry.party.contact"
        assertThat(Register.PERSONAL_FIELDS).contains(field)
        assertThat(Register.TABLES.getValue(DataCategory.BOOK_ENTRIES)).contains("registry.party")
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: the gate finds the party's writes, and fires when one of them gives the plaintext a value or
        // seals the document under another field's constant
        val writes = sources.filterValues { Regex("""(?i)update\s+registry\.party\s+set\s+contact = NULL, contact_sealed = \?""").containsMatchIn(it) }
        assertThat(writes).isNotEmpty()
        val plain = sources.mapValues { (_, text) -> text.replace("SET contact = NULL, contact_sealed = ?", "SET contact = ?::jsonb, contact_sealed = ?") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).isNotEmpty().allMatch { it.endsWith("writes registry.party.contact in plaintext") }
        val elsewhere = sources.mapValues { (_, text) -> text.replace(Regex("""seal(\w*)\(([^()]*?),\s*PARTY_CONTACT\s*,"""), "seal$1($2, CONTACT_PHONE,") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), elsewhere)).isNotEmpty().allMatch { it.endsWith("writes registry.party.contact_sealed, not through the field cipher") }
    }

    @Test
    fun `PM-SEC-005 the party's name and identity number are in the register and sealed`() {
        assertThat(Register.PERSONAL_FIELDS).contains("registry.party.full_name", "registry.party.id_value")
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: the gate finds the party's sealed writes, and fires when one of them gives a plaintext column a
        // value, or seals under another field's constant
        val writes = sources.filterValues { Regex("""(?i)insert\s+into\s+registry\.party\s*\([^)]*full_name_sealed""").containsMatchIn(it) }
        assertThat(writes).isNotEmpty()
        val plain = sources.mapValues { (_, text) -> text.replace("(id, full_name_sealed, id_type, id_value_sealed,", "(id, full_name, id_type, id_value,") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).isNotEmpty()
            .contains(writes.keys.map { "$it writes registry.party.full_name in plaintext" }.single(), writes.keys.map { "$it writes registry.party.id_value in plaintext" }.single())
        val unsealed = sources.mapValues { (_, text) -> text.replace("SET full_name = NULL, full_name_sealed = ?, id_value = NULL", "SET full_name = ?, full_name_sealed = ?, id_value = NULL") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), unsealed)).isNotEmpty().allMatch { it.endsWith("writes registry.party.full_name in plaintext") }
        val elsewhere = sources.mapValues { (_, text) -> text.replace(Regex("""seal(\w*)\(([^()]*?),\s*PARTY_ID_VALUE\s*,"""), "seal$1($2, PARTY_NAME,") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), elsewhere)).isNotEmpty().allMatch { it.endsWith("writes registry.party.id_value_sealed, not through the field cipher") }
        // and a party's name or number dropped from the register leaves its sealed column unregistered: a break too
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS - "registry.party.id_value", columnsIn(sql), sources))
            .contains("registry.party.id_value_sealed is sealed or indexed, and the register marks no registry.party.id_value",
                "registry.party.id_value_index is sealed or indexed, and the register marks no registry.party.id_value")
    }

    @Test
    fun `PM-SEC-005 the fund account holder's name is in the register and sealed`() {
        val field = "money.fund_account.holder_name"
        assertThat(Register.PERSONAL_FIELDS).contains(field)
        assertThat(Register.TABLES.getValue(DataCategory.PAYMENTS)).contains("money.fund_account")
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: the gate finds the account's writes, and fires on a plaintext write or another field's constant
        val writes = sources.filterValues { Regex("""(?i)insert\s+into\s+money\.fund_account\s*\([^)]*holder_name_sealed""").containsMatchIn(it) }
        assertThat(writes).isNotEmpty()
        val plain = sources.mapValues { (_, text) -> text.replace("purpose, holder_name_sealed,", "purpose, holder_name,") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
        val elsewhere = sources.mapValues { (_, text) -> text.replace(Regex("""seal(\w*)\(([^()]*?),\s*HOLDER_NAME\s*,"""), "seal$1($2, PARTY_NAME,") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), elsewhere)).isNotEmpty().allMatch { it.endsWith("writes ${field}_sealed, not through the field cipher") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS - field, columnsIn(sql), sources))
            .contains("${field}_sealed is sealed or indexed, and the register marks no $field")
    }

    @Test
    fun `PM-SEC-005 the temporary occupant's name and the officer's name are in the register and sealed`() {
        val fields = listOf("registry.temporary_occupant.display_name", "registry.book_disclosure.officer_name")
        assertThat(Register.PERSONAL_FIELDS).containsAll(fields)
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: the gate finds each table's sealed write, and fires when it gives the plaintext column a value
        fields.forEach { field ->
            val column = field.substringAfterLast('.')
            val plain = sources.mapValues { (_, text) -> text.replace("${column}_sealed, stay_from", "$column, stay_from").replace("${column}_sealed, officer_position", "$column, officer_position") }
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
        }
    }

    @Test
    fun `PM-SEC-005 the pack's content is in the register and sealed`() {
        val fields = listOf("evidence.handover_pack.archive", "evidence.document.signature_report")
        assertThat(Register.PERSONAL_FIELDS).containsAll(fields)
        assertThat(Register.TABLES.getValue(DataCategory.DOCUMENTS)).contains("evidence.handover_pack", "evidence.document")
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: the gate finds each sealed write, and fires when it writes the plaintext column instead
        fields.forEach { field ->
            val column = field.substringAfterLast('.')
            val plain = sources.mapValues { (_, text) -> text.replace(Regex("""\b${column}_sealed(?=[,)])"""), column) }
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
        }
    }
}
