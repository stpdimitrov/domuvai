package zues.app.evidence

import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.kotlinModule
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID
import java.util.zip.ZipInputStream

class HandoverPackTest {

    private val json = JsonMapper.builder().addModule(kotlinModule()).addModule(JavaTimeModule()).build()
    private val entrance = UUID.randomUUID()
    private val on = LocalDate.parse("2026-12-22")
    private val protocol = "протокол на ОС".toByteArray()

    /** One file for each of the six parts the rule names — what each module hands over. */
    private fun everyPart() = listOf(
        PackFile(HandoverPart.BOOK, "book.json", mapOf("units" to listOf("ап. 1"))),
        PackFile(HandoverPart.PROTOCOLS, "decisions.json", emptyList<Any>()),
        PackFile(HandoverPart.PROTOCOLS, "documents/1.protocol", protocol),
        PackFile(HandoverPart.LEDGERS, "journal.json", mapOf("journals" to emptyList<Any>())),
        PackFile(HandoverPart.FUND_BALANCE, "fund.json", mapOf("balanceMinor" to 120_000L)),
        PackFile(HandoverPart.CONTRACTS, "management-contracts.json", emptyList<Any>()),
        PackFile(HandoverPart.COMPLIANCE_HISTORY, "deviations.json", emptyList<Any>()),
    )

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        generateSequence { zip.nextEntry }.associate { it.name to zip.readAllBytes() }
    }

    private fun sha(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test
    fun `PM-PMC-010 one export holds the book, protocols, ledgers, fund balance, contracts and compliance history, each hashed in the manifest`() {
        val pack = assemble(entrance, on, everyPart(), json)
        val files = unzip(pack.archive)

        assertThat(pack.manifest.map { it.part }.toSet()).containsAll(HandoverPart.entries.filter { it.required })
        assertThat(files.keys).contains("book/book.json", "protocols/documents/1.protocol", "fund_balance/fund.json", "manifest.json")
        assertThat(files["protocols/documents/1.protocol"]).isEqualTo(protocol)                    // the bytes as stored, never re-encoded
        pack.manifest.forEach { assertThat(sha(files.getValue(it.path))).describedAs(it.path).isEqualTo(it.sha256) }
        assertThat(String(files.getValue("manifest.json"))).isEqualTo(pack.basis).contains("PM-PMC-010", entrance.toString(), "2026-12-22")
        assertThat(pack.basisHash).isEqualTo(sha(pack.basis.toByteArray()))
        assertThat(pack.contentHash).isEqualTo(sha(pack.archive))
    }

    @Test
    fun `PM-PMC-010 the same records give the same pack, byte for byte, whatever order the modules answer in`() {
        assertThat(assemble(entrance, on, everyPart().reversed(), json).contentHash).isEqualTo(assemble(entrance, on, everyPart(), json).contentHash)
    }

    @Test
    fun `PM-PMC-010 a pack missing a part the rule names is not produced - incomplete is not a handover`() {
        HandoverPart.entries.filter { it.required }.forEach { part ->
            assertThatThrownBy { assemble(entrance, on, everyPart().filter { it.part != part }, json) }
                .describedAs(part.name).isInstanceOf(IllegalStateException::class.java).hasMessageContaining(part.name)
        }
    }

    @Test
    fun `PM-PMC-010 nothing commercial reaches the pack - it is assembled from the entrance's records alone`() {
        // The assembly takes the entrance, the day and its files: no invoice, no dispute, no firm's standing is a parameter,
        // so none can refuse it. The firm's contract, ended or in dispute, is one more file handed over.
        val ended = PackFile(HandoverPart.CONTRACTS, "firm-contract.json", mapOf("validTo" to "2026-12-01", "disputed" to true))
        val pack = assemble(entrance, on, everyPart() + ended, json)
        assertThat(unzip(pack.archive)).containsKey("contracts/firm-contract.json")
        assertThat(::assemble.parameters.map { it.name }).containsExactly("entranceId", "on", "files", "json")
    }
}
