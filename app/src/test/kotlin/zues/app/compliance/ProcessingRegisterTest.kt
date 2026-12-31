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
     * or a write of one that is not through the field cipher — a plaintext column given a value, or a `_sealed` or
     * `_index` column whose own bound value is not the cipher's, under its field's constant. A write is SQL text, or a
     * row handed to Spring Data ([EntityWrites]). A source scan: each `?` is
     * matched to the argument bound to it, so a seal elsewhere in the file proves nothing. Empty when they agree.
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
        // rows written through Spring Data carry no SQL: the entity's class says which columns they give a value
        val entityWritten = mutableSetOf<String>()
        breaks += EntityWrites(code).breaks(fields, entityWritten) { seal, field, text, at -> ciphers(seal, field, """seal\w*""", text, at) }
        fields.groupBy { it.substringBeforeLast('.') }.forEach { (table, marked) ->
            val plain = marked.map { it.substringAfterLast('.') }
            val t = Regex.escape(table)
            var writes = 0
            code.forEach { (file, source) ->
                val text = joined(source)
                Regex("""(?i)(?:insert\s+into\s+$t\s*\(|update\s+$t\s+set\s)""").findAll(text).forEach { write ->
                    writes++
                    val statement = Statement(text, write.range.first)
                    if (statement.cut) breaks += "$file writes $table in SQL the gate cannot read whole"
                    statement.sets().forEach { (c, value, at) ->
                        val field = c.removeSuffix("_sealed").removeSuffix("_index")
                        // a constant written in the SQL itself carries nobody's data: the access log's marker for a refusal
                        if (c in plain && value != "null" && !CONSTANT.matches(value)) breaks += "$file writes $table.$c in plaintext"
                        if (c != field && field in plain && value != "null" && value != "excluded.$c" &&
                            !statement.ciphered(at, "$table.$field", if (c.endsWith("_index")) "index" else """seal\w*""")
                        ) breaks += "$file writes $table.$c, not through the field cipher"
                    }
                }
            }
            if (writes == 0 && table !in entityWritten) breaks += "no write of $table is found: the gate would check nothing"
        }
        return breaks
    }

    /** A quoted SQL literal and nothing else: no parameter, no concatenation, no interpolated value. */
    private val CONSTANT = Regex("""'[^'$?|]*'""")

    /** [source] with each SQL concatenation as one literal: literals joined, and a `val` of the file that is a literal put in its place. */
    private fun joined(source: String): String {
        val literals = Regex(""""[ \t]*\+\s*"""")
        val text = source.replace(literals, "")
        return Regex(""""[ \t]*\+\s*(\w+)\s*\+\s*"""").replace(text) { m ->
            Regex("""\bval\s+${m.groupValues[1]}\s*=\s*"([^"\n]*)"[ \t]*(?=\r?\n|$)""").find(text)?.groupValues?.get(1) ?: m.value
        }
    }

    /** One column a statement sets: the SQL value, lower-cased, and which `?` of the statement it is, if it is one. */
    private data class Assigned(val column: String, val value: String, val parameter: Int?)

    /** The INSERT or UPDATE that starts at [from] in [text], inside a string literal, with the arguments bound to it. */
    private inner class Statement(private val text: String, private val from: Int) {
        private val open = text.lastIndexOf('"', from) + 1
        private val close = text.indexOf('"', from).let { if (it < 0) text.length else it }
        private val sql = text.substring(open, close)

        /** The literal goes on in an expression the gate cannot put in its place: what it writes is not all here. */
        val cut: Boolean = text.substring(close).trimStart('"').trimStart().startsWith("+")
        private val arguments: List<String> by lazy {
            var at = close
            while (at < text.length && text[at] == '"') at++
            val rest = text.substring(at).trimStart()
            val params = Regex("""^,?\s*\)\s*\.params\(""").find(rest)       // `.sql("…",).params(…)`, a trailing comma or not
            val list = when {
                params != null -> rest.substring(params.range.last + 1)
                rest.startsWith(",") -> rest.drop(1)
                else -> null
            }
            list?.let { arguments(it) }.orEmpty().filter { it.isNotEmpty() }
        }

        private fun set(column: String, value: String, valueAt: Int) = Assigned(
            column.trim().lowercase(), value.trim().lowercase(),
            if (value.trim().startsWith("?")) sql.take(valueAt + value.indexOf('?')).count { it == '?' } else null,
        )

        /** Every column set, with its value: of the VALUES list, and of an UPDATE's or an upsert's assignments. */
        fun sets(): List<Assigned> {
            val start = from - open
            val statement = sql.substring(start)
            val out = mutableListOf<Assigned>()
            val insert = Regex("""(?is)^insert\s+into\s+[\w.]+\s*\(([^)]*)\)(\s*values\s*\()?""").find(statement)
            if (insert != null) {
                val columns = insert.groupValues[1].split(',')
                var at = start + insert.range.last + 1
                val values = if (insert.groups[2] == null) emptyList() else arguments(sql.substring(at))
                columns.forEachIndexed { i, c ->
                    val value = values.getOrNull(i).orEmpty()
                    if (value.isNotEmpty()) at = sql.indexOf(value, at)
                    out += set(c, value, at)
                    at += value.length
                }
            }
            val assigned = if (insert == null) """(?is)\bset\s+(.*?)(?:\s+where\b|;|$)""" else """(?is)do\s+update\s+set\s+(.*)"""
            Regex(assigned).find(statement)?.groups?.get(1)?.let { list ->
                var at = start + list.range.first
                list.value.split(',').forEach { item ->
                    if ('=' in item) out += set(item.substringBefore('='), item.substringAfter('='), at + item.indexOf('=') + 1)
                    at += item.length + 1
                }
            }
            return out
        }

        /** Whether the argument bound to the [parameter]th `?` is the cipher's [call] on [field]. */
        fun ciphered(parameter: Int?, field: String, call: String): Boolean =
            parameter?.let { arguments.getOrNull(it) }?.let { ciphers(it, field, call, text, from) } == true
    }

    /**
     * Whether [expression], at [at] in [text], is the cipher's [call] on [field]: the call itself, or under a `?.let`, or
     * a `val` that is one, with the constant that names this very field.
     */
    private fun ciphers(expression: String, field: String, call: String, text: String, at: Int): Boolean {
        var argument = expression
        if (argument.matches(Regex("""\w+"""))) {
            argument = Regex("""\bval\s+$argument\s*=\s*([^\n]+)""").findAll(text.take(at)).lastOrNull()?.groupValues?.get(1)?.trim() ?: return false
        }
        return Regex("""(\w+)\s*=\s*PersonalField\(\s*"${Regex.escape(field)}"""").findAll(text).any { constant ->
            val start = Regex("""^(?:[\w.!]+\?\.let\s*\{\s*)?(?:\w+\.)?$call\(""").find(argument) ?: return@any false
            val after = argument.substring(start.range.last + 1)
            val inside = arguments(after)
            // the field is one of the call's own arguments, and nothing but the lambda's end follows the call
            constant.groupValues[1] in inside && after.substring(closing(after) + 1).trim() in setOf("", "}")
        }
    }

    /** Where the bracket already open at the start of [rest] closes. */
    private fun closing(rest: String): Int {
        var depth = 0
        rest.forEachIndexed { i, c ->
            if (c == '(') depth++ else if (c == ')') { if (depth == 0) return i; depth-- }
        }
        return rest.length - 1
    }

    @Test
    fun `PM-SEC-005 every field the register marks personal is sealed, and every sealed field is in the register`() {
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // each marked field is a column of a table the register files under a category of personal data
        Register.PERSONAL_FIELDS.forEach { field ->
            assertThat(Register.TABLES.values.flatten()).describedAs("the table of $field").contains(field.substringBeforeLast('.'))
            // the plaintext column, or — on a table created sealed, which never held plaintext — the sealed one alone
            assertThat(tables.getValue(field.substringBeforeLast('.'))).containsAnyOf(field.substringAfterLast('.'), "${field.substringAfterLast('.')}_sealed")
        }
        assertThat(Register.PERSONAL_FIELDS).contains("registry.party_contact_entry.phone", "registry.party_contact_entry.email")
    }

    @Test
    fun `PM-SEC-005 the sealing gate fires on a field not sealed, a sealed column not registered, and a write in plaintext`() {
        val columns = columnsIn("CREATE TABLE a.t (id uuid, phone text, phone_sealed bytea, note_sealed bytea, mail_sealed text);")
        val ok = columnsIn("CREATE TABLE a.t (id uuid, phone text, phone_sealed bytea);")
        val field = "val F = PersonalField(\"a.t.phone\")\n"
        fun write(sql: String, vararg bound: String) = field + "jdbc.update(\"$sql\"${bound.joinToString("") { ", $it" }})"
        val insert = "INSERT INTO a.t (id, phone_sealed) VALUES (?, ?)"
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("ok.kt" to write(insert, "id", "cipher.seal(e, F, v)")))).isEmpty()
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("ok.kt" to write("UPDATE a.t SET phone = NULL, phone_sealed = ? WHERE id = ?", "v?.let { sealed(e, F, it) }", "id")))).isEmpty()
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("ok.kt" to field + "val s = cipher.seal(e, F, v)\njdbc.sql(\"$insert\").params(id, s)"))).isEmpty()
        // a seal elsewhere in the file proves nothing about the value bound here
        listOf("v.toByteArray()", "id", "cipher.seal(e, G, v)", "v.toByteArray() + cipher.seal(e, F, v)", "v?.let { cipher.seal(e, F, it) } ?: v.toByteArray()").forEach { bound ->
            assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("beside.kt" to write(insert, "cipher.seal(e, F, v)", bound) + "\ncipher.seal(e, F, v)")))
                .describedAs(bound).containsExactly("beside.kt writes a.t.phone_sealed, not through the field cipher")
        }
        assertThat(sealingBreaks(setOf("a.t.phone", "a.t.mail", "a.t.name"), columns, mapOf(
            "plain.kt" to "INSERT INTO a.t (id, phone) VALUES (?, ?)",
            "bypass.kt" to write(insert, "id", "other.toByteArray()") + "\ncipher.seal(e, F, v)",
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
    fun `PM-SEC-010 the sealing gate fires on a row Spring Data would write with a personal field in plaintext`() {
        val columns = columnsIn("CREATE TABLE a.note (id uuid, body text, body_sealed bytea);")
        val entity = """
            val F = PersonalField("a.note.body")
            @Table("note") data class Note(@Id val id: UUID, val body: String?, val bodySealed: ByteArray? = null)
            interface Notes : ListCrudRepository<Note, UUID>
            class Writes(val aggregates: JdbcAggregateTemplate, val notes: Notes, val cipher: FieldCipher)
        """
        fun breaks(write: String) = sealingBreaks(setOf("a.note.body"), columns, mapOf("src/a/Notes.kt" to "$entity\nfun w(row: Note) { $write }"))
        val sealed = "row.copy(body = null, bodySealed = row.body?.let { cipher.seal(e, F, it) })"
        assertThat(breaks("aggregates.insert($sealed)")).isEmpty()
        // a row as read, its body untouched: no break of its own, and no write the gate checked either
        assertThat(breaks("notes.save(row.copy(id = id))")).containsExactly("no write of a.note is found: the gate would check nothing")
        assertThat(breaks("aggregates.insert($sealed); notes.save(row.copy(id = id))")).isEmpty()
        listOf(
            "aggregates.insert(row)", "aggregates.insert(row.copy(id = id))", "notes.save(row)", "notes.save(row.copy(body = text))",
            "aggregates.update(Note(id, text))", "aggregates.insert(Note(id = id, body = text))", "listOf(row).forEach { aggregates.insert(it) }",
        ).forEach { write -> assertThat(breaks(write)).describedAs(write).isNotEmpty() }
        assertThat(breaks("aggregates.insert(row.copy(body = null, bodySealed = row.body?.toByteArray()))"))
            .containsExactly("src/a/Notes.kt writes a.note.body_sealed through a Note row, not through the field cipher")
        assertThat(breaks("aggregates.insert(unknown)")).contains("src/a/Notes.kt writes `unknown` through Spring Data, a row the gate cannot type")
        // a later copy sets the plaintext again
        val chain = "aggregates.insert($sealed.copy(body = text))"
        assertThat(breaks(chain)).singleElement().asString().startsWith("src/a/Notes.kt writes a Note row through a chain the gate cannot read")
        assertThat(breaks("aggregates.insert($sealed); notes.save(row.copy(id = id).copy(body = text))")).isNotEmpty()

        fun beside(other: String, write: String) = sealingBreaks(
            setOf("a.note.body"), columns, mapOf("src/a/Notes.kt" to "$entity\nfun w(row: Note) { aggregates.insert($sealed); $write }", "src/b/Other.kt" to other),
        )
        // another class of the same name must not hide the sealed row
        assertThat(beside("data class Note(val id: UUID)", "aggregates.insert(row)"))
            .anyMatch { it.endsWith("each declare a data class Note, a sealed row's name: the gate cannot tell them apart") }
            .anyMatch { it.endsWith("writes a.note.body in plaintext, through a Note row") }
        // two functions of one name that return different rows: neither type is taken
        val disagreeing = "fun make(a: Int): Other = TODO()\nfun make(): Note = TODO()"
        listOf("aggregates.insert(make())", "make().also { aggregates.insert(it) }").forEach { write ->
            assertThat(beside(disagreeing, write)).describedAs(write).anyMatch { it.endsWith("a row the gate cannot type") }
        }
    }

    @Test
    fun `PM-SEC-010 the sealing gate fires on the application's own entity writes turned plaintext`() {
        val columns = columnsIn(sql)
        fun mutated(from: String, to: String): List<String> {
            val code = sources.mapValues { (_, text) -> text.replace(from, to) }
            assertThat(code).describedAs("the write `$from` is there to break").isNotEqualTo(sources)
            return sealingBreaks(Register.PERSONAL_FIELDS, columns, code)
        }
        assertThat(mutated("row.copy(urgencyReason = null,", "row.copy(urgencyReason = row.urgencyReason,"))
            .singleElement().asString().endsWith("SealedRows.kt writes assembly.assembly.urgency_reason in plaintext, through a Assembly row")
        assertThat(mutated("necessaryReason = null, necessaryReasonSealed", "necessaryReasonSealed"))
            .singleElement().asString().endsWith("SealedRows.kt writes assembly.agenda_item.necessary_reason in plaintext, through a AgendaItem row")
        assertThat(mutated("agenda.save(item.copy(majorityRuleId = majority.id))", "agenda.save(item.copy(necessaryReason = majority.id))"))
            .singleElement().asString().endsWith("AssemblyService.kt writes assembly.agenda_item.necessary_reason in plaintext, through a AgendaItem row")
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
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).anyMatch { it.endsWith("writes registry.party.contact in plaintext") }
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
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), unsealed)).anyMatch { it.endsWith("writes registry.party.full_name in plaintext") }
        val elsewhere = sources.mapValues { (_, text) -> text.replace(Regex("""seal(\w*)\(([^()]*?),\s*PARTY_ID_VALUE\s*,"""), "seal$1($2, PARTY_NAME,") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), elsewhere)).isNotEmpty().allMatch { it.endsWith("writes registry.party.id_value_sealed, not through the field cipher") }
        // and a party's name or number dropped from the register leaves its sealed column unregistered: a break too
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS - "registry.party.id_value", columnsIn(sql), sources))
            .contains("registry.party.id_value_sealed is sealed or indexed, and the register marks no registry.party.id_value",
                "registry.party.id_value_index is sealed or indexed, and the register marks no registry.party.id_value")
    }

    @Test
    fun `PM-SEC-010 each sealed or indexed value is the cipher's own, not merely sealed somewhere in the file`() {
        val columns = columnsIn(sql)
        // FundAccounts' insert binds the name itself, while the one-off sealing in the same file still seals
        val holder = sources.mapValues { (_, text) -> text.replace("cipher.seal(account.entranceId, HOLDER_NAME, account.holderName),", "account.holderName.toByteArray(),") }
        assertThat(holder).isNotEqualTo(sources)
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columns, holder)).singleElement().asString()
            .endsWith("FundAccounts.kt writes money.fund_account.holder_name_sealed, not through the field cipher")
        val index = sources.mapValues { (_, text) -> text.replace("party.idValue?.let { cipher.index(party.entranceId, PARTY_ID_VALUE, identityIndexed(party.idType, it)) },", "party.idValue?.toByteArray(),") }
        assertThat(index).isNotEqualTo(sources)
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columns, index)).singleElement().asString()
            .endsWith("PartyIdentity.kt writes registry.party.id_value_index, not through the field cipher")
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
    fun `PM-SEC-005 registry's personal fields are in the register and sealed`() {
        val fields = listOf("registry.animal.vet_passport_no", "registry.management_contract.notary_deed",
            "registry.management_contract_clause.note",
            "registry.owner_user_rights.terms", "registry.book_declaration_decision.reason",
            "registry.book_access.purpose", "registry.owner_user_rights.document_ref")
        assertThat(Register.PERSONAL_FIELDS).containsAll(fields)
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: the gate finds each table's sealed write, and fires when it writes the plaintext column instead
        fields.forEach { field ->
            val column = field.substringAfterLast('.')
            val table = field.substringBeforeLast('.')
            val plain = sources.mapValues { (_, text) ->
                text.replace(Regex("""(?s)INSERT INTO ${Regex.escape(table)} \(.*?\)""")) { it.value.replace(Regex("""\b${column}_sealed\b"""), column) }
            }
            assertThat(plain).isNotEqualTo(sources)
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
        }
    }

    @Test
    fun `PM-SEC-005 a statement written as joined literals, with a trailing comma, is checked like any other`() {
        val ok = columnsIn("CREATE TABLE a.t (id uuid, phone text, phone_sealed bytea);")
        fun write(column: String, bound: String) =
            "val F = PersonalField(\"a.t.phone\")\njdbc.sql(\n    \"INSERT INTO a.t (id, \" +\n        \"$column) VALUES (?, ?)\",\n).params(id, $bound)"
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("ok.kt" to write("phone_sealed", "cipher.seal(e, F, v)")))).isEmpty()
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("x.kt" to write("phone_sealed", "v")))).containsExactly("x.kt writes a.t.phone_sealed, not through the field cipher")
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("x.kt" to write("phone", "v")))).containsExactly("x.kt writes a.t.phone in plaintext")
    }

    @Test
    fun `PM-SEC-005 a column named after a concatenated value is checked, and what cannot be read is a break`() {
        val ok = columnsIn("CREATE TABLE a.t (id uuid, at date, phone text, phone_sealed bytea);")
        fun write(before: String, column: String) =
            "val F = PersonalField(\"a.t.phone\")\n$before\njdbc.sql(\"INSERT INTO a.t (id, \" + columns + \", $column) VALUES (?, ?, ?)\").params(id, at, v)"
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("x.kt" to write("val columns = \"at\"", "phone")))).containsExactly("x.kt writes a.t.phone in plaintext")
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("x.kt" to write("val columns = \"at\"", "phone_sealed"))))
            .containsExactly("x.kt writes a.t.phone_sealed, not through the field cipher")
        assertThat(sealingBreaks(setOf("a.t.phone"), ok, mapOf("x.kt" to write("val columns = names()", "phone")))).contains("x.kt writes a.t in SQL the gate cannot read whole")
        // and on the application's own write: a plaintext column put after a concatenated value is found
        val field = "evidence.handover_pack.archive"
        val mutated = sources.mapValues { (_, text) ->
            text.replace("content_hash, stored_hash, archive_sealed) VALUES", "content_hash, \" + more + \", archive) VALUES")
                .replace("internal class HandoverPackStore", "private val more = \"stored_hash\"\ninternal class HandoverPackStore")
        }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), mutated)).singleElement().asString().endsWith("writes $field in plaintext")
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

    @Test
    fun `PM-SEC-005 the blob and the custodian are in the register and sealed`() {
        val fields = listOf("evidence.sealed_blob.bytes", "evidence.document.paper_custodian", "evidence.document.breach_description")
        assertThat(Register.PERSONAL_FIELDS).containsAll(fields)
        assertThat(Register.TABLES.getValue(DataCategory.DOCUMENTS)).contains("evidence.sealed_blob", "evidence.blob", "evidence.document")
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: each write is found, and the gate fires when it is not the cipher's
        mapOf(
            "cipher.sealBytes(entranceId, UPLOADED_FILE, bytes)" to "bytes",
            "cipher.seal(d.entranceId, PAPER_CUSTODIAN, it.custodian)" to "it.custodian.toByteArray()",
            "cipher.seal(d.entranceId, BREACH_DESCRIPTION, it.description)" to "it.description.toByteArray()",
        ).entries.zip(fields).forEach { (swap, field) ->
            val plain = sources.mapValues { (_, text) -> text.replace(swap.key, swap.value) }
            assertThat(plain).describedAs(field).isNotEqualTo(sources)
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field)
                .singleElement().asString().endsWith("writes ${field.substringBeforeLast('.')}.${field.substringAfterLast('.')}_sealed, not through the field cipher")
        }
    }

    @Test
    fun `PM-SEC-005 assembly's personal fields are in the register and sealed`() {
        val fields = listOf(
            "assembly.paper_decision.custodian", "assembly.protocol_archive.custodian", "assembly.proxy.bar_registration",
            "assembly.vote.correction", "assembly.agenda_removal.reason", "assembly.paper_decision.decision_text",
            "assembly.paper_decision.correction_reason", "assembly.agenda_item.necessary_reason", "assembly.assembly.urgency_reason",
            "assembly.agenda_item.text", "assembly.pending_agenda_item.text",
            "assembly.notice_posting.stated_agenda", "assembly.notice_release.stated_agenda", "assembly.notice_release.content",
        )
        assertThat(Register.PERSONAL_FIELDS).containsAll(fields)
        fields.forEach { assertThat(Register.TABLES.values.flatten()).contains(it.substringBeforeLast('.')) }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: each write is found, and the gate fires when it writes the plaintext column instead
        fields.forEach { field ->
            val table = field.substringBeforeLast('.')
            val column = field.substringAfterLast('.')
            val plain = sources.mapValues { (_, text) ->
                text.replace(Regex("""(INSERT INTO $table\s*\([^)]*)\b${column}_sealed\b"""), "$1$column")
                    // a release's two values go in one statement, so the column need not be the first one set
                    .replace(Regex("""(UPDATE $table SET [^"]*?)\b$column = NULL, ${column}_sealed = \?"""), "$1$column = ?")
            }
            assertThat(plain).describedAs(field).isNotEqualTo(sources)
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
        }
    }

    @Test
    fun `PM-SEC-005 policy's personal fields are in the register and sealed`() {
        val fields = listOf("policy.subject_request.reference", "policy.breach_incident.description")
        assertThat(Register.PERSONAL_FIELDS).containsAll(fields)
        fields.forEach { assertThat(Register.TABLES.values.flatten()).contains(it.substringBeforeLast('.')) }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: each write is found, and the gate fires when it writes the plaintext column instead
        fields.forEach { field ->
            val table = field.substringBeforeLast('.')
            val column = field.substringAfterLast('.')
            val plain = sources.mapValues { (_, text) ->
                text.replace(Regex("""(INSERT INTO $table\s*\([^)]*)\b${column}_sealed\b"""), "$1$column")
            }
            assertThat(plain).describedAs(field).isNotEqualTo(sources)
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
        }
    }

    @Test
    fun `PM-SEC-005 maintenance's personal fields are in the register and sealed`() {
        val fields = listOf(
            "maintenance.joint_meeting_representative.name", "maintenance.asset_contract.contractor", "maintenance.asset_inspection.inspector",
            "maintenance.work_quote.contractor", "maintenance.work_completion.contractor", "maintenance.defect_report.description",
            "maintenance.violation.description", "maintenance.violation_step.note", "maintenance.access_answer.refusal_reason",
            "maintenance.access_escalation.note", "maintenance.energy_programme_stage.note", "maintenance.technical_passport.issuer",
            "maintenance.work_order.description",
        )
        assertThat(Register.PERSONAL_FIELDS.filter { it.startsWith("maintenance.") }).containsExactlyInAnyOrderElementsOf(fields)
        fields.forEach { assertThat(Register.TABLES.values.flatten()).contains(it.substringBeforeLast('.')) }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: each write is found, and the gate fires when it writes the plaintext column instead
        fields.forEach { field ->
            val table = field.substringBeforeLast('.')
            val column = field.substringAfterLast('.')
            val plain = sources.mapValues { (_, text) ->
                text.replace(Regex("""(INSERT INTO $table\s*\([^)]*)\b${column}_sealed\b"""), "$1$column")
            }
            assertThat(plain).describedAs(field).isNotEqualTo(sources)
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
        }
    }

    @Test
    fun `PM-SEC-005 agent's personal fields are in the register and sealed`() {
        val fields = listOf(
            "agent.interaction.prompt", "agent.interaction.question", "agent.interaction.reply", "agent.interaction.output",
            "agent.interaction.released", "agent.proposal.content", "agent.processing_mode_log.reason", "agent.escalation_mark.reason",
        )
        assertThat(Register.PERSONAL_FIELDS).containsAll(fields)
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: each new write is found, and the gate fires when its value is not the cipher's
        mapOf(
            "prompt?.let { cipher.seal(r.entranceId, PROMPT, it) }" to "prompt?.toByteArray()",
            "question?.let { cipher.seal(r.entranceId, QUESTION, it) }" to "question?.toByteArray()",
            "reply?.let { cipher.seal(r.entranceId, REPLY, it) }" to "reply?.toByteArray()",
            "output?.let { cipher.seal(r.entranceId, OUTPUT, it) }" to "output?.toByteArray()",
            "released?.let { cipher.seal(r.entranceId, RELEASED, it) }" to "released?.toByteArray()",
            "cipher.seal(request.entranceId, CONTENT, proposal.text)" to "proposal.text.toByteArray()",
            "cipher.seal(entranceId, MODE_REASON, reason)" to "reason.toByteArray()",
            "cipher.seal(entranceId, CLOSE_REASON, reason)" to "reason.toByteArray()",
        ).entries.zip(fields).forEach { (swap, field) ->
            val plain = sources.mapValues { (_, text) -> text.replace(swap.key, swap.value) }
            assertThat(plain).describedAs(field).isNotEqualTo(sources)
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field)
                .singleElement().asString().endsWith("writes ${field}_sealed, not through the field cipher")
        }
        // and when a write gives the plaintext column the value again
        val unsealed = sources.mapValues { (_, text) -> text.replace("cls, prompt_sealed,", "cls, prompt,") }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), unsealed)).singleElement().asString().endsWith("writes agent.interaction.prompt in plaintext")
    }

    @Test
    fun `PM-SEC-005 evidence's personal fields are in the register and sealed`() {
        val evidence = Register.PERSONAL_FIELDS.filter { it.startsWith("evidence.") }
        assertThat(evidence).contains("evidence.document.signed_by")
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: who signed has one write, the one-off sealing, and the gate fires when it is not the cipher's
        val plain = sources.mapValues { (_, text) -> text.replace("sealedAndOpened(row.entranceId, SIGNED_BY, it)", "it.toByteArray()") }
        assertThat(plain).isNotEqualTo(sources)
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).singleElement().asString()
            .endsWith("writes evidence.document.signed_by_sealed, not through the field cipher")
    }

    @Test
    fun `PM-SEC-005 identity_org's personal fields are in the register and sealed`() {
        val fields = listOf("identity_org.association_body.composition", "identity_org.board_service_refusal.reason")
        assertThat(Register.PERSONAL_FIELDS).containsAll(fields)
        assertThat(Register.PERSONAL_FIELDS.filter { it.startsWith("identity_org.") }).containsExactlyInAnyOrderElementsOf(fields)
        assertThat(Register.TABLES.getValue(DataCategory.MANAGEMENT_BODIES)).contains("identity_org.association_body", "identity_org.board_service_refusal")
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: each write is found, and the gate fires when it writes the plaintext column instead
        fields.forEach { field ->
            val table = field.substringBeforeLast('.')
            val column = field.substringAfterLast('.')
            val plain = sources.mapValues { (_, text) ->
                text.replace(Regex("""(INSERT INTO $table\s*\([^)]*)\b${column}_sealed\b"""), "$1$column")
            }
            assertThat(plain).describedAs(field).isNotEqualTo(sources)
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
        }
    }

    @Test
    fun `PM-SEC-005 money's personal fields are in the register and sealed`() {
        val fields = listOf(
            "money.fund_handover_signature.signature", "money.fund_disbursement.emergency_justification", "money.fund_disbursement.urgent_reason",
            "money.fund_disbursement.cancel_reason", "money.charge_note.reason", "money.monthly_report_correction.reason",
        )
        assertThat(Register.PERSONAL_FIELDS).containsAll(fields)
        fields.forEach { assertThat(Register.TABLES.getValue(DataCategory.PAYMENTS)).contains(it.substringBeforeLast('.')) }
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: each new write is found, and the gate fires when it writes the plaintext column instead
        fields.forEach { field ->
            val table = field.substringBeforeLast('.')
            val column = field.substringAfterLast('.')
            val plain = sources.mapValues { (_, text) ->
                text.replace(Regex("""((?:INSERT INTO $table\s*\(|UPDATE $table SET)[^")]*)\b${column}_sealed\b"""), "$1$column")
            }
            assertThat(plain).describedAs(field).isNotEqualTo(sources)
            assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).describedAs(field).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
        }
    }

    @Test
    fun `PM-SEC-005 money's personal fields are in the register and sealed - the firm invoice's description`() {
        val field = "money.firm_invoice.description"
        assertThat(Register.PERSONAL_FIELDS).contains(field)
        assertThat(Register.TABLES.getValue(DataCategory.PAYMENTS)).contains("money.firm_invoice")
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: the ledger's write is found, and the gate fires when it writes the plaintext column instead
        val plain = sources.mapValues { (_, text) -> text.replace("mandate_id, period, description_sealed,", "mandate_id, period, description,") }
        assertThat(plain).isNotEqualTo(sources)
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).isNotEmpty().allMatch { it.endsWith("writes $field in plaintext") }
    }

    @Test
    fun `PM-SEC-005 money's personal fields are in the register and sealed - the enforcement packet's decision text`() {
        val field = "money.enforcement_packet.decision_text"
        assertThat(Register.PERSONAL_FIELDS).contains(field)
        assertThat(Register.TABLES.getValue(DataCategory.PAYMENTS)).contains("money.enforcement_packet")
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), sources)).isEmpty()
        // not vacuous: the packet's writes are found, and the gate fires when one binds the words instead of the cipher's bytes
        val plain = sources.mapValues { (_, text) -> text.replace("val sealed = cipher.seal(contents.entranceId, PACKET_TEXT, contents.decision.text)", "val sealed = contents.decision.text") }
        assertThat(plain).isNotEqualTo(sources)
        assertThat(sealingBreaks(Register.PERSONAL_FIELDS, columnsIn(sql), plain)).isNotEmpty()
            .allMatch { it.endsWith("writes money.enforcement_packet.decision_text_sealed, not through the field cipher") }
    }
}
