package zues.app.assembly

import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.PersonalField
import java.util.UUID

/**
 * [AssemblyRows] for the tests that watch rows on a mocked [JdbcAggregateTemplate]: no cipher, so a row is kept as it
 * was handed in. Sealing is proved on a real Postgres (AssemblySealingIT).
 */
class RowsOnAggregates(private val aggregates: JdbcAggregateTemplate) : AssemblyRows {
    override fun insert(row: PaperDecision, basisWith: (String) -> String): PaperDecision {
        val basis = basisWith("sealed")
        return aggregates.insert(row.copy(basis = basis, basisHash = sha256Hex(basis)))
    }

    override fun insert(row: ProtocolArchive): ProtocolArchive = aggregates.insert(row)
    override fun insert(row: Vote): Vote = aggregates.insert(row)
    override fun insert(row: Proxy): Proxy = aggregates.insert(row)
    override fun open(entranceId: UUID, field: PersonalField, sealed: ByteArray?, plaintext: String?): String? = plaintext
}
