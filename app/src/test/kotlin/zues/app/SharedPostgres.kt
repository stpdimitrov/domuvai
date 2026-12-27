package zues.app

import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile
import java.io.File
import java.nio.file.Files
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
 * The server speaks TLS with a certificate a throwaway CA signed at test start (SEC10-01, ADR-017 §2.4), and every URL
 * handed out says `sslmode=verify-full` and names that CA: the start-up check of encryption in transit
 * ([TransitCheck]) passes on a real TLS connection in every IT, never by its escape switch.
 *
 * Nothing touches Docker until a database's URL is first read, i.e. when Spring builds the class's context or a
 * migration IT runs Flyway. A class `@Testcontainers(disabledWithoutDocker = true)` skips on a laptop without Docker
 * before that happens; tools/check_its_ran.py fails CI when one skips there.
 */
object SharedPostgres {
    /** The CA and the server's certificate and key (tools/test_tls.sh, the one home of how they are made). */
    val tls: File by lazy {
        val dir = Files.createTempDirectory("domuvai-tls").toFile()
        Runtime.getRuntime().addShutdownHook(Thread { dir.deleteRecursively() })   // the throwaway key goes with the JVM
        val script = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "tools/test_tls.sh") }.first { it.exists() }
        val made = ProcessBuilder("bash", script.path, dir.path, DockerClientFactory.instance().dockerHostIpAddress())
            .redirectErrorStream(true).start()
        check(made.waitFor() == 0) { "tools/test_tls.sh failed: ${made.inputStream.bufferedReader().readText()}" }
        dir
    }

    private val container: PostgreSQLContainer<*> by lazy {
        PostgreSQLContainer(DockerImageName.parse("postgres:16"))
            .withCopyFileToContainer(MountableFile.forHostPath(File(tls, "server.crt").path), "/tls/server.crt")
            .withCopyFileToContainer(MountableFile.forHostPath(File(tls, "server.key").path), "/tls/server.key")
            // The key must belong to the server's user and be readable by it alone, or Postgres will not use it.
            // A test database is thrown away: durability buys nothing. Each cached Spring context holds a pool of
            // its own, so the shared server needs more than the default 100 connections.
            .withCommand(
                "sh", "-c",
                "install -o postgres -g postgres -m 600 /tls/server.crt /tls/server.key /var/lib/postgresql/ && exec docker-entrypoint.sh postgres " +
                    "-c ssl=on -c ssl_cert_file=/var/lib/postgresql/server.crt -c ssl_key_file=/var/lib/postgresql/server.key " +
                    "-c max_connections=500 -c fsync=off -c synchronous_commit=off -c full_page_writes=off",
            )
            .also { it.start() }
    }

    /** The container's URL, verifying the server: verify-full against the CA made for it. */
    private val verified: String by lazy { "${container.jdbcUrl}&sslmode=verify-full&sslrootcert=${File(tls, "ca.crt").path}" }
    private val next = AtomicInteger()

    /** A database of its own for one test class, created on first use. */
    fun database(): Database = Database("it_${next.incrementAndGet()}")

    class Database internal constructor(private val name: String) {
        private val url: String by lazy {
            DriverManager.getConnection(verified, container.username, container.password).use { c ->
                c.createStatement().use { it.execute("CREATE DATABASE $name") }
            }
            val default = "/${container.databaseName}?"
            check(default in verified) { "unexpected Testcontainers JDBC URL: ${container.jdbcUrl}" }
            verified.replace(default, "/$name?")
        }

        /** The JDBC URL of this database; it carries a query string already, so callers append `&…`. */
        val jdbcUrl: String get() = url
        val username: String get() = container.username
        val password: String get() = container.password
    }
}
