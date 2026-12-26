package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

/** REG-03b: the filing's reads return what is stored, and what is not stored comes back absent — never a default. */
class FilingParticularsTest {

    private val entrance = UUID.randomUUID()
    private val party = UUID.randomUUID()
    private val condominium = UUID.randomUUID()

    private class Rows(var row: FilingCondominium? = null, var contact: String? = null) : FilingRows {
        override fun condominium(entranceId: UUID) = row
        override fun contact(entranceId: UUID, partyId: UUID) = contact
        override fun contactsEntered(entranceId: UUID) = emptyList<ContactEntered>()
    }

    private fun reads(rows: Rows) = FilingParticularsAdapter(rows, ObjectMapper())

    @Test
    fun `PM-REG-003 the building's address and identifiers come back as stored`() {
        val stored = FilingCondominium(condominium, "ул. Шипка 1", "68134.501.12", "EIS-1")
        assertThat(reads(Rows(row = stored)).condominium(entrance)).isEqualTo(stored)
    }

    @Test
    fun `PM-REG-003 an identifier not stored is absent, and an unknown entrance has no building`() {
        val stored = FilingCondominium(condominium, "ул. Шипка 1", null, " ")
        assertThat(reads(Rows(row = stored)).condominium(entrance))
            .isEqualTo(FilingCondominium(condominium, "ул. Шипка 1", null, null))
        assertThat(reads(Rows()).condominium(entrance)).isNull()
    }

    @Test
    fun `PM-REG-003 a party's phone and e-mail come back as stored, and nothing else of the contact`() {
        val rows = Rows(contact = """{"phone":"+359 88 123 4567","email":"anna@example.bg","address":"ул. Шипка 1, ап. 3"}""")
        assertThat(reads(rows).contacts(entrance, party)).isEqualTo(FilingContacts("+359 88 123 4567", "anna@example.bg"))
    }

    @Test
    fun `PM-REG-003 a contact not stored is absent, never defaulted, and a party not of the entrance has none`() {
        assertThat(reads(Rows(contact = "{}")).contacts(entrance, party)).isEqualTo(FilingContacts(null, null))
        assertThat(reads(Rows(contact = """{"phone":"","email":42}""")).contacts(entrance, party)).isEqualTo(FilingContacts(null, null))
        assertThat(reads(Rows(contact = """{"email":"anna@example.bg"}""")).contacts(entrance, party)).isEqualTo(FilingContacts(null, "anna@example.bg"))
        assertThat(reads(Rows()).contacts(entrance, party)).isNull()
    }
}
