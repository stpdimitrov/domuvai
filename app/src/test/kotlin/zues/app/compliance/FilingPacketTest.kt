package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.evidence.DocumentKind
import zues.app.evidence.StoredDocument
import zues.app.identity_org.ExecutiveForm
import zues.app.money.AdoptedLine
import zues.app.policy.Role
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The municipal filing packet assembled from each module's answer, every element present or named missing (PM-REG-003). */
class FilingPacketTest {

    private val entrance = UUID.randomUUID()
    private val task = StatutoryTask(UUID.randomUUID(), entrance, "PM-REG-001", "2026-11-02", LocalDate.parse("2026-12-02"), "b", "h", "1.3", "e", Instant.EPOCH)
    private val condominium = CondominiumIdentifier(UUID.randomUUID(), "А", "ул. Шипка 7, София", cadastralId = "68134.100.7")
    private val form = FormOfManagement("GA", ExecutiveForm.MANAGER)
    private val manager = BodyMember(UUID.randomUUID(), Role.BM, false, UUID.randomUUID(), "Мария Иванова", "+359 888 000 000", null)
    private val fund = listOf(AdoptedLine("MANAGEMENT", "PER_UNIT", rateMinor = 1500), AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 120000))
    private val protocol = document(DocumentKind.PROTOCOL)

    private fun document(kind: DocumentKind, of: UUID = entrance) = StoredDocument(
        UUID.randomUUID(), of, "assembly:${UUID.randomUUID()}", kind, "hash", "application/pdf", UUID.randomUUID(), Instant.EPOCH,
        UUID.randomUUID(), 1, null, null, null, null, null, null,
    )

    private fun missing(packet: FilingPacket) = packet.items.filterNot { it.present }.map { it.element }

    @Test
    fun `PM-REG-003 with every element served the packet assembles all five and is complete`() {
        val packet = filingPacket(task, condominium, form, listOf(manager), fund, protocol)

        assertThat(packet.complete).isTrue()
        assertThat(packet.items.map { it.element }).containsExactly(*PacketElement.entries.toTypedArray())
        assertThat(packet.items).allMatch { it.present && it.missing == null }
        assertThat(packet.legalDate).isEqualTo(LocalDate.parse("2026-11-02"))
        assertThat(packet.condominium).isEqualTo(condominium)
        assertThat(packet.form).isEqualTo(form)
        assertThat(packet.members).containsExactly(manager)
        assertThat(packet.repairFund).containsExactly(AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 120000))
        assertThat(packet.protocolDocumentId).isEqualTo(protocol.id)
        assertThat(packet.protocolSource).isEqualTo(ProtocolSource.DOCUMENT)
        assertThat(packet.items[4].notCheckable).contains("certified")
    }

    @Test
    fun `PM-REG-003 an e-mail alone is a contact, and the building carries the identifiers the registry stores`() {
        val packet = filingPacket(task, condominium, form, listOf(manager.copy(phone = null, email = "m@example.test")), fund, protocol)
        assertThat(packet.complete).isTrue()
        assertThat(packet.condominium?.cadastralId).isEqualTo("68134.100.7")
        assertThat(packet.condominium?.eisCode).isNull()
    }

    @Test
    fun `PM-REG-003 with no document named the mandates' electing protocol is named, but the element stays missing until its copy is attached`() {
        val board = listOf(
            manager.copy(role = Role.MB, protocolRef = "Протокол ОС 1/2026-11-02"),
            manager.copy(mandateId = UUID.randomUUID(), role = Role.MB, protocolRef = "Протокол ОС 1/2026-11-02"),
        )
        val packet = filingPacket(task, condominium, form, board, fund, null)
        assertThat(packet.complete).isFalse()
        assertThat(missing(packet)).containsExactly(PacketElement.CERTIFIED_PROTOCOL)
        assertThat(packet.items[4].missing).contains("copy is not attached")
        assertThat(packet.protocolSource).isEqualTo(ProtocolSource.MANDATES)
        assertThat(packet.protocolRefs).containsExactly("Протокол ОС 1/2026-11-02")
        assertThat(packet.protocolDocumentId).isNull()
        assertThat(packet.items[4].notCheckable).contains("not checkable").contains("not attached")

        val oneUnreferenced = filingPacket(task, condominium, form, board + manager.copy(mandateId = UUID.randomUUID()), fund, null)
        assertThat(oneUnreferenced.protocolSource).isEqualTo(ProtocolSource.NONE)
        assertThat(missing(oneUnreferenced)).containsExactly(PacketElement.CERTIFIED_PROTOCOL)
        assertThat(oneUnreferenced.items[4].missing).contains("1 mandate(s)")
    }

    @Test
    fun `PM-REG-003 a document named overrides the mandates, and one not stored is missing — never a fall back to the mandates`() {
        val elected = manager.copy(protocolRef = "Протокол ОС 1/2026-11-02")
        val overridden = filingPacket(task, condominium, form, listOf(elected), fund, protocol)
        assertThat(overridden.protocolSource).isEqualTo(ProtocolSource.DOCUMENT)
        assertThat(overridden.protocolDocumentId).isEqualTo(protocol.id)

        val notStored = filingPacket(task, condominium, form, listOf(elected), fund, null, documentNamed = true)
        assertThat(notStored.protocolSource).isEqualTo(ProtocolSource.DOCUMENT)
        assertThat(missing(notStored)).containsExactly(PacketElement.CERTIFIED_PROTOCOL)
        assertThat(notStored.items[4].missing).contains("not stored")
    }

    @Test
    fun `PM-REG-003 a condominium with no address served is named missing, never blanked`() {
        val packet = filingPacket(task, condominium.copy(address = null), form, listOf(manager), fund, protocol)
        assertThat(packet.complete).isFalse()
        assertThat(missing(packet)).containsExactly(PacketElement.BUILDING_IDENTIFIER)
        assertThat(packet.items[0].missing).contains("address")
        assertThat(missing(filingPacket(task, null, form, listOf(manager), fund, protocol))).contains(PacketElement.BUILDING_IDENTIFIER)
    }

    @Test
    fun `PM-REG-003 no executive in force on the election day leaves the form of management missing`() {
        val packet = filingPacket(task, condominium, form.copy(executive = null), listOf(manager), fund, protocol)
        assertThat(missing(packet)).containsExactly(PacketElement.FORM_OF_MANAGEMENT)
        assertThat(packet.items[1].missing).contains("2026-11-02")
        assertThat(missing(filingPacket(task, condominium, null, listOf(manager), fund, protocol))).containsExactly(PacketElement.FORM_OF_MANAGEMENT)
    }

    @Test
    fun `PM-REG-003 the body's members are missing with no member, an unnamed seat or a member with no contact`() {
        val cases = mapOf(
            emptyList<BodyMember>() to "no member",
            listOf(manager.copy(name = null)) to "not named",
            listOf(manager.copy(partyId = null)) to "not named",
            listOf(manager, manager.copy(mandateId = UUID.randomUUID(), phone = " ", email = null)) to "no phone or e-mail",
        )
        cases.forEach { (members, why) ->
            val packet = filingPacket(task, condominium, form, members, fund, protocol)
            assertThat(missing(packet)).containsExactly(PacketElement.BODY_MEMBERS_AND_CONTACTS)
            assertThat(packet.items[2].missing).contains(why)
            assertThat(packet.complete).isFalse()
        }
    }

    @Test
    fun `PM-REG-003 no tariff in force or none adopting a repair-fund line leaves the contribution missing, and an adopted 0 is an amount`() {
        assertThat(missing(filingPacket(task, condominium, form, listOf(manager), null, protocol))).containsExactly(PacketElement.REPAIR_FUND_CONTRIBUTION)
        val noFund = filingPacket(task, condominium, form, listOf(manager), fund.take(1), protocol)
        assertThat(missing(noFund)).containsExactly(PacketElement.REPAIR_FUND_CONTRIBUTION)
        assertThat(noFund.items[3].missing).contains("2026-11")
        val zero = filingPacket(task, condominium, form, listOf(manager), listOf(AdoptedLine("REPAIR_FUND", "PER_UNIT", rateMinor = 0)), protocol)
        assertThat(zero.complete).isTrue()
    }

    @Test
    fun `PM-REG-003 the protocol is missing when none is named, it is not a protocol, or it is another entrance's`() {
        listOf(null, document(DocumentKind.NOTICE), document(DocumentKind.PROTOCOL, of = UUID.randomUUID())).forEach { doc ->
            val packet = filingPacket(task, condominium, form, listOf(manager), fund, doc)
            assertThat(missing(packet)).containsExactly(PacketElement.CERTIFIED_PROTOCOL)
            assertThat(packet.protocolDocumentId).isNull()
            assertThat(packet.items[4].missing).isNotBlank()
        }
    }
}
