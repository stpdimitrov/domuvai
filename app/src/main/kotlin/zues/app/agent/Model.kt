package zues.app.agent

import java.util.UUID

/** Which model answered: kept on every interaction (PM-AI-007). */
data class ModelIdentity(val provider: String, val modelId: String, val version: String)

/**
 * The one port to a model (ADR-016 §2.9); providers are adapters behind it, none chosen yet (§6). Null is "nothing to
 * say". With no adapter present the dispatcher runs [OffModel].
 */
interface ModelPort {
    val identity: ModelIdentity
    /** Where the adapter runs (PM-AI-013): none marked is admitted by no processing mode. */
    val locality: Locality? get() = null
    fun complete(prompt: String): String?
}

/** The model switched off: it answers nothing, so every path yields the not-in-records answer and is still logged. */
object OffModel : ModelPort {
    override val identity = ModelIdentity("off", "off", "off")
    override fun complete(prompt: String): String? = null
}

/**
 * One interaction as a handler sees it; the dispatcher keeps all of it (PM-AI-007): the records it [retrieved] for the
 * answer, and one call of the model — the prompt as sent and the reply as it came, whatever the handler then makes of it.
 */
interface AgentCall {
    fun retrieved(sourceIds: Collection<UUID>)
    /** A read the owning module refused the asking person by [ruleId] — not cited, but kept as evidence (PM-AI-006). */
    fun withheld(ruleId: String, what: String)
    /** Personal values the handler read — names, addresses — that the model is sent only as tokens (PM-AI-013). */
    fun personal(values: Collection<String>) {}
    fun complete(prompt: String): String?
}

/** What the person is told when the records hold no answer, or the output could not be traced (PM-AI-005, PM-AI-004). */
const val NOT_IN_RECORDS: String = "Това не е в документите на тази етажна собственост."
