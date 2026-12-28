package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import java.time.Clock
import java.util.UUID

/**
 * Registering an entrance with its collaborators mocked — no Spring, no database — so the building
 * rule is proved locally: a second entrance joins its building instead of founding another
 * (PM-ORG-001). That each entrance then keeps its own 100% is proved by RegistryUnitsPersistenceIT.
 */
class EntranceRegistrationTest {

    private val aggregates: JdbcAggregateTemplate = mock()
    private val service = RegistryService(aggregates, mock(), mock(), mock(), mock(), mock(), mock(), Clock.systemUTC(), mock(), NamedParties(), mock())
    private val condominiumId = UUID.randomUUID()

    @BeforeEach
    fun echoInserts() {
        whenever(aggregates.insert(any<Any>())).thenAnswer { it.arguments[0] }
    }

    @Test
    fun `PM-ORG-001 a second entrance joins its building instead of founding another`() {
        whenever(aggregates.existsById(condominiumId, Condominium::class.java)).thenReturn(true)

        val created = service.registerEntrance(RegisterEntrance(null, "Б", "GA", condominiumId))

        val written = argumentCaptor<Any>()
        verify(aggregates).insert(written.capture())                     // the entrance only — no new building
        assertThat(written.firstValue).isInstanceOfSatisfying(Entrance::class.java) {
            assertThat(it.condominiumId).isEqualTo(condominiumId)
        }
        assertThat(created.condominiumId).isEqualTo(condominiumId)
    }

    @Test
    fun `a new building's first entrance founds it at its address`() {
        val created = service.registerEntrance(RegisterEntrance("ул. Шипка 14", "А", "GA"))

        val written = argumentCaptor<Any>()
        verify(aggregates, times(2)).insert(written.capture())
        val founded = written.allValues.filterIsInstance<Condominium>().single()
        assertThat(written.firstValue).isInstanceOf(Entrance::class.java)   // the entrance first: the building is reached through it (REG-13)
        assertThat(founded.address).isEqualTo("ул. Шипка 14")
        assertThat(created.condominiumId).isEqualTo(founded.id)
    }

    @Test
    fun `an entrance names a new building's address or an existing building, never both or neither`() {
        assertThatThrownBy { service.registerEntrance(RegisterEntrance("ул. Шипка 14", "А", "GA", condominiumId)) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.registerEntrance(RegisterEntrance(null, "А", "GA")) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `joining a building that does not exist is not found`() {
        whenever(aggregates.existsById(condominiumId, Condominium::class.java)).thenReturn(false)
        assertThatThrownBy { service.registerEntrance(RegisterEntrance(null, "Б", "GA", condominiumId)) }
            .isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun `PM-GOV-001 each of the four management forms is written as sent`() {
        val forms = listOf("GA", "ASSOCIATION", "GA+ASSOCIATION", "CLOSED_COMPLEX")
        forms.forEach { service.registerEntrance(RegisterEntrance("ул. Шипка 14", "А", it)) }

        val written = argumentCaptor<Any>()
        verify(aggregates, times(8)).insert(written.capture())           // a building and an entrance each
        assertThat(written.allValues.filterIsInstance<Entrance>().map { it.managementForm }).isEqualTo(forms)
    }

    @Test
    fun `PM-GOV-001 any other form is refused naming the four, with nothing written`() {
        listOf("COOPERATIVE", "ga", "GA ASSOCIATION", "ASSOCIATION+GA", " GA", "").forEach {
            assertThatThrownBy { service.registerEntrance(RegisterEntrance("ул. Шипка 14", "А", it)) }
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage("PM-GOV-001: managementForm must be one of GA, ASSOCIATION, GA+ASSOCIATION, CLOSED_COMPLEX")
        }
        verifyNoInteractions(aggregates)
    }
}
