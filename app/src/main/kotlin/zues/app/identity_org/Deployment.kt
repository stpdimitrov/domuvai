package zues.app.identity_org

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The two ways the platform is run (Rule: PM-PMC-014): an owner-manager running their own entrance with no company at
 * all, or a firm running a portfolio. One setting for the whole deployment, never per entrance.
 */
enum class DeploymentMode { SELF_MANAGED, PROFESSIONAL }

/** What a mode switches on beyond the statutory features, which both have. */
enum class DeploymentFeature {
    /** The firm's own mandate (`PMC`) and its entry in the register of professional managers (PM-PMC-001, PM-PMC-004). */
    PROFESSIONAL_MANAGER,
}

/** The deployment's mode and the features it switches on. Nothing personal in it. */
data class DeploymentView(val mode: DeploymentMode, val features: List<DeploymentFeature>)

/** A feature this deployment's mode does not have was asked for: nothing is stored. */
class NotInThisDeployment(message: String) : RuntimeException(message)

/**
 * The deployment's mode (Rule: PM-PMC-014), from `DOMUVAI_DEPLOYMENT_MODE`: `SELF_MANAGED` unless told otherwise, and
 * any other word stops the application at start — a mistyped mode is never quietly the default. In `SELF_MANAGED` the
 * commercial modules are off: no firm, so no firm's mandate and no register entry; every statutory feature stays.
 */
@Component
class Deployment(@Value("\${domuvai.deployment.mode:SELF_MANAGED}") setting: String = "SELF_MANAGED") {

    // Rule: PM-PMC-014
    val mode: DeploymentMode = setting.trim().let { word -> DeploymentMode.entries.firstOrNull { it.name == word } }
        ?: throw IllegalStateException("DOMUVAI_DEPLOYMENT_MODE is one of ${DeploymentMode.entries.joinToString()} — not '$setting' (PM-PMC-014)")

    // Rule: PM-PMC-014
    val features: List<DeploymentFeature> = when (mode) {
        DeploymentMode.SELF_MANAGED -> emptyList()
        DeploymentMode.PROFESSIONAL -> listOf(DeploymentFeature.PROFESSIONAL_MANAGER)
    }

    /** Refuses, before anything is stored, what [feature] alone allows where this deployment does not have it. */
    // Rule: PM-PMC-014
    fun require(feature: DeploymentFeature, what: String) {
        if (feature !in features) throw NotInThisDeployment("$what belongs to a professional deployment: this one is self-managed, with no company (PM-PMC-014)")
    }

    fun has(feature: DeploymentFeature): Boolean = feature in features

    companion object {
        val SELF_MANAGED = Deployment("SELF_MANAGED")
        val PROFESSIONAL = Deployment("PROFESSIONAL")
    }
}

/**
 * The deployment's mode and its features (Rule: PM-PMC-014), for the console to show only what the mode has. Read by any
 * signed-in user through the sign-in every request under `/api` passes (ADR-011); it holds nothing personal, so no policy
 * line decides it.
 */
@RestController
@RequestMapping("/api/identity")
class DeploymentController(private val deployment: Deployment) {

    // Rule: PM-PMC-014
    @GetMapping("/deployment")
    fun deployment(): DeploymentView = DeploymentView(deployment.mode, deployment.features)
}

