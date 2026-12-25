package zues.app.evidence

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import java.util.zip.ZipInputStream

/** The case file's bundle, pure (Rule: PM-DOC-006): its order, its index, its bytes. */
class CaseFileTest {

    private val unit = "unit:${UUID.randomUUID()}"

    private fun doc(kind: DocumentKind, storedAt: String, content: String, version: Int = 1, report: ByteArray? = null) = CaseFileDocument(
        StoredDocument(
            UUID.randomUUID(), UUID.randomUUID(), unit, kind, sha(content.toByteArray()), "application/pdf", UUID.randomUUID(), Instant.parse(storedAt),
            UUID.randomUUID(), version, null, null, null,
            report?.let { SignatureEvidence("Валидатор ООД", Instant.parse(storedAt), "TOTAL-PASSED", "application/xml", sha(it)) }, null, null,
        ),
        content.toByteArray(), report,
    )

    private fun sha(b: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b))
    private fun unzip(a: ByteArray) = ZipInputStream(ByteArrayInputStream(a)).use { z -> generateSequence { z.nextEntry }.map { it.name to z.readAllBytes() }.toList() }

    @Test
    fun `PM-DOC-006 export case file for arrears - every document in chronological order with an index of date, kind, title and hash`() {
        val certificate = doc(DocumentKind.CERTIFICATE, "2026-11-30T23:30:00Z", "сертификат")   // 1 December in Sofia
        val notice = doc(DocumentKind.NOTICE, "2026-10-01T08:00:00Z", "покана", report = "<report/>".toByteArray())
        val filing = doc(DocumentKind.FILING, "2026-11-02T08:00:00Z", "заявление", version = 2)

        val bundle = composeCaseFile(CaseMatter.ARREARS, unit, listOf(certificate, notice, filing))
        val files = unzip(bundle.archive)

        assertThat(files.map { it.first }).containsExactly(
            "000-index.csv", "001-2026-10-01-notice-v1.pdf", "001-2026-10-01-notice-v1-signature-report.xml",
            "002-2026-11-02-filing-v2.pdf", "003-2026-12-01-certificate-v1.pdf",
        )
        assertThat(String(files[1].second)).isEqualTo("покана")       // the bytes as stored
        assertThat(bundle.index.map { it.documentId }).containsExactly(notice.document.id, filing.document.id, certificate.document.id)
        val index = String(files[0].second).lines()
        assertThat(index[0]).isEqualTo("no,date,kind,title,document_id,file,sha256")
        assertThat(index[2]).isEqualTo("2,2026-11-02,FILING,FILING v2,${filing.document.id},002-2026-11-02-filing-v2.pdf,${sha("заявление".toByteArray())}")
        assertThat(index[4]).contains("ARREARS", unit, "3 documents")
        assertThat(bundle.indexHash).isEqualTo(sha(files[0].second))
        assertThat(bundle.contentHash).isEqualTo(sha(bundle.archive))
        // pure: the same documents, in any order handed, give the same bytes
        assertThat(composeCaseFile(CaseMatter.ARREARS, unit, listOf(filing, notice, certificate)).archive).isEqualTo(bundle.archive)
    }

    @Test
    fun `PM-DOC-006 export case file for expulsion - a matter with no document has nothing to bundle`() {
        assertThatThrownBy { composeCaseFile(CaseMatter.EXPULSION, unit, emptyList()) }.isInstanceOf(NoSuchElementException::class.java)
        // the entity names the matter; anything else reaches neither the index nor the file name
        assertThatThrownBy { composeCaseFile(CaseMatter.EXPULSION, "unit:x\"\r\n", emptyList()) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
