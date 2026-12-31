package zues.app.rail

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/** Who carries an intent to a bank. Only [SandboxRailProvider] exists: no live provider is built (ADR-007, until counsel answers). */
interface RailProvider {
    val name: String

    /** Hands the intent on; returns the provider's reference for it. */
    fun initiate(intent: PaymentIntent): String
}

/** The in-memory sandbox: it reaches no bank and moves no money; it only remembers what it was handed. */
class SandboxRailProvider : RailProvider {
    override val name = RailProviderCheck.SANDBOX
    val initiated = ConcurrentLinkedQueue<UUID>()

    override fun initiate(intent: PaymentIntent): String {
        initiated += intent.id
        return "sandbox-${intent.id}"
    }
}

/**
 * The condition of ADR-007's acceptance (the owner, 2026-12-31): no initiation reaches a real bank account until counsel's
 * answer on the licensing route (§2) is recorded in the ADR. `DOMUVAI_RAIL_PROVIDER` absent or `sandbox` starts the
 * sandbox; **any other value stops the start** — a missing answer is never read as consent. Logged at every start.
 */
class RailProviderCheck(value: String) {
    private val value = value.trim()

    // Basis: ADR-007 §4 "Until counsel answers" — the condition of the owner's acceptance (2026-12-31), not a rule of the catalogue.
    fun enforce(): RailProvider {
        if (value.isNotEmpty() && value != SANDBOX) {
            log.error("payment rail ($ADR): $SWITCH is '{}' — refused: no live provider may run before counsel's answer on $ADR §2 is recorded", value)
            throw LiveRailRefused(value)
        }
        log.warn("payment rail ($ADR): $SWITCH is {} — the in-memory sandbox; no payment reaches a bank (counsel has not answered $ADR §2)", value.ifEmpty { "not set" })
        return SandboxRailProvider()
    }

    companion object {
        const val SWITCH = "DOMUVAI_RAIL_PROVIDER"
        const val SANDBOX = "sandbox"
        const val ADR = "ADR-007"
        private val log = LoggerFactory.getLogger(RailProviderCheck::class.java)
    }
}

/** The start refused: a provider other than the sandbox was asked for. */
class LiveRailRefused(value: String) : IllegalStateException(
    "the application does not start: ${RailProviderCheck.SWITCH}='$value' asks for a payment provider other than the sandbox, and " +
        "${RailProviderCheck.ADR} is accepted only on the condition that counsel confirms the licensing route (§2) before any real " +
        "money moves — no counsel answer is recorded. Unset it or set it to '${RailProviderCheck.SANDBOX}'",
)

/** The one place a [RailProvider] is made: at start, through the check, so a refused value stops the application. */
@Configuration
class RailProviderConfig {
    @Bean
    fun railProvider(env: Environment): RailProvider = RailProviderCheck(env.getProperty("domuvai.rail.provider").orEmpty()).enforce()
}
