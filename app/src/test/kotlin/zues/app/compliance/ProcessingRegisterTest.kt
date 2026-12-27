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
    private fun tablesIn(ddl: String): Map<String, Set<String>> {
        val plain = ddl.replace(Regex("""--[^\n]*|'(?:[^']|'')*'"""), " ")   // a comment or a literal may hold a bracket or a comma
        val created = Regex("""(?i)\bcreate\s+table\s+(?:if\s+not\s+exists\s+)?(\w+\.\w+)\s*\(""").findAll(plain).associate { m ->
            m.groupValues[1].lowercase() to items(plain, m.range.last + 1).mapNotNull { Regex("""^\s*([a-z_][a-z0-9_]*)\s""").find(it)?.groupValues?.get(1) }.toSet()
        }
        val added = Regex("""(?is)alter table (?:if exists )?(\w+\.\w+)(.*?);""").findAll(plain).flatMap { m ->
            Regex("""(?i)add column (?:if not exists )?(\w+)""").findAll(m.groupValues[2]).map { m.groupValues[1].lowercase() to it.groupValues[1].lowercase() }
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
}
