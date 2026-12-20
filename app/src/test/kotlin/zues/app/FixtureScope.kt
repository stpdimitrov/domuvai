package zues.app

import org.springframework.core.Ordered
import org.springframework.test.context.TestContext
import org.springframework.test.context.TestExecutionListener

/**
 * Test-only: a test class's own thread — its fixtures, its direct reads, its @BeforeAll and @AfterEach — runs in a named
 * SYSTEM scope, as the deployment's own work does. A request it makes through MockMvc is scoped by its path like any other,
 * and a test that means to show what a scope sees says so with [EntranceScope.within].
 */
class FixtureScope : TestExecutionListener, Ordered {
    private val before = ThreadLocal<EntranceScope?>()

    override fun getOrder() = Ordered.HIGHEST_PRECEDENCE

    override fun beforeTestClass(testContext: TestContext) =
        before.set(EntranceScope.enter(EntranceScope.System("test fixture: ${testContext.testClass.simpleName}")))

    override fun afterTestClass(testContext: TestContext) {
        EntranceScope.restore(before.get())
        before.remove()
    }
}
