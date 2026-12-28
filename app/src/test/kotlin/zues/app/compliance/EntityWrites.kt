package zues.app.compliance

/**
 * The sealing gate's reading of writes through Spring Data (PM-SEC-005, PM-SEC-010; ADR-017 §2.4): a row written by
 * `insert`, `update` or `save` carries no SQL text, so the columns it gives a value are read off the entity's `@Table`
 * class. A source scan, like the rest of the gate. It takes a write of a sealed table's entity to be sound only if:
 *  - a new row (`insert`, or anything that is not a copy) names the plaintext property `= null`;
 *  - a rewrite (`update`, `save`) of a `x.copy(…)` leaves the plaintext property alone, or names it `= null`;
 *  - the `…Sealed` property, where named, is given the field cipher's own seal under the field's constant.
 * A write whose row type cannot be read, in a module that has such an entity, is a break rather than a pass — unless it
 * is a rewrite of a copy that names no such property of any entity, which can give none a value. So are a chain of calls
 * on a sealed row, two data classes sharing a sealed row's name, and a function whose declarations disagree on its type.
 */
internal class EntityWrites(code: Map<String, String>) {

    private companion object {
        val COMMENT = Regex("""(?s)/\*.*?\*/|(?<!:)//[^\n]*""")
        val stripped = mutableMapOf<String, String>()     // the gate's tests read the same files over and over
    }

    private val sources = code.mapValues { (_, text) -> stripped.getOrPut(text) { text.replace(COMMENT, " ") } }

    /** Each `data class`'s `@Table` name, and every entity's properties as `property -> column`. */
    private class Entity(val file: String, val table: String, val columns: Map<String, String>)

