package zues.app.assembly

import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.PersonalField
import java.util.UUID

/**
 * [AssemblyRows] for the tests that watch rows on a mocked [JdbcAggregateTemplate]: no cipher, so a row is kept as it
 * was handed in. Sealing is proved on a real Postgres (AssemblySealingIT).
 */
class RowsOnAggregates(private val aggregates: JdbcAggregateTemplate) : AssemblyRows {
    override fun insert(row: PaperDecision, basisWith: (keeper: String, text: String) -> String): PaperDecision {
        val basis = basisWith("sealed", row.decisionText!!)
        return aggregates.insert(row.copy(basis = basis, basisHash = sha256Hex(basis)))
    }

    override fun insert(row: Assembly): Assembly = aggregates.insert(row)
    override fun insert(row: AgendaItem): AgendaItem = aggregates.insert(row)
    override fun insert(row: ProtocolArchive): ProtocolArchive = aggregates.insert(row)
    override fun insert(row: Vote): Vote = aggregates.insert(row)
    override fun insert(row: Proxy): Proxy = aggregates.insert(row)
    override fun insert(row: NoticePosting, asRelease: ByteArray?): NoticePosting = aggregates.insert(row)
    override fun insert(row: NoticeRelease): NoticeRelease = aggregates.insert(row)
    override fun holdsItsContent(row: NoticeRelease): Boolean = sha256Hex(row.content!!) == row.contentHash
    override fun open(entranceId: UUID, field: PersonalField, sealed: ByteArray?, plaintext: String?): String? = plaintext
}
