package zues.app

import org.slf4j.LoggerFactory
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
class TransitCheck(jdbcUrl: String, issuer: String, private val urls: Map<String, String>, escape: String) {
    private val jdbcUrl = jdbcUrl.trim()
    private val issuer = issuer.trim()

    /** Whether the escape switch is on. */
    val escaped: Boolean

    init {
        val value = escape.trim()
        require(value.isEmpty() || value == "1") { "$SWITCH is '$escape': the only value it takes is 1 ($ADR §7 Q4)" }
        escaped = value == "1"
        // Rule: PM-SEC-010
        require(!escaped || this.issuer.isEmpty() || local(this.issuer)) {
            "$SWITCH is set and the issuer ${this.issuer} is a real one: the escape is for a machine of one's own, with no issuer " +
                "or one on this machine — never a deployment that signs real people in ($ADR §2.4, §7 Q4)"
        }
    }

    class Assertion(val number: Int, val what: String, val passed: Boolean, val detail: String) {
        override fun toString() = "assertion $number ${if (passed) "PASS" else "FAIL"} — $what: $detail"
    }

    // Rule: PM-SEC-010
    /** Assertion 1, the URL: verify-full, a named root certificate, nothing that turns the server's check off. */
    fun url(): Assertion {
        val what = "the JDBC URL verifies the database server"
        if (!jdbcUrl.startsWith("jdbc:postgresql:")) return Assertion(1, what, false, "'${redacted()}' is not a PostgreSQL JDBC URL")
        val query = jdbcUrl.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.map {
            URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8)
        }
        val modes = query.filter { it.first == "sslmode" }.map { it.second }
        val root = query.filter { it.first == "sslrootcert" }.map { it.second.trim() }
        val wrong = buildList {
            if (modes.isEmpty() || modes.any { it != "verify-full" }) add("sslmode is ${modes.ifEmpty { listOf("not given") }.joinToString()}, not verify-full")
            if (root.isEmpty() || root.any { it.isEmpty() }) add("no sslrootcert names the server's root certificate")
            query.map { it.first }.filter { it in OVERRIDES }.distinct().forEach { add("$it replaces the driver's own certificate or host check") }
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
        Assertion(2, "$name is https", ok, if (ok) value.trim() else "'${value.trim()}' is not an https URL")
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

    private fun redacted() = jdbcUrl.substringBefore('?')

    companion object {
        const val SWITCH = "DOMUVAI_INSECURE_LOCAL_TRANSIT"
        const val ADR = "ADR-017"
        private val log = LoggerFactory.getLogger(TransitCheck::class.java)
        private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]", "::1")

        /** Parameters that swap the driver's certificate or host check for another one — a verify-full in name only. */
        private val OVERRIDES = setOf("sslfactory", "sslhostnameverifier", "sslfactoryarg")

        /** An issuer on this machine, or under the `.test` name that is reserved and never resolves to a real one (RFC 6761). */
        private fun local(issuer: String): Boolean {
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
 * handed a connection. The live question is asked over a connection of its own, the first the application opens.
 */
@Component
class TransitStartCheck(private val env: Environment) : BeanPostProcessor {
    private var done = false

    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any {
        if (bean is DataSource && !done) {
            done = true
            check().enforce { tls(bean) }
        }
        return bean
    }

    fun check(): TransitCheck {
        val outbound = Binder.get(env).bind("domuvai.law-watch.sources", Bindable.listOf(Outbound::class.java)).orElse(emptyList())
        val urls = mapOf("DOMUVAI_WEB_URL" to prop("domuvai.web-url"), "DOMUVAI_PUBLIC_URL" to prop("domuvai.public-url")) +
            outbound.associate { "law watch source ${it.id}" to it.url.orEmpty() }
        return TransitCheck(prop("spring.datasource.url"), prop("domuvai.auth.issuer-uri"), urls, prop("domuvai.transit.insecure-local"))
    }

    private fun prop(key: String) = env.getProperty(key).orEmpty()

    /** An outbound address as configured — only its id and url are read here. */
    class Outbound(val id: String?, val url: String?)

    companion object {
        private const val TLS = "SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()"

        /** What the database says of one fresh connection of this DataSource: whether it is TLS. */
        fun tls(dataSource: DataSource): Boolean =
            dataSource.connection.use { c -> c.createStatement().use { s -> s.executeQuery(TLS).use { it.next() && it.getBoolean(1) } } }
    }
}
