package zues.app.evidence

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.app.identity_org.ExecutiveForm
import zues.app.identity_org.RoleHolder
import zues.app.policy.Role
import zues.kernel.Language
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Who signs a constative protocol, and when it is complete — pure (Rule: PM-DOC-003). */
class ConstativeProtocolTest {

    private val chair = UUID.randomUUID()
    private val member = UUID.randomUUID()
    private val manager = UUID.randomUUID()
    private val owner1 = UUID.randomUUID()
    private val owner2 = UUID.randomUUID()
    private fun holder(party: UUID, role: Role) = RoleHolder(party, role, UUID.randomUUID())
    private val holders = setOf(holder(chair, Role.MB), holder(member, Role.MB), holder(UUID.randomUUID(), Role.CTL))
    private fun signed(party: UUID, capacity: SignatoryCapacity) = ProtocolSignature(party, capacity, "0".repeat(64), Instant.EPOCH)

    private val breach = RecordedBreach(
        UUID.randomUUID(), "SEIZURE_OF_COMMON_PARTS", "Заграден коридор на ет. 3", LocalDate.parse("2026-12-20"), listOf(UUID.randomUUID()), 2, true,
    )

    @Test
    fun `PM-DOC-003 signature requirements adapt to the governance configuration - the whole board where one is in office`() {
        val required = requiredSignatories(ExecutiveForm.BOARD, holders, 2)
        assertThat(required).isEqualTo(RequiredSignatories(ProtocolExecutive.BOARD, setOf(chair, member), null, 0))
        assertThat(capacityToSign(required, emptyList(), chair, setOf(Role.MB, Role.OWN))).isEqualTo(SignatoryCapacity.BOARD_MEMBER)
        // an owner does not sign a board's protocol, nor does a member twice
        assertThatThrownBy { capacityToSign(required, emptyList(), owner1, setOf(Role.OWN)) }.isInstanceOf(ProtocolRefused::class.java)
        assertThatThrownBy { capacityToSign(required, listOf(signed(chair, SignatoryCapacity.BOARD_MEMBER)), chair, setOf(Role.MB)) }.isInstanceOf(IllegalStateException::class.java)
        assertThat(protocolComplete(required, listOf(signed(chair, SignatoryCapacity.BOARD_MEMBER)))).isFalse()
        assertThat(protocolComplete(required, listOf(signed(chair, SignatoryCapacity.BOARD_MEMBER), signed(member, SignatoryCapacity.BOARD_MEMBER)))).isTrue()
    }

    @Test
    fun `PM-DOC-003 with no board the manager and two owners or users sign, each a person other than the manager`() {
        val required = requiredSignatories(ExecutiveForm.MANAGER, setOf(holder(manager, Role.BM)), 2)
        assertThat(required).isEqualTo(RequiredSignatories(ProtocolExecutive.MANAGER, emptySet(), manager, 2))
        // the manager who also owns a flat signs as the manager, and counts once
        assertThat(capacityToSign(required, emptyList(), manager, setOf(Role.BM, Role.OWN))).isEqualTo(SignatoryCapacity.MANAGER)
        assertThat(capacityToSign(required, emptyList(), owner1, setOf(Role.USR))).isEqualTo(SignatoryCapacity.OWNER_OR_USER)
        assertThatThrownBy { capacityToSign(required, emptyList(), UUID.randomUUID(), setOf(Role.CTL)) }.isInstanceOf(ProtocolRefused::class.java)
        val three = listOf(signed(manager, SignatoryCapacity.MANAGER), signed(owner1, SignatoryCapacity.OWNER_OR_USER))
        assertThat(protocolComplete(required, three)).isFalse()
        val all = three + signed(owner2, SignatoryCapacity.OWNER_OR_USER)
        assertThat(protocolComplete(required, all)).isTrue()
        assertThatThrownBy { capacityToSign(required, all, UUID.randomUUID(), setOf(Role.OWN)) }.isInstanceOf(IllegalStateException::class.java)
        // two owners without the manager are not enough
        assertThat(protocolComplete(required, all.drop(1))).isFalse()
    }

    @Test
    fun `PM-DOC-003 no executive in office, or a board naming nobody, leaves nobody to sign - refused`() {
        assertThatThrownBy { requiredSignatories(null, holders, 2) }.isInstanceOf(IllegalStateException::class.java)
        assertThatThrownBy { requiredSignatories(ExecutiveForm.BOARD, setOf(holder(manager, Role.CTL)), 2) }.isInstanceOf(IllegalStateException::class.java)
        assertThatThrownBy { requiredSignatories(ExecutiveForm.MANAGER, emptySet(), 2) }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `PM-SYS-003 the constative protocol is drawn in Bulgarian, and in no other language`() {
        val required = requiredSignatories(ExecutiveForm.MANAGER, setOf(holder(manager, Role.BM)), 2)
        val text = renderConstativeProtocol(Language.BG, UUID.randomUUID(), LocalDate.parse("2026-12-25"), breach, owner1, "ет. 3, коридор", required).toString(Charsets.UTF_8)
        assertThat(text).startsWith("КОНСТАТИВЕН ПРОТОКОЛ").contains("завземане на общи части", "Заграден коридор на ет. 3", "2026-12-20", "ет. 3, коридор", "№ 2")
            .contains("управителят и 2 собственици или ползватели", "управител $manager")
        assertThatThrownBy { renderConstativeProtocol(Language.EN, UUID.randomUUID(), LocalDate.parse("2026-12-25"), breach, owner1, "ет. 3", required) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-SYS-003")
    }
}
