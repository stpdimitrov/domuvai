package zues.app.agent

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.app.EntranceScope
import zues.app.agent.internal.ProposalWriter
import zues.app.money.PaymentService

/**
 * The dependency rule of ADR-016 §2.2: in one JVM a database role holds only if the agent's code cannot reach another
 * module's write API in-process. So `zues.app.agent..` depends on itself, the platform libraries, the kernel and an
 * allow-list of other modules' published READ interfaces — and on nothing else of theirs. `zues.law` is the dated
 * configuration every legal number and version comes from (ADR-016's title), not a module of the application. The list is empty until a
 * capability needs a read; each line added names a read interface, never a service, command or repository.
 */
class AgentBoundaryTest {

    companion object {
        /** Other modules' published read interfaces the agent may call, by fully-qualified name. */
        val READ_INTERFACES: Set<String> = setOf(
            "zues.app.law.ImpactIndex", "zues.app.law.ImpactIndex\$Companion", "zues.app.law.RuleImpact",   // the rule ids of the catalogue in force (PM-AI-005)
            "zues.app.UnitEntrance",
            "zues.app.assembly.NoticeReleased",   // assembly's outbox event: how the agent learns of a release (ADR-016 §2.4 step 5)
            "zues.app.assembly.NoticeDrafts", "zues.app.assembly.NoticeDraft",   // assembly's port for reading a draft notice: the agent answers it (ADR-016 §2.4)   // which entrance the registry holds a unit in, under the asker's scope (PM-AI-006)
            // who is asking and what they may do — the policy decides and writes nothing (PM-AI-006)
            "zues.app.policy.WhoIsAsking", "zues.app.policy.Asking", "zues.app.policy.Login", "zues.app.policy.Policy",
            "zues.app.policy.Action", "zues.app.policy.Resource", "zues.app.policy.Resource\$OfEntrance", "zues.app.policy.Decision", "zues.app.policy.Held",
            "zues.app.policy.Role",   // the role a decision names, kept beside a read of the escalations (PM-SEC-004)
            // a unit's statement, read as the asker may read it (PM-SEC-002)
            "zues.app.money.UnitStatements", "zues.app.money.UnitStatement", "zues.app.money.StatementLine", "zues.app.money.MoneyReadForbidden",
            // the internal rules in force, read as the asker may read them (PM-GOV-017)
            "zues.app.identity_org.HouseRulesInForce", "zues.app.identity_org.HouseRulesVersion",
            "zues.app.identity_org.ProcessingAgreements",   // whether the entrance's processing agreement is on file (PM-AI-013, PM-SEC-006)
            "zues.app.identity_org.Deployment", "zues.app.identity_org.DeploymentMode",   // which deployment mode decides whose agreement EXTERNAL_EU needs (PM-AI-013)
            "zues.app.policy.Resource\$Deployment",   // the administrator's provider agreements are the deployment's (PM-AI-013)
            "zues.app.identity_org.MandateAnswer", "zues.app.identity_org.MandateAnswer\$Done", "zues.app.identity_org.MandateAnswer\$Refused",
            // the platform's field cipher: the agent's personal fields are stored sealed under the entrance's key (PM-SEC-010)
            "zues.app.FieldCipher", "zues.app.PersonalField", "zues.app.PlaintextToSeal",
        )

        /** What the agent may not do with the database scope: enter one, leave one, or make one — it only reads the asking person's. */
        private val SCOPE_MAKING = setOf("within", "enter", "restore", "of", "<init>", "copy")

        /** The one event listener: no person is asking, so it enters the one entrance its event names, and no other. */
        private const val RELEASE_LISTENER = "zues.app.agent.internal.ReleaseOutcome"
        private val ONE_ENTRANCE = setOf("within", "of")

        fun makesNoScope(): ArchRule = noClasses().that().resideInAPackage("zues.app.agent..")
            .should().callCodeUnitWhere(
                com.tngtech.archunit.base.DescribedPredicate.describe("a call that enters, leaves or makes an EntranceScope") { call ->
                    (call.target.owner.name == SCOPE || call.target.owner.name.startsWith("$SCOPE\$")) && call.target.name in SCOPE_MAKING &&
                        !(call.originOwner.name == RELEASE_LISTENER && call.target.name in ONE_ENTRANCE)
                },
            )
            .because("PM-AI-006: the agent runs in the asking person's scope and can never widen it, to SYSTEM or a firm's")

        private val PLATFORM = arrayOf("java..", "javax..", "kotlin..", "org.jetbrains..", "org.springframework..", "org.slf4j..", "zues.kernel..", "zues.law..", "zues.app.agent..")

        /** The application's own frame, not a module: the database scope every connection is handed out with. */
        private const val SCOPE = "zues.app.EntranceScope"

        fun onlyReadInterfaces(): ArchRule = classes().that().resideInAPackage("zues.app.agent..")
            .should().onlyDependOnClassesThat(
                com.tngtech.archunit.base.DescribedPredicate.describe("the agent's own, the platform's or an allow-listed read interface") {
                    it.isPrimitive || it.isArray || PLATFORM.any { p -> it.packageName == p.removeSuffix("..") || it.packageName.startsWith(p.removeSuffix("..") + ".") } ||
                        it.name in READ_INTERFACES || it.name == SCOPE || it.name.startsWith("$SCOPE$")
                },
            )
            .because("ADR-016 §2.2, PM-AI-008: the agent reaches no write API of another module")
    }

