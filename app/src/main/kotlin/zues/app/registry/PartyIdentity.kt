package zues.app.registry

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.util.Locale
import java.util.UUID

/** A party's name and identity number (ЕГН, ЛНЧ, БУЛСТАТ, passport) are personal data (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). */
internal val PARTY_NAME = PersonalField("registry.party.full_name")
internal val PARTY_ID_VALUE = PersonalField("registry.party.id_value")

/**
 * What the blind index of an identity number is taken over: the number trimmed and upper-cased, bound to its kind, so
 * an ЕГН and a passport number that read alike index apart (ADR-017 §2.3). A number with no kind is bound to none.
 */
// Rule: PM-SEC-010
internal fun identityIndexed(idType: String?, idValue: String): String = "${idType.orEmpty()}:${idValue.trim().uppercase(Locale.ROOT)}"

/** A party to register: the name and the identity number in plaintext, as given; they are stored only sealed. */
data class NewParty(
    val id: UUID,
    val entranceId: UUID,
    val fullName: String,
    val idType: String? = null,
    val idValue: String? = null,
    val importId: UUID? = null,
)

/**
 * The one home of a party's name and identity number in the registry (PM-SEC-010): written only sealed under the key
 * of the party's own entrance, opened for a read, and an identity number found only through its blind index — never
 * by its plaintext. The [Party] entity maps neither, so no repository save writes them past the sealing gate.
 */
interface PartyIdentities {
    fun register(party: NewParty): UUID

    /** The names of [ids], opened; an id the registry does not know is absent. The name only — never an identity number (PM-BOOK-011). */
    fun names(ids: Collection<UUID>): Map<UUID, String>

    /**
     * The parties of [entranceId] registered under this identity number, found by its blind index. The index is taken
     * under the entrance's key version in force, as every index is written; the keyring has no rotation yet, and a slice
     * that adds one must re-index `id_value_index` under the new version (or look up under every kept one) with it.
     */
    fun withIdentity(entranceId: UUID, idType: String?, idValue: String): List<UUID>
}

@Component
class JdbcPartyIdentities(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PartyIdentities {
    // Rule: PM-SEC-010 — the name and the identity number sealed under the party's entrance's key, the number indexed blind
    override fun register(party: NewParty): UUID {
        jdbc.update(
            """INSERT INTO registry.party (id, full_name_sealed, id_type, id_value_sealed, id_value_index, import_id, entrance_id)
               VALUES (?, ?, ?, ?, ?, ?, ?)""",
            party.id, cipher.seal(party.entranceId, PARTY_NAME, party.fullName), party.idType,
            party.idValue?.let { cipher.seal(party.entranceId, PARTY_ID_VALUE, it) },
            party.idValue?.let { cipher.index(party.entranceId, PARTY_ID_VALUE, identityIndexed(party.idType, it)) },
            party.importId, party.entranceId,
        )
        return party.id
    }

    // Rule: PM-SEC-010 — each name opened under its own party's entrance; a row not yet sealed is read as it stands
    // Rule: PM-BOOK-011 — the name only: the identity number is not read here
    override fun names(ids: Collection<UUID>): Map<UUID, String> {
        val distinct = ids.distinct()
        if (distinct.isEmpty()) return emptyMap()
        return jdbc.query(
            "SELECT id, entrance_id, full_name, full_name_sealed FROM registry.party WHERE id IN (${distinct.joinToString { "?" }})",
            { rs, _ ->
                val sealed = rs.getBytes(4)
                rs.getObject(1, UUID::class.java) to
                    (sealed?.let { cipher.open(rs.getObject(2, UUID::class.java), PARTY_NAME, it) } ?: rs.getString(3))
            },
            *distinct.toTypedArray(),
        ).toMap()
    }

    // Rule: PM-SEC-010 — an equality look-up on an encrypted field goes through its blind index, never the plaintext
    override fun withIdentity(entranceId: UUID, idType: String?, idValue: String): List<UUID> = jdbc.queryForList(
        "SELECT id FROM registry.party WHERE entrance_id = ? AND id_value_index = ? ORDER BY id",
        UUID::class.java, entranceId, cipher.index(entranceId, PARTY_ID_VALUE, identityIndexed(idType, idValue)),
    )
}

/**
 * The parties' names and identity numbers written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3),
 * sealed in place by the one-off `DOMUVAI_SEAL_EXISTING=1` command: each under the key of the party's own entrance,
 * opened again to prove it, the number indexed, and the plaintext emptied. A party with no entrance yet has no key to
 * be sealed under: it is named in the log, by id only, and left for the operator. A second run finds no row to seal.
 */
@Component
class PartyIdentityToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.party (full_name, id_value)"

    private class Plain(val id: UUID, val entranceId: UUID?, val fullName: String, val idType: String?, val idValue: String?)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int {
        val plain = jdbc.query(
            "SELECT id, entrance_id, full_name, id_type, id_value FROM registry.party WHERE full_name IS NOT NULL ORDER BY id FOR UPDATE",
            { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3), rs.getString(4), rs.getString(5)) },
        )
        val (keyed, unkeyed) = plain.partition { it.entranceId != null }
        if (unkeyed.isNotEmpty()) log.warn(
            "cipher: {} party name(s) and identity number(s) stay in plaintext, no entrance to seal under: {} — tie each party to its entrance, then run the command again (PM-SEC-010)",
            unkeyed.size, unkeyed.map { it.id },
        )
        return keyed.sumOf { row ->
            val entranceId = checkNotNull(row.entranceId)
            val updated = jdbc.update(
                """UPDATE registry.party SET full_name = NULL, full_name_sealed = ?, id_value = NULL, id_value_sealed = ?, id_value_index = ?
                    WHERE id = ? AND entrance_id = ? AND full_name_sealed IS NULL""",
                sealedAndOpened(cipher, entranceId, PARTY_NAME, row.fullName),
                row.idValue?.let { sealedAndOpened(cipher, entranceId, PARTY_ID_VALUE, it) },
                row.idValue?.let { cipher.index(entranceId, PARTY_ID_VALUE, identityIndexed(row.idType, it)) },
                row.id, entranceId,
            )
            // a row nothing was changed for stops the command, and the transaction rolls every row back
            check(updated == 1) { "the name of party ${row.id} was not sealed: the table let no change through; nothing is sealed" }
            updated
        }
    }

    private companion object {
        val log = org.slf4j.LoggerFactory.getLogger(PartyIdentityToSeal::class.java)
    }
}
