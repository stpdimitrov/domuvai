package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.kernel.Language
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

private const val AG_ISSUER = "https://id.example.test/realms/domuvai"

/** The association agreement generated from the stored agreement and kept as evidence, the tables and evidence mocked (PM-GOV-013, PM-SYS-003). */
class AssociationAgreementDocumentTest {

    private val store: AssociationStore = mock()
    private val documents: AssociationAgreementDocuments = mock()
    private val entrance = UUID.randomUUID()
    private val founder = UUID.randomUUID()
    private val manager = Asking(Login(AG_ISSUER, "manager"), UUID.randomUUID())
    private val owner = Asking(Login(AG_ISSUER, "owner"), UUID.randomUUID())
    private val operator = Asking(Login(AG_ISSUER, "operator"), null)
    private val roles = RoleSource { who, at, _ -> if (who == manager) setOf(Held(Role.BM, at)) else if (who == owner) setOf(Held(Role.OWN, at)) else emptySet() }
    private val policy = Policy(listOf(roles, Administrators(AG_ISSUER, "operator")))
    private val clock = Clock.fixed(Instant.parse("2027-05-31T21:30:00Z"), ZoneOffset.UTC)
    private val service = AssociationAgreementGeneration(store, documents, policy, clock)

    private val agreement = AssociationAgreement(
        UUID.randomUUID(), entrance, "Сдружение Изгрев 5", "София, ул. Изгрев 5", "обновяване на сградата", "с мнозинство от 67%",
        listOf(AssociationBody("Общо събрание", "всички членове", "решава по устава"), AssociationBody("Управителен съвет", "трима членове", "три години")),
        listOf(AssociationFounder(founder, BigDecimal("67.5"))), LocalDate.parse("2027-05-01"), BigDecimal("67.5"), BigDecimal("67"),
        "h", "1.9", "e", Instant.parse("2027-05-01T10:00:00Z"),
    )
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun `PM-GOV-013 the document generator produces the agreement from stored data - name, seat, purpose, decision order, each body's composition and mandate`() {
        val text = String(renderAssociationAgreement(Language.BG, agreement), Charsets.UTF_8)
        assertThat(text).contains(
            "Наименование: Сдружение Изгрев 5", "Седалище: София, ул. Изгрев 5", "Цел: обновяване на сградата",
            "Ред за вземане на решения: с мнозинство от 67%", "5.1. Общо събрание", "Състав: всички членове", "Мандат: решава по устава",
            "5.2. Управителен съвет", "Състав: трима членове", "Мандат: три години", "Дата на споразумението: 2027-05-01", "$founder: 67.5%",
        )
        assertThat(renderAssociationAgreement(Language.BG, agreement)).isEqualTo(renderAssociationAgreement(Language.BG, agreement.copy()))   // the same bytes
    }

    @Test
    fun `PM-GOV-013 a stored agreement missing any field generates nothing and names the missing fields`() {
        assertThat(missingAgreementFields(agreement)).isEmpty()
        val lacking = agreement.copy(seat = " ", decisionOrder = "", bodies = listOf(AssociationBody("УС", "", "три години")))
        assertThat(missingAgreementFields(lacking)).containsExactly("seat", "decisionOrder", "bodies[0].composition")
        assertThat(missingAgreementFields(agreement.copy(name = "", purpose = "", bodies = emptyList()))).containsExactly("name", "purpose", "bodies")
        whenever(store.of(entrance)).thenReturn(lacking)
        assertThatThrownBy { service.generate(manager, entrance, null) }.isInstanceOf(AssociationAgreementIncomplete::class.java)
            .satisfies({ assertThat((it as AssociationAgreementIncomplete).missing).containsExactly("seat", "decisionOrder", "bodies[0].composition") })
        verify(documents, never()).store(any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun `PM-GOV-013 the generated agreement is stored as evidence with its hash, once, by the manager as its author`() {
        whenever(store.of(entrance)).thenReturn(agreement)
        val bytes = renderAssociationAgreement(Language.BG, agreement)
        val doc = AgreementDocument(UUID.randomUUID(), sha(bytes))
        whenever(documents.store(eq(entrance), eq(agreement.agreementId), eq(bytes), eq(manager.party!!), anyOrNull())).thenReturn(doc)
        val first = service.generate(manager, entrance, Language.BG)
        assertThat(first).isEqualTo(GeneratedAgreement(agreement.agreementId, doc.documentId, sha(bytes), stored = true))

        whenever(documents.latest(entrance, agreement.agreementId)).thenReturn(doc)
        assertThat(service.generate(manager, entrance, null)).isEqualTo(first.copy(stored = false))   // the same bytes: nothing stored twice
        verify(documents).store(any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun `PM-SYS-003 the agreement is a statutory document, produced in Bulgarian only`() {
        whenever(store.of(entrance)).thenReturn(agreement)
        assertThatThrownBy { service.generate(manager, entrance, Language.EN) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-SYS-003")
        verify(documents, never()).store(any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun `PM-GOV-013 an owner and the administrator, who is no registered person, generate nothing, and no agreement is a 404`() {
        whenever(store.of(entrance)).thenReturn(agreement)
        assertThatThrownBy { service.generate(owner, entrance, null) }.isInstanceOf(AgreementGenerationRefused::class.java)
        assertThatThrownBy { service.generate(operator, entrance, null) }.isInstanceOf(AgreementGenerationRefused::class.java)
        whenever(store.of(entrance)).thenReturn(null)
        assertThatThrownBy { service.generate(manager, entrance, null) }.isInstanceOf(NoSuchElementException::class.java)
        verify(documents, never()).store(any(), any(), any(), any(), anyOrNull())
    }
}