    private val agent: JavaClasses = ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages("zues.app.agent")

    @Test
    fun `PM-AI-008 the agent module depends on no other module's write API - only on allow-listed read interfaces`() {
        assertThat(agent.map { it.name }).contains(CapabilityDispatcher::class.java.name)   // the import saw the module
        onlyReadInterfaces().check(agent)
    }

    // Rule: PM-AI-002 — a proposal is written only through the one dispatcher, so what it refuses writes nothing
    @Test
    fun `PM-AI-002 a proposal is stored only through the dispatcher - no other class calls the writer`() {
        val onlyTheDispatcher = noClasses().that().doNotHaveFullyQualifiedName(CapabilityDispatcher::class.java.name)
            .should().callMethodWhere(
                com.tngtech.archunit.base.DescribedPredicate.describe("ProposalWriter.write") { call ->
                    call.target.name == "write" && call.target.owner.isAssignableTo(ProposalWriter::class.java)
                },
            )
        onlyTheDispatcher.check(agent)
        assertThatThrownBy { onlyTheDispatcher.check(ClassFileImporter().importClasses(WritesAround::class.java)) }.hasMessageContaining("write")
    }

    // Rule: PM-AI-006 — the agent reads the scope it was given and never makes another; the release listener, which
    // nobody asks, enters its event's one entrance
    @Test
    fun `PM-AI-006 no agent class enters, leaves or makes a database scope - not SYSTEM, not a firm's`() {
        makesNoScope().check(agent)
        assertThatThrownBy { makesNoScope().check(ClassFileImporter().importClasses(WidensScope::class.java)) }.hasMessageContaining("within")
        assertThatThrownBy { makesNoScope().check(ClassFileImporter().importClasses(MakesAScope::class.java)) }.hasMessageContaining("<init>")
    }

    /** A handler-shaped class that reads as the system — what the rule above exists to stop. */
    class WidensScope { fun read() = EntranceScope.within(EntranceScope.System("the agent, reading everything")) { 1 } }

    /** One that makes a firm's scope of two entrances. */
    class MakesAScope { fun make(): EntranceScope = EntranceScope.Entrances(setOf(java.util.UUID.randomUUID(), java.util.UUID.randomUUID())) }

    /** A class that writes a proposal past the dispatcher — what the rule above exists to stop. */
    class WritesAround(private val writer: ProposalWriter) {
        fun around(request: CapabilityRequest, proposal: Output.Proposal) = writer.write(request, proposal)
    }

    /** A class in the agent's packages that calls the money module's payment service — what the rule exists to stop. */
    class ReachesAWriteApi(private val payments: PaymentService) { fun reach() = payments.toString() }

    @Test
    fun `PM-AI-008 the rule fires on an agent class that reaches money's payment service`() {
        val offender = ClassFileImporter().importClasses(ReachesAWriteApi::class.java)
        assertThatThrownBy { onlyReadInterfaces().check(offender) }.hasMessageContaining("PaymentService")
    }
}
