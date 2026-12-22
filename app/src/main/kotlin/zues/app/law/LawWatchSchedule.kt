package zues.app.law

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.SchedulingConfigurer
import org.springframework.scheduling.config.ScheduledTaskRegistrar
import org.springframework.scheduling.support.CronTrigger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.ZoneId

/** The worker's fetcher: one GET. Anything but a 2xx with a body is a failure, never "no change" (PM-LAW-008). */
class HttpSourceFetcher(private val timeout: Duration = Duration.ofSeconds(60)) : SourceFetcher {
    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(timeout).build()

    // Rule: PM-LAW-008
    override fun fetch(source: WatchedSource): Fetched {
        val response = client.send(HttpRequest.newBuilder(URI.create(source.url)).timeout(timeout).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
        val body = response.body()
        return when {
            response.statusCode() !in 200..299 -> Fetched.Unreachable("HTTP ${response.statusCode()}")
            body == null || body.isEmpty() -> Fetched.Unreachable("HTTP ${response.statusCode()} with an empty body")
            else -> Fetched.Content(body, response.headers().firstValue("Content-Type").orElse(null))
        }
    }
}

/**
 * The worker's watch (ADR-003): started with `DOMUVAI_WORKER_LAW_WATCH=on`, it polls each configured source on that
 * source's own cron, Sofia time. The sources and the run count after which a silent source is an incident are
 * configuration (`domuvai.law-watch.*`); an operational setting, not a legal number. Watching nothing is refused at
 * start: an empty list would look exactly like a quiet statute.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = ["domuvai.worker.law-watch"], havingValue = "on")
class LawWatchSchedule(private val watcher: LawWatcher, environment: Environment) : SchedulingConfigurer {
    private val binder = Binder.get(environment)
    private val sources = binder.bind("domuvai.law-watch.sources", Bindable.listOf(WatchedSource::class.java)).orElse(emptyList())
    private val deadAfter = binder.bind("domuvai.law-watch.dead-after", Int::class.java)
        .orElseThrow { IllegalStateException("domuvai.law-watch.dead-after is not set: after how many failed runs is a source dead?") }

    init {
        check(sources.isNotEmpty()) { "the law watch is on and watches no source (domuvai.law-watch.sources)" }
        check(sources.map { it.id }.toSet().size == sources.size) { "two watched sources share an id" }
    }

    // Rule: PM-LAW-004
    override fun configureTasks(registrar: ScheduledTaskRegistrar) {
        val fetcher = HttpSourceFetcher()
        sources.forEach { source ->
            registrar.addTriggerTask({ watcher.poll(source, fetcher, deadAfter) }, CronTrigger(source.schedule, ZoneId.of("Europe/Sofia")))
        }
    }
}
