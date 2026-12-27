package zues.app

import com.zaxxer.hikari.HikariDataSource
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import java.net.URI
import java.net.URLDecoder
import javax.sql.DataSource

/**
 * Encryption in transit, asserted at start and failing closed (PM-SEC-010, ADR-017 §2.4, assertions 1 and 2). The api
 * and the worker are one jar with one start, so both run it, in both deployment modes (§7 Q1). Assertions 3–5 (the
 * KMS, the keyring, storage) are later slices.
 *
 * 1. The JDBC URL says `sslmode=verify-full` and names a root certificate (and replaces neither the socket factory nor
 *    the host check), and the live connection reports TLS.
 * 2. The issuer, the web's and the api's public addresses and every configured outbound URL are `https`.
 *
 * Each assertion's pass or fail is logged at every start — the evidence. Any failure stops the start, naming it.
 * The one escape is [SWITCH], for a machine of one's own: logged on every start, refused with a real issuer (§7 Q4).
 */
class TransitCheck(private val database: Database, issuer: String, private val urls: Map<String, String>, escape: String) {
    private val issuer = issuer.trim()

    /**
     * How the application reaches its database, wherever it was set: every JDBC URL configured or in effect (the
     * datasource's, a `spring.datasource.hikari.jdbc-url` override, the pool's own), the driver properties set beside
     * them, and the settings that would have something open a connection of its own, out of this check's sight.
     */
    class Database(urls: List<String>, val properties: Map<String, String> = emptyMap(), val separate: List<String> = emptyList()) {
        val urls = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    /** Whether the escape switch is on. */
    val escaped: Boolean

    init {
        val value = escape.trim()
        require(value.isEmpty() || value == "1") { "$SWITCH is '$escape': the only value it takes is 1 ($ADR §7 Q4)" }
        escaped = value == "1"
        // Rule: PM-SEC-010
        require(!escaped || this.issuer.isEmpty() || local(this.issuer)) {
            "$SWITCH is set and the issuer ${shown(this.issuer)} is a real one: the escape is for a machine of one's own, with no issuer " +
                "or one on this machine — never a deployment that signs real people in ($ADR §2.4, §7 Q4)"
        }
    }

    class Assertion(val number: Int, val what: String, val passed: Boolean, val detail: String) {
        override fun toString() = "assertion $number ${if (passed) "PASS" else "FAIL"} — $what: $detail"
    }

    // Rule: PM-SEC-010
    /**
     * Assertion 1, the settings: verify-full and a named root certificate, nothing that turns the server's check off —
     * in every URL and every driver property — and no connection opened by anyone else.
     */
    fun url(): Assertion {
        val what = "the JDBC URL verifies the database server"
        fun params(url: String) = url.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.map {
            URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8)
        }
        // each URL with the driver properties beside it is one way the driver may be set up: every one must verify
        val setups = database.urls.map { params(it) + database.properties.toList() }
        fun List<Pair<String, String>>.all(key: String) = filter { it.first.trim().equals(key, ignoreCase = true) }.map { it.second.trim() }
        val root = setups.flatMap { it.all("sslrootcert") }
        val wrong = buildList {
            if (database.urls.isEmpty()) add("no JDBC URL is configured")
            database.urls.filterNot { it.startsWith("jdbc:postgresql:") }.forEach { add("'${shown(it)}' is not a PostgreSQL JDBC URL") }
            setups.map { it.all("sslmode") }.filter { modes -> modes.isEmpty() || modes.any { it != "verify-full" } }.distinct().forEach { modes ->
                add("sslmode is ${modes.ifEmpty { listOf("not given") }.joinToString()}, not verify-full")
            }
            if (setups.any { setup -> setup.all("sslrootcert").let { it.isEmpty() || it.any(String::isEmpty) } }) add("no sslrootcert names the server's root certificate")
            setups.flatten().map { it.first.trim().lowercase() }.filter { it in OVERRIDES }.distinct().forEach { add("$it replaces the driver's own certificate or host check") }
            database.separate.forEach { add("$it is set: something else would open a database connection this check does not see") }
        }
        return if (wrong.isEmpty()) Assertion(1, what, true, "sslmode=verify-full, root certificate ${root.last()}")
        else Assertion(1, what, false, wrong.joinToString("; "))
    }

    // Rule: PM-SEC-010
    /** Assertion 1, the live connection: `pg_stat_ssl` for the connection's own backend says TLS. */
    fun live(tls: Boolean?): Assertion {
        val what = "the live database connection reports TLS"
        return when (tls) {
            true -> Assertion(1, what, true, "pg_stat_ssl.ssl is true")
            false -> Assertion(1, what, false, "pg_stat_ssl.ssl is false: the connection is not encrypted")
            null -> Assertion(1, what, false, "not asked: with a URL that does not verify the server, no connection is opened to ask")
        }
    }

    // Rule: PM-SEC-010
    /** Assertion 2: every address the application talks to or is reached at, of those configured, is https. */
    fun https(): List<Assertion> = (listOf("DOMUVAI_AUTH_ISSUER" to issuer) + urls.toList()).filter { it.second.isNotBlank() }.map { (name, value) ->
        val at = runCatching { URI(value.trim()) }.getOrNull()
        val ok = at?.scheme == "https" && !at.host.isNullOrEmpty()
        Assertion(2, "$name is https", ok, if (ok) shown(value) else "'${shown(value)}' is not an https URL")
    }

