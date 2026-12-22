package zues.app

import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger

/**
 * One Postgres 16 for the whole test JVM, and a fresh, empty database in it for each IT class (BUILD-03).
 *
 * Until BUILD-03 every IT class started its own container. Spring's context cache outlived it: closing an evicted
 * context asked the stopped container for a connection and waited out Hikari's 30-second timeout, once per class —
 * most of the ~48 minutes the gates job took. Now the container lives until the JVM exits (Testcontainers' Ryuk
 * removes it), so a context closes at once, and a class pays for `CREATE DATABASE` instead of a container start.
 *
 * Isolation is what it was: each class migrates and writes its own database, so no class sees another's rows and
 * the order the classes run in cannot leak state. Roles are cluster-wide — the one migration that creates a role
 * guards it with IF NOT EXISTS.
 *
 * Nothing touches Docker until a database's URL is first read, i.e. when Spring builds the class's context or a
 * migration IT runs Flyway. A class `@Testcontainers(disabledWithoutDocker = true)` skips on a laptop without Docker
 * before that happens; tools/check_its_ran.py fails CI when one skips there.
 */
object SharedPostgres {
    private val container: PostgreSQLContainer<*> by lazy {
        PostgreSQLContainer(DockerImageName.parse("postgres:16"))
            // A test database is thrown away: durability buys nothing. Each cached Spring context holds a pool of
            // its own, so the shared server needs more than the default 100 connections.
            .withCommand("postgres", "-c", "max_connections=500", "-c", "fsync=off", "-c", "synchronous_commit=off", "-c", "full_page_writes=off")
            .also { it.start() }
    }
    private val next = AtomicInteger()

    /** A database of its own for one test class, created on first use. */
    fun database(): Database = Database("it_${next.incrementAndGet()}")

    class Database internal constructor(private val name: String) {
        private val url: String by lazy {
            DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { c ->
                c.createStatement().use { it.execute("CREATE DATABASE $name") }
            }
            val default = "/${container.databaseName}?"
            check(default in container.jdbcUrl) { "unexpected Testcontainers JDBC URL: ${container.jdbcUrl}" }
            container.jdbcUrl.replace(default, "/$name?")
        }

        /** The JDBC URL of this database; it carries a query string already, so callers append `&…`. */
        val jdbcUrl: String get() = url
        val username: String get() = container.username
        val password: String get() = container.password
    }
}
