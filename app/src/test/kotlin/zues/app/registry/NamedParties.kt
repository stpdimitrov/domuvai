package zues.app.registry

import java.util.UUID

/** An in-memory [PartyIdentities] for a unit test: the names it is told, and every party registered through it. */
class NamedParties(vararg named: Pair<UUID, String>) : PartyIdentities {
    val registered = mutableListOf<NewParty>()
    private val names = named.toMap(mutableMapOf())
    var lookedUp = 0
        private set

    fun name(id: UUID, name: String) = apply { names[id] = name }

    override fun register(party: NewParty): UUID = party.id.also { registered += party; names[it] = party.fullName }

    override fun names(ids: Collection<UUID>): Map<UUID, String> {
        lookedUp++
        return ids.distinct().mapNotNull { id -> names[id]?.let { id to it } }.toMap()
    }

    override fun withIdentity(entranceId: UUID, idType: String?, idValue: String): List<UUID> =
        registered.filter { it.entranceId == entranceId && it.idValue != null && identityIndexed(it.idType, it.idValue) == identityIndexed(idType, idValue) }.map { it.id }
}
