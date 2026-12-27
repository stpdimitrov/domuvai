package zues.app

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * The start-up check of encryption in transit against a real TLS Postgres (PM-SEC-010, ADR-017 §2.4): the shared IT
 * server speaks TLS with a CA made at test start, and every IT connects verify-full — so every IT's start passes the
 * check on a real TLS connection. Here, that pass and the check broken on purpose. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
class TransitCheckIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()
        private const val SCHEMAS = "registry,identity_org,assembly,money,maintenance,compliance,evidence,intake,app,public"
    }

    private fun source(url: String) = DriverManagerDataSource(url, postgres.username, postgres.password)

    @Test
    fun `PM-SEC-010 a verify-full TLS connection to the real database passes`() {
        val result = TransitCheck(TransitCheck.Database(listOf(postgres.jdbcUrl)), "https://id.example.test/realms/domuvai", emptyMap(), "")
            .enforce { TransitStartCheck.tls(source(postgres.jdbcUrl)) }
        assertThat(result).allMatch { it.passed }
        assertThat(result.map { it.toString() }).anyMatch { "the live database connection reports TLS: pg_stat_ssl.ssl is true" in it }
    }

    @Test
    fun `PM-SEC-010 the live answer is the server's own — a connection without TLS is reported as one`() {
        val plain = postgres.jdbcUrl.replace("sslmode=verify-full", "sslmode=disable")
        assertThat(TransitStartCheck.tls(source(plain))).isFalse()
        // the URL in order, the connection not encrypted (a pooler or proxy that ends TLS): the start is refused
        val refused = assertThrows<TransitNotEncrypted> {
            TransitCheck(TransitCheck.Database(listOf(postgres.jdbcUrl)), "", emptyMap(), "").enforce { TransitStartCheck.tls(source(plain)) }
        }
        assertThat(refused.failed.map { it.toString() }).containsExactly("assertion 1 FAIL — the live database connection reports TLS: pg_stat_ssl.ssl is false: the connection is not encrypted")
    }

    @Test
    fun `PM-SEC-010 the application started with sslmode=prefer does not start`() {
        val prefer = postgres.jdbcUrl.replace("sslmode=verify-full", "sslmode=prefer")
        val failure = assertThrows<Exception> {
            SpringApplicationBuilder(DomuvaiApplication::class.java)
                .run("--spring.datasource.url=$prefer&currentSchema=$SCHEMAS", "--spring.datasource.username=${postgres.username}",
                    "--spring.datasource.password=${postgres.password}", "--server.port=0").close()
        }
        val cause = generateSequence(failure as Throwable) { it.cause }.last()
        assertThat(cause).isInstanceOf(TransitNotEncrypted::class.java).hasMessageContaining("sslmode is prefer, not verify-full").hasMessageContaining("ADR-017 §2.4")
    }
}
