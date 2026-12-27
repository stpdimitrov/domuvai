package zues.app

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.zaxxer.hikari.HikariDataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.slf4j.LoggerFactory
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Statement
import javax.sql.DataSource

/**
 * The start-up check of encryption in transit (PM-SEC-010, ADR-017 §2.4, assertions 1–2), each guard broken on purpose:
 * a real, small application context with the check and a DataSource whose database answers `pg_stat_ssl` as told.
 * TransitCheckIT asks a real TLS Postgres the same question.
 */
class TransitCheckTest {

    private val verified = "jdbc:postgresql://localhost:5432/domuvai?currentSchema=registry&sslmode=verify-full&sslrootcert=/etc/domuvai/db-ca.crt"
    private val log = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(TransitCheck::class.java) as Logger

    @BeforeEach fun listen() { log.start(); logger.addAppender(log) }
    @AfterEach fun stop() { logger.detachAppender(log) }

    /** A database that says whether the connection is TLS. */
    private fun database(tls: Boolean): DataSource {
        val rows = mock<ResultSet> { on { next() } doReturn true; on { getBoolean(1) } doReturn tls }
        val statement = mock<Statement> { on { executeQuery(org.mockito.kotlin.any()) } doReturn rows }
        val connection = mock<Connection> { on { createStatement() } doReturn statement }
        return mock { on { getConnection() } doReturn connection }
    }

    private fun start(url: String = verified, tls: Boolean = true, vararg settings: String) = ApplicationContextRunner()
        .withBean(DataSource::class.java, { database(tls) })
        .withUserConfiguration(TransitStartCheck::class.java)
        .withPropertyValues("spring.datasource.url=$url", *settings)

    private fun lines(level: Level) = log.list.filter { it.level == level }.map { it.formattedMessage }