    // Rule: PM-SEC-010
    /** Runs assertions 1 and 2, logs each, and stops the start on a failure — unless the escape switch is on. */
    fun enforce(liveTls: () -> Boolean): List<Assertion> {
        if (escaped) log.warn("ENCRYPTION IN TRANSIT IS NOT ENFORCED: $SWITCH=1 — a machine of one's own only, never a deployment ($ADR §7 Q4)")
        val url = url()
        val all = listOf(url, live(if (url.passed || escaped) liveTls() else null)) + https()
        all.forEach { if (it.passed) log.info("encryption in transit ($ADR §2.4): {}", it) else log.error("encryption in transit ($ADR §2.4): {}", it) }
        val failed = all.filterNot { it.passed }
        if (failed.isEmpty()) return all
        if (escaped) {
            log.warn("encryption in transit: {} assertion(s) failed and the start goes on only because {}=1 ({} §7 Q4)", failed.size, SWITCH, ADR)
            return all
        }
        throw TransitNotEncrypted(failed)
    }

    companion object {
        const val SWITCH = "DOMUVAI_INSECURE_LOCAL_TRANSIT"
        const val ADR = "ADR-017"
        private val log = LoggerFactory.getLogger(TransitCheck::class.java)
        private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]", "::1")

        /** Parameters that swap the driver's certificate or host check for another one — a verify-full in name only. */
        private val OVERRIDES = setOf("sslfactory", "sslhostnameverifier", "sslfactoryarg")

        /** An address as it may be logged: its scheme, host, port and path — never a user, a password, a query or a token. */
        fun shown(address: String): String {
            val bare = address.trim().removePrefix("jdbc:")
            val at = runCatching { URI(bare) }.getOrNull() ?: return "an address that does not parse"
            if (at.scheme == null || at.host == null) return at.scheme?.let { "$it:…" } ?: "an address with no scheme"
            return (if (bare.length < address.trim().length) "jdbc:" else "") + "${at.scheme}://${at.host}${if (at.port >= 0) ":${at.port}" else ""}${at.rawPath.orEmpty()}"
        }

        /** An issuer on this machine, or under the `.test` name that is reserved and never resolves to a real one (RFC 6761). */
        internal fun local(issuer: String): Boolean {
            val host = runCatching { URI(issuer).host }.getOrNull()?.lowercase() ?: return false
            return host in LOOPBACK || host.endsWith(".test")
        }
    }
}

/** The start refused: each failed assertion, named, and the ADR it comes from. */
class TransitNotEncrypted(val failed: List<TransitCheck.Assertion>) : IllegalStateException(
    "the application does not start: encryption in transit is not in place (PM-SEC-010, ${TransitCheck.ADR} §2.4) — " +
        failed.joinToString("; ") + ". Fix the configuration; ${TransitCheck.SWITCH}=1 is for a machine of one's own only",
)

/**
 * Runs [TransitCheck] once, on the application's DataSource, as soon as it exists — before Flyway or anything else is
 * handed a connection. The live question is asked over a connection of its own, the first the application opens. A
 * start that never makes a DataSource — lazy initialisation, which would put it off past the start — is refused.
 */
@Component
class TransitStartCheck(private val env: Environment) : BeanPostProcessor, SmartInitializingSingleton {
    private var done = false

    init {
        // Rule: PM-SEC-010
        check(env.getProperty("spring.main.lazy-initialization") != "true") {
            "spring.main.lazy-initialization is true: the check of encryption in transit would not run at start (PM-SEC-010, ${TransitCheck.ADR} §2.4)"
        }
    }

    // Rule: PM-SEC-010
    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any {
        if (bean is DataSource && !done) {
            done = true
            check(bean).enforce { tls(bean) }
        }
        return bean
    }

    // Rule: PM-SEC-010
    override fun afterSingletonsInstantiated() {
        check(done) { "the application started and no DataSource was checked for encryption in transit (PM-SEC-010, ${TransitCheck.ADR} §2.4)" }
    }

    // Rule: PM-SEC-010
    fun check(dataSource: DataSource): TransitCheck {
        val outbound = Binder.get(env).bind("domuvai.law-watch.sources", Bindable.listOf(Outbound::class.java)).orElse(emptyList())
        val urls = mapOf("DOMUVAI_WEB_URL" to prop("domuvai.web-url"), "DOMUVAI_PUBLIC_URL" to prop("domuvai.public-url")) +
            outbound.associate { "law watch source ${it.id}" to it.url.orEmpty() }
        // what the pool really uses, and what was configured: each must verify the server
        val pool = (dataSource as? HikariDataSource) ?: runCatching { dataSource.unwrap(HikariDataSource::class.java) }.getOrNull()
        val configured = Binder.get(env).bind("spring.datasource.hikari.data-source-properties", Bindable.mapOf(String::class.java, String::class.java)).orElse(emptyMap())
        val effective = pool?.dataSourceProperties?.stringPropertyNames()?.associateWith { pool.dataSourceProperties.getProperty(it) }.orEmpty()
        val database = TransitCheck.Database(
            listOfNotNull(pool?.jdbcUrl, prop("spring.datasource.hikari.jdbc-url"), prop("spring.datasource.url")),
            configured + effective,
            listOf("spring.flyway.url", "spring.flyway.user").filter { prop(it).isNotBlank() },
        )
        return TransitCheck(database, prop("domuvai.auth.issuer-uri"), urls, prop("domuvai.transit.insecure-local"))
    }

    private fun prop(key: String) = env.getProperty(key).orEmpty()

    /** An outbound address as configured — only its id and url are read here. */
    class Outbound(val id: String?, val url: String?)

    companion object {
        private const val TLS = "SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()"

        // Rule: PM-SEC-010
        /** What the database says of one fresh connection of this DataSource: whether it is TLS. */
        fun tls(dataSource: DataSource): Boolean =
            dataSource.connection.use { c -> c.createStatement().use { s -> s.executeQuery(TLS).use { it.next() && it.getBoolean(1) } } }
    }
}
