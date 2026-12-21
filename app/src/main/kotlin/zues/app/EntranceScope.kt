package zues.app

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.context.ApplicationListener
import org.springframework.context.event.ContextRefreshedEvent
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.HandlerMapping
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

/**
 * The entrances a piece of work may touch in the database — row-level security's half of ADR-002 §2, independent of the
 * policy module: it is derived from what the request names, never from what the policy decided.
 *
 * Every connection is handed out with the scope of the thread that takes it (see [ScopedDataSource]); a table under
 * row-level security then shows and accepts only the rows of the entrances named (Rule: PM-PMC-007, PM-PMC-008).
 */
sealed interface EntranceScope {
    /** The role the connection runs as: the scoped role, or `none` — the login itself. */
    val role: String

    /** `app.entrances`, as `app.scope_entrances()` and `app.scope_is_system()` read it. */
    val setting: String

    /** Nothing named: every row under row-level security is hidden and no row can be written (default deny). */
    data object None : EntranceScope {
        override val role = SCOPED_ROLE
        override val setting = ""
    }

    /** The entrances a request named — one, for every path the api serves today. */
    data class Entrances(val ids: Set<UUID>) : EntranceScope {
        init { require(ids.isNotEmpty()) { "an entrance scope names at least one entrance; use None" } }
        override val role = SCOPED_ROLE
        override val setting = ids.sorted().joinToString(",")
    }

    /** The deployment's own work — the start, migrations, the night's sweep — named, logged, and never a request's. */
    data class System(val reason: String) : EntranceScope {
        init { require(reason.isNotBlank()) { "a SYSTEM scope says why" } }
        override val role = "none"
        override val setting = "SYSTEM"
    }

    companion object {
        /** Made by the migration V202612200915__money_entrance_rls; the login may become it, and it bypasses nothing. */
        const val SCOPED_ROLE = "domuvai_scoped"

        private val log = LoggerFactory.getLogger(EntranceScope::class.java)
        private val current = ThreadLocal<EntranceScope?>()

        /** This thread's scope; a thread nobody scoped has [None]. */
        fun current(): EntranceScope = current.get() ?: None

        /** Runs [work] in [scope], and gives the thread back the scope it had. */
        fun <T> within(scope: EntranceScope, work: () -> T): T {
            val before = enter(scope)
            try { return work() } finally { restore(before) }
        }

        fun of(entranceId: UUID): EntranceScope = Entrances(setOf(entranceId))

        /** Sets [scope] for this thread; returns what was there, for [restore]. A SYSTEM scope is logged, with its reason. */
        fun enter(scope: EntranceScope): EntranceScope? {
            if (scope is System) log.info("database scope SYSTEM: {}", scope.reason)
            return current.get().also { current.set(scope) }
        }

        fun restore(before: EntranceScope?) = if (before == null) current.remove() else current.set(before)
    }
}

/**
 * The one hook (ADR-002 §2): every connection the application takes is set, before anyone uses it, to the scope of the
 * thread that took it — the role and `app.entrances`. Set at every checkout, for the session, not per transaction: a
 * read outside a transaction (a repository's, a JdbcTemplate's) runs in the same scope as one inside, and nothing one
 * borrower set is left for the next, who sets their own.
 */
class ScopedDataSource(target: DataSource) : DelegatingDataSource(target) {
    override fun getConnection(): Connection = scoped(super.getConnection())
    override fun getConnection(username: String, password: String): Connection = scoped(super.getConnection(username, password))

    // Rule: PM-PMC-007, PM-PMC-008, PM-SEC-001
    private fun scoped(connection: Connection): Connection {
        val scope = EntranceScope.current()
        try {
            connection.prepareStatement("SELECT set_config('role', ?, false), set_config('app.entrances', ?, false)").use {
                it.setString(1, scope.role)
                it.setString(2, scope.setting)
                it.execute()
            }
            if (!connection.autoCommit) connection.commit()   // a session setting made in a transaction is lost on rollback
            return connection
        } catch (e: SQLException) {
            connection.close()
            throw e
        }
    }
}

/**
 * Wraps the application's DataSource in [ScopedDataSource], and runs the application's start in a SYSTEM scope: the
 * migrations, the event registry's table, the checks made at start. Once the context is up, unscoped work sees nothing.
 */
@Component
class ScopedDataSourceInstaller : BeanPostProcessor, ApplicationListener<ContextRefreshedEvent>, ApplicationContextAware {
    private val before = EntranceScope.enter(EntranceScope.System("application start"))
    private var started = false
    private lateinit var context: ApplicationContext

    override fun setApplicationContext(applicationContext: ApplicationContext) { context = applicationContext }

    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
        if (bean is DataSource && bean !is ScopedDataSource) ScopedDataSource(bean) else bean

    override fun onApplicationEvent(event: ContextRefreshedEvent) {
        if (started || event.applicationContext !== context) return
        started = true
        EntranceScope.restore(before)
        LoggerFactory.getLogger(javaClass).info("application started: work nobody scoped now names no entrance")
    }
}

/**
 * Which entrance holds a unit — the one fact a request's scope needs from the registry. It lives here, in the shared
 * root package, and the registry's [zues.app.registry.Units] extends it, so the root depends on no module (ADR-003):
 * every module may read the scope without closing a cycle through the registry.
 */
fun interface UnitEntrance {
    /** The entrance the registry holds the unit in; null for a unit it does not hold. */
    fun entranceOf(unitId: UUID): UUID?
}

/**
 * A request's scope, from its path alone: `{entranceId}` names it; `{unitId}` with no entrance is the entrance the registry
 * holds the unit in (#319); anything else names none and sees nothing under row-level security. Never from a body, a
 * parameter or the policy's decision.
 */
@Component
class RequestEntranceScope(private val units: ObjectProvider<UnitEntrance>) : HandlerInterceptor, WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) { registry.addInterceptor(this) }

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        request.setAttribute(BEFORE, Before(EntranceScope.enter(of(request))))
        return true
    }

    override fun afterCompletion(request: HttpServletRequest, response: HttpServletResponse, handler: Any, ex: Exception?) {
        (request.getAttribute(BEFORE) as? Before)?.let { EntranceScope.restore(it.scope) }
    }

    // Rule: PM-PMC-007
    fun of(request: HttpServletRequest): EntranceScope {
        @Suppress("UNCHECKED_CAST")
        val vars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) as? Map<String, String> ?: return EntranceScope.None
        vars["entranceId"]?.let { return uuid(it)?.let(EntranceScope::of) ?: EntranceScope.None }
        vars["unitId"]?.let { unit -> return uuid(unit)?.let(::entranceOfUnit)?.let(EntranceScope::of) ?: EntranceScope.None }
        return EntranceScope.None
    }

    /** The registry is under row-level security too (RLS-02): which entrance holds a unit is asked before any scope exists. */
    private fun entranceOfUnit(unitId: UUID): UUID? =
        EntranceScope.within(EntranceScope.System("the entrance of the unit a path names")) { units.ifAvailable?.entranceOf(unitId) }

    private fun uuid(text: String): UUID? = runCatching { UUID.fromString(text) }.getOrNull()

    private class Before(val scope: EntranceScope?)

    private companion object {
        const val BEFORE = "zues.app.EntranceScope.before"
    }
}
