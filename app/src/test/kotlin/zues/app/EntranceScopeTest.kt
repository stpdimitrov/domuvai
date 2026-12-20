package zues.app

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.springframework.beans.factory.ObjectProvider
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.servlet.HandlerMapping
import zues.app.registry.Units
import java.sql.Connection
import java.sql.PreparedStatement
import java.util.UUID
import javax.sql.DataSource

/** The scope a piece of work carries to the database (RLS-01): where it comes from, and what every connection is set to. */
class EntranceScopeTest {
    private val a = UUID.randomUUID()
    private val unit = UUID.randomUUID()
    private val units = mock<Units> { on { entranceOf(unit) } doReturn a }
    private val provider = mock<ObjectProvider<Units>> { on { ifAvailable } doReturn units }

    private fun request(vararg vars: Pair<String, String>) = MockHttpServletRequest().apply {
        setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, mapOf(*vars))
    }

    @Test
    fun `PM-SEC-001 work nobody scoped names no entrance - the scoped role and an empty setting`() {
        EntranceScope.within(EntranceScope.None) {
            assertThat(EntranceScope.current()).isEqualTo(EntranceScope.None)
            assertThat(EntranceScope.current().role).isEqualTo("domuvai_scoped")
            assertThat(EntranceScope.current().setting).isEmpty()
        }
    }

    @Test
    fun `PM-PMC-007 a request's scope is the entrance its path names - never a parameter, a body or the policy`() {
        val scope = RequestEntranceScope(provider)
        assertThat(scope.of(request("entranceId" to "$a", "unitId" to "$unit"))).isEqualTo(EntranceScope.of(a))
        verify(units, never()).entranceOf(any())                                      // the path's entrance wins; nothing looked up
        assertThat(scope.of(request("unitId" to "$unit"))).isEqualTo(EntranceScope.of(a))          // a unit: the registry's entrance
        assertThat(scope.of(request("unitId" to "${UUID.randomUUID()}"))).isEqualTo(EntranceScope.None)   // a unit nobody holds
        assertThat(scope.of(request("entranceId" to "not-a-uuid"))).isEqualTo(EntranceScope.None)
        assertThat(scope.of(request("assemblyId" to "${UUID.randomUUID()}"))).isEqualTo(EntranceScope.None)
        assertThat(scope.of(MockHttpServletRequest())).isEqualTo(EntranceScope.None)
    }

    @Test
    fun `PM-PMC-007 a request's scope ends with the request - the thread gets back what it had`() {
        val scope = RequestEntranceScope(provider)
        val req = request("entranceId" to "$a")
        val fixture = EntranceScope.System("test")
        EntranceScope.within(fixture) {
            scope.preHandle(req, MockHttpServletResponse(), Any())
            assertThat(EntranceScope.current()).isEqualTo(EntranceScope.of(a))
            scope.afterCompletion(req, MockHttpServletResponse(), Any(), null)
            assertThat(EntranceScope.current()).isEqualTo(fixture)
        }
    }

    @Test
    fun `PM-PMC-008 every connection handed out is set to the taking thread's scope before anyone uses it`() {
        val statement = mock<PreparedStatement>()
        val connection = mock<Connection> {
            on { prepareStatement(any()) } doReturn statement
            on { autoCommit } doReturn true
        }
        val target = mock<DataSource> { on { getConnection() } doReturn connection }
        EntranceScope.within(EntranceScope.of(a)) { ScopedDataSource(target).connection }
        verify(statement).setString(1, "domuvai_scoped")
        verify(statement).setString(2, "$a")
        EntranceScope.within(EntranceScope.System("test")) { ScopedDataSource(target).connection }
        verify(statement).setString(1, "none")
        verify(statement).setString(2, "SYSTEM")
    }
}