    @Test
    fun `PM-SEC-010 the api refuses to start on a JDBC URL without verify-full`() {
        for ((url, says) in listOf(
            verified.replace("verify-full", "prefer") to "sslmode is prefer, not verify-full",
            verified.replace("verify-full", "verify-ca") to "sslmode is verify-ca, not verify-full",
            verified.replace("&sslmode=verify-full", "") to "sslmode is not given",
            verified.replace("&sslrootcert=/etc/domuvai/db-ca.crt", "") to "no sslrootcert names the server's root certificate",
            "$verified&sslfactory=org.postgresql.ssl.NonValidatingFactory" to "sslfactory replaces the driver's own certificate or host check",
            "$verified&sslhostnameverifier=com.example.AnyHost" to "sslhostnameverifier replaces the driver's own certificate or host check",
            "$verified&sslfactoryarg=whatever" to "sslfactoryarg replaces the driver's own certificate or host check",
            "$verified&sslmode=disable" to "sslmode is verify-full, disable, not verify-full",
            "jdbc:h2:mem:x" to "is not a PostgreSQL JDBC URL",
        )) {
            start(url).run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().isInstanceOf(TransitNotEncrypted::class.java)
                    .hasMessageContaining("assertion 1 FAIL").hasMessageContaining(says).hasMessageContaining("ADR-017 §2.4")
                    .hasMessageContaining("not asked")   // the password is not sent over a connection that does not check the server
            }
        }
    }

    @Test
    fun `PM-SEC-010 the api refuses to start on a database setting beside the URL that does not verify the server`() {
        for ((setting, says) in listOf(
            "spring.datasource.hikari.data-source-properties.sslmode=prefer" to "sslmode is verify-full, prefer, not verify-full",
            "spring.datasource.hikari.data-source-properties.sslfactory=org.postgresql.ssl.NonValidatingFactory" to "sslfactory replaces",
            "spring.datasource.hikari.data-source-properties.sslhostnameverifier=com.example.AnyHost" to "sslhostnameverifier replaces",
            "spring.datasource.hikari.data-source-properties.sslfactoryarg=x" to "sslfactoryarg replaces",
            "spring.datasource.hikari.jdbc-url=jdbc:postgresql://db.example.com/domuvai" to "sslmode is not given, not verify-full",
            "spring.flyway.url=jdbc:postgresql://db.example.com/domuvai" to "spring.flyway.url is set: something else would open a database connection",
            "spring.flyway.user=flyway" to "spring.flyway.user is set: something else would open a database connection",
        )) {
            start(verified, true, setting).run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().isInstanceOf(TransitNotEncrypted::class.java)
                    .hasMessageContaining("assertion 1 FAIL").hasMessageContaining(says).hasMessageContaining("ADR-017 §2.4")
            }
        }
    }

    /** The pool itself, as Spring Boot made it: its own URL and driver properties are what the driver is given. */
    private fun pool(url: String, vararg properties: Pair<String, String>) = object : HikariDataSource() {
        init { jdbcUrl = url; properties.forEach { (k, v) -> addDataSourceProperty(k, v) } }
        override fun getConnection() = database(true).connection
    }

    @Test
    fun `PM-SEC-010 the pool's own URL and driver properties are checked, not only the setting`() {
        for ((made, says) in listOf(
            pool(verified, "sslfactory" to "org.postgresql.ssl.NonValidatingFactory") to "sslfactory replaces",
            pool(verified, "sslmode" to "require") to "sslmode is verify-full, require, not verify-full",
            pool("jdbc:postgresql://db.example.com/domuvai") to "sslmode is not given, not verify-full",   // the setting says verify-full; the pool does not
        )) {
            ApplicationContextRunner().withBean(DataSource::class.java, { made }).withUserConfiguration(TransitStartCheck::class.java)
                .withPropertyValues("spring.datasource.url=$verified").run { context ->
                    assertThat(context).hasFailed()
                    assertThat(context.startupFailure).rootCause().isInstanceOf(TransitNotEncrypted::class.java).hasMessageContaining(says)
                }
        }
        ApplicationContextRunner().withBean(DataSource::class.java, { pool(verified) }).withUserConfiguration(TransitStartCheck::class.java)
            .withPropertyValues("spring.datasource.url=$verified").run { context -> assertThat(context).hasNotFailed() }
    }

    @Test
    fun `PM-SEC-010 a start that would put the check off or skip it is refused`() {
        start(verified, true, "spring.main.lazy-initialization=true").run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().hasMessageContaining("spring.main.lazy-initialization is true").hasMessageContaining("ADR-017")
        }
        ApplicationContextRunner().withUserConfiguration(TransitStartCheck::class.java).run { context ->   // no DataSource reached the check
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).hasMessageContaining("no DataSource was checked")
        }
    }

    @Test
    fun `PM-SEC-010 the api refuses to start when the live connection is not TLS`() {
        start(tls = false).run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().isInstanceOf(TransitNotEncrypted::class.java)
                .hasMessageContaining("assertion 1 FAIL — the live database connection reports TLS: pg_stat_ssl.ssl is false").hasMessageContaining("ADR-017")
        }
    }

    @Test
    fun `PM-SEC-010 the api refuses to start on an http issuer or public URL`() {
        for ((setting, name) in listOf(
            "domuvai.auth.issuer-uri=http://id.example.com/realms/domuvai" to "DOMUVAI_AUTH_ISSUER",
            "domuvai.auth.issuer-uri=http://localhost:8180/realms/domuvai" to "DOMUVAI_AUTH_ISSUER",   // this machine too: only the switch lets it by
            "domuvai.web-url=http://domuvai.example.com" to "DOMUVAI_WEB_URL",
            "domuvai.public-url=http://api.domuvai.example.com" to "DOMUVAI_PUBLIC_URL",
            "domuvai.law-watch.sources[0].id=dv" to "law watch source dv",
        )) {
            val outbound = if (name.startsWith("law")) arrayOf("domuvai.law-watch.sources[0].url=http://dv.parliament.bg/") else emptyArray()
            start(verified, true, setting, *outbound).run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().isInstanceOf(TransitNotEncrypted::class.java)
                    .hasMessageContaining("assertion 2 FAIL — $name is https").hasMessageContaining("ADR-017 §2.4")
            }
        }
    }

    @Test
    fun `PM-SEC-010 the escape switch is refused with a real issuer`() {
        start(verified, true, "domuvai.transit.insecure-local=1", "domuvai.auth.issuer-uri=https://id.example.com/realms/domuvai").run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().hasMessageContaining("DOMUVAI_INSECURE_LOCAL_TRANSIT is set and the issuer https://id.example.com/realms/domuvai is a real one")
                .hasMessageContaining("ADR-017 §2.4, §7 Q4")
        }
        for (issuer in listOf("https://localhost.evil.com/r", "https://127.0.0.1.nip.io/r", "https://localhost@evil.com/r", "https://[2001:db8::1]/r", "http://[fe80::1]:8180/r")) {
            start(verified, true, "domuvai.transit.insecure-local=1", "domuvai.auth.issuer-uri=$issuer").run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().hasMessageContaining("is a real one")
            }
        }
        for (issuer in listOf("http://[::1]:8180/realms/domuvai", "http://127.0.0.1:8180/realms/domuvai", "https://id.example.test/realms/domuvai")) {
            start(verified, true, "domuvai.transit.insecure-local=1", "domuvai.auth.issuer-uri=$issuer").run { context -> assertThat(context).hasNotFailed() }
        }
        start(verified, true, "domuvai.transit.insecure-local=yes").run { context ->
            assertThat(context.startupFailure).rootCause().hasMessageContaining("the only value it takes is 1")
        }
    }

    @Test
    fun `PM-SEC-010 the escape switch is logged on start`() {
        // a machine of one's own: Postgres without TLS, the issuer on this machine
        start("jdbc:postgresql://localhost:5432/domuvai", false, "domuvai.transit.insecure-local=1", "domuvai.auth.issuer-uri=http://localhost:8180/realms/domuvai").run { context ->
            assertThat(context).hasNotFailed()
            assertThat(lines(Level.WARN)).anyMatch { "ENCRYPTION IN TRANSIT IS NOT ENFORCED: DOMUVAI_INSECURE_LOCAL_TRANSIT=1" in it }
            // each assertion is still asked, and its failure logged: the live connection too
            assertThat(lines(Level.ERROR)).anyMatch { "sslmode is not given" in it }.anyMatch { "pg_stat_ssl.ssl is false" in it }
                .anyMatch { "DOMUVAI_AUTH_ISSUER is https: 'http://localhost:8180/realms/domuvai'" in it }
        }
        log.list.clear()
        start(verified, true, "domuvai.transit.insecure-local=1").run { context ->   // all in order, the switch is still said aloud
            assertThat(context).hasNotFailed()
            assertThat(lines(Level.WARN)).anyMatch { "DOMUVAI_INSECURE_LOCAL_TRANSIT=1" in it }
        }
    }

    @Test
    fun `PM-SEC-010 a verify-full TLS connection passes`() {
        start(verified, true, "domuvai.auth.issuer-uri=https://id.example.com/realms/domuvai", "domuvai.web-url=https://domuvai.example.com").run { context ->
            assertThat(context).hasNotFailed()
            assertThat(lines(Level.INFO)).anyMatch { "assertion 1 PASS — the JDBC URL verifies the database server: sslmode=verify-full, root certificate /etc/domuvai/db-ca.crt" in it }
                .anyMatch { "assertion 1 PASS — the live database connection reports TLS" in it }
                .anyMatch { "assertion 2 PASS — DOMUVAI_AUTH_ISSUER is https" in it }.anyMatch { "assertion 2 PASS — DOMUVAI_WEB_URL is https" in it }
            assertThat(lines(Level.WARN) + lines(Level.ERROR)).isEmpty()
        }
    }

    @Test
    fun `PM-SEC-010 the evidence logged names an address by scheme, host and path only`() {
        start(verified, true, "domuvai.auth.issuer-uri=https://who:secret@id.example.com/realms/domuvai?token=abc#frag",
            "domuvai.web-url=http://who:secret@domuvai.example.com/x?token=abc").run { context ->
            assertThat(context).hasFailed()
            assertThat(lines(Level.INFO)).anyMatch { "DOMUVAI_AUTH_ISSUER is https: https://id.example.com/realms/domuvai" in it }
            assertThat(lines(Level.ERROR)).anyMatch { "'http://domuvai.example.com/x' is not an https URL" in it }
            assertThat(log.list.map { it.formattedMessage } + context.startupFailure!!.message!!).noneMatch { "secret" in it || "token" in it || "who:" in it }
        }
    }
}