    private val declarations: Map<String, List<Entity>> = sources.flatMap { (file, text) ->
        Regex("""(?:@Table\(\s*(?:(?:name|value)\s*=\s*)?"([\w.]+)"\s*\)\s*)?\bdata\s+class\s+(\w+)\s*\(""").findAll(text).map { m ->
            val name = m.groupValues[2]
            val properties = arguments(text.substring(m.range.last + 1)).mapNotNull { item ->
                val property = Regex("""\bva[lr]\s+(\w+)\s*:""").find(item)?.groupValues?.get(1) ?: return@mapNotNull null
                property to (Regex("""@Column\(\s*"(\w+)"""").find(item)?.groupValues?.get(1) ?: snake(property))
            }.toMap()
            name to Entity(file, m.groupValues[1].ifEmpty { snake(name) }, properties)
        }.toList()
    }.groupBy({ it.first }, { it.second })

    /** Each Spring Data repository's entity: `interface X : ListCrudRepository<E, UUID>`. */
    private val repositories: Map<String, String> = sources.values.flatMap { text ->
        Regex("""\binterface\s+(\w+)\s*:\s*\w*Repository<\s*(\w+)""").findAll(text)
            .map { it.groupValues[1] to it.groupValues[2] }.toList()
    }.toMap()

    /** What each function asked about is declared to return: none where it cannot be read, several where they disagree. */
    private val returns = mutableMapOf<String, Set<String>>()

    /**
     * The breaks of the [fields] whose plaintext column an entity maps, and in [written] each table a write was found of.
     * [ciphered] answers whether an expression at a place in a file is the cipher's own seal of a field.
     */
    // Rule: PM-SEC-005 — a field the register marks personal; Rule: PM-SEC-010 — never written in plaintext
    fun breaks(fields: Set<String>, written: MutableSet<String>, ciphered: (String, String, String, Int) -> Boolean): List<String> {
        // entity name -> (plaintext property -> field), for the entities that could carry a marked field in plaintext
        val rows = declarations.flatMap { (name, entities) ->
            entities.mapNotNull { entity ->
                val mine = fields.filter { field ->
                    val table = field.substringBeforeLast('.')
                    entity.table == table || (entity.table == table.substringAfter('.') && "/${table.substringBefore('.')}/" in entity.file)
                }.mapNotNull { field -> entity.columns.entries.firstOrNull { it.value == field.substringAfterLast('.') }?.let { it.key to field } }
                if (mine.isEmpty()) null else Triple(name, entity.file, mine.toMap())
            }
        }
        val sealed = rows.associate { it.first to it.third }
        val modules = rows.map { it.second.substringBeforeLast('/') }.toSet()
        val properties = sealed.values.flatMap { it.keys }.flatMap { listOf(it, "${it}Sealed") }.toSet()
        // a write names its row's class by the simple name alone, so a sealed row's must be its only one
        val breaks = sealed.keys.filter { declarations.getValue(it).size > 1 }
            .map { name -> "${declarations.getValue(name).joinToString { it.file }} each declare a data class $name, a sealed row's name: the gate cannot tell them apart" }
            .toMutableList()
        sources.forEach { (file, text) ->
            val templates = if ("JdbcAggregate" in text) declared(text, "JdbcAggregate(?:Template|Operations)") else emptySet()
            val repos = repositories.keys.filter { it in text }.flatMap { repo -> declared(text, repo).map { it to repositories.getValue(repo) } }.toMap()
            (templates + repos.keys).forEach { receiver ->
                val verbs = if (receiver in templates) "insert|insertAll|update|updateAll|save|saveAll" else "save|saveAll"
                Regex("""\b$receiver\s*\.\s*($verbs)\s*\(""").findAll(text).forEach { call ->
                    val argument = arguments(text.substring(call.range.last + 1)).firstOrNull().orEmpty()
                    val type = if (receiver in templates) typeOf(argument, text, call.range.first) else repos.getValue(receiver)
                    val verb = call.groupValues[1]
                    val rewrite = !verb.startsWith("insert") && Regex("""^\w+\.copy\(""").containsMatchIn(argument)
                    val chained = chained(argument)        // what follows the first call may set the field again
                    if (type == null) {
                        val untouched = rewrite && !chained && named(argument).keys.none { it in properties }
                        if (!untouched && file.substringBeforeLast('/') in modules) breaks += "$file writes `${argument.take(60)}` through Spring Data, a row the gate cannot type"
                        return@forEach
                    }
                    val marked = sealed[type] ?: return@forEach
                    if (chained) breaks += "$file writes a $type row through a chain the gate cannot read: `${argument.take(60)}`"
                    val set = if (rewrite || argument.startsWith("$type(") || Regex("""^\w+\.copy\(""").containsMatchIn(argument)) named(argument) else emptyMap()
                    marked.forEach { (property, field) ->
                        val table = field.substringBeforeLast('.')
                        val column = field.substringAfterLast('.')
                        val plain = set[property]
                        // a rewrite that names neither the field nor its seal is no evidence the gate checked a write of it
                        if (verb.startsWith("insert") || property in set || "${property}Sealed" in set) written += table
                        if (if (plain == null) !rewrite else plain != "null") breaks += "$file writes $table.$column in plaintext, through a $type row"
                        val seal = set["${property}Sealed"]
                        if (seal != null && seal != "null" && !ciphered(seal, field, text, call.range.first)) {
                            breaks += "$file writes $table.${column}_sealed through a $type row, not through the field cipher"
                        }
                    }
                }
            }
        }
        return breaks
    }

    /** The named arguments of the `copy(…)` or constructor [argument]. */
    private fun named(argument: String): Map<String, String> = arguments(argument.substringAfter('('))
        .mapNotNull { Regex("""(?s)^(\w+)\s*=(?!=)\s*(.*)$""").find(it) }.associate { it.groupValues[1] to it.groupValues[2].trim() }

    /** Whether anything follows the bracket that closes [argument]'s first call. */
    private fun chained(argument: String): Boolean {
        var depth = 0
        var quoted = false
        argument.forEachIndexed { i, c ->
            if (c == '"') quoted = !quoted
            if (quoted) return@forEachIndexed
            if (c == '(') depth++
            if (c == ')' && --depth == 0) return argument.substring(i + 1).isNotBlank()
        }
        return false
    }

    private fun declared(text: String, type: String): Set<String> = Regex("""\b(\w+)\s*:\s*(?:[\w.]+\.)?$type\b(?![<\w])""").findAll(text)
        .map { it.groupValues[1] }.toSet()

    /** The entity [argument] is: a constructor, a function's result, a name declared before [at], or a lambda's element. */
    private fun typeOf(argument: String, text: String, at: Int): String? {
        Regex("""^([A-Za-z]\w*)\(""").find(argument)?.let { return made(it.groupValues[1]) }
        val name = Regex("""^([a-z]\w*)(?:$|\.copy\()""").find(argument)?.groupValues?.get(1) ?: return null
        val before = text.take(at)
        val line = before.substringAfterLast('\n')
        if (name == "it" || Regex("""\b$name\s*->""").containsMatchIn(line)) return element(line, before)
        val declaration = Regex("""\b$name\s*(?::\s*([A-Z]\w*)|=\s*(?:\w+\.)*([A-Za-z]\w*)\()""").findAll(before).lastOrNull() ?: return null
        return declaration.groups[1]?.value ?: made(declaration.groupValues[2])
    }

    /** What a lambda on [line] is handed: what the call before it on the line makes, or what its list was mapped from. */
    private fun element(line: String, before: String): String? {
        // the nearest call that can be read decides; one whose declarations disagree leaves the element untypable
        Regex("""\b([A-Za-z]\w*)\(""").findAll(line).toList().asReversed().map { returnedBy(it.groupValues[1]) }
            .firstOrNull { it.isNotEmpty() }?.let { return it.singleOrNull() }
        val list = Regex("""\b(\w+)\s*\.\s*(?:map|forEach|onEach)\s*\{""").find(line)?.groupValues?.get(1) ?: return null
        val mapped = Regex("""\bval\s+$list\s*=[^\n]*\bmap\s*\{""").findAll(before).lastOrNull() ?: return null
        return Regex("""(?m)^\s*([A-Z]\w*)\(""").find(before, mapped.range.last)?.groupValues?.get(1)
    }

    /** A constructor's class, or what [call] is declared to return; null where unreadable or its declarations disagree. */
    private fun made(call: String): String? = returnedBy(call).singleOrNull()

    /** A constructor's own class, or each type a function [call] is declared — or its expression body shows — to return. */
    private fun returnedBy(call: String): Set<String> = if (call.first().isUpperCase()) setOf(call) else returns.getOrPut(call) {
        val declaration = Regex("""\bfun\s+(?:[\w.<>]+\.)?$call\s*\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)\s*(?::\s*([A-Z]\w*)|=\s*([A-Z]\w*)\()""")
        sources.values.asSequence().filter { "$call(" in it }.flatMap { declaration.findAll(it) }
            .mapNotNull { it.groups[1]?.value ?: it.groups[2]?.value }.toSet()
    }

    private fun snake(name: String) = name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase()
}

/** The comma-separated items of [list] up to the bracket that closes it; a string's brackets and commas do not count. */
internal fun arguments(list: String): List<String> {
    val out = mutableListOf(StringBuilder())
    var depth = 0
    var quoted = false
    for (c in list.replace(Regex("""//[^\n]*"""), "")) {
        if (c == '"') quoted = !quoted
        if (!quoted) {
            if (c in ")]}" && depth == 0) break
            if (c in "([{") depth++ else if (c in ")]}") depth--
            if (c == ',' && depth == 0) { out += StringBuilder(); continue }
        }
        out.last().append(c)
    }
    return out.map { it.toString().trim() }
}
