package zues.app

import org.junit.jupiter.api.Test
import org.springdoc.core.configuration.SpringDocConfiguration
import org.springdoc.core.configuration.SpringDocJacksonKotlinModuleConfiguration
import org.springdoc.core.configuration.SpringDocKotlinConfiguration
import org.springdoc.core.configuration.SpringDocSpecPropertiesConfiguration
import org.springdoc.core.properties.SpringDocConfigProperties
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import zues.app.assembly.Acting
import zues.app.assembly.AssemblyActs
import zues.app.assembly.AssemblyService
import zues.app.assembly.AttendanceService
import zues.app.assembly.MinutesReading
import zues.app.assembly.MinutesRecord
import zues.app.assembly.ProtocolArchiveService
import zues.app.assembly.NoticeService
import zues.app.assembly.PetitionService
import zues.app.assembly.ProxyService
import zues.app.assembly.SittingService
import zues.app.identity_org.LoginAdministration
import zues.app.identity_org.Logins
import zues.app.identity_org.PartyNames
import zues.app.identity_org.MandateAdministration
import zues.app.identity_org.MandateReading
import zues.app.identity_org.WhoAsks
import zues.app.intake.ImportService
import zues.app.money.ArrearsService
import zues.app.money.ChargeRunService
import zues.app.money.ChargeRunStore
import zues.app.money.FundAccountService
import zues.app.money.MoneyAccess
import zues.app.money.FundHandoverService
import zues.app.money.HandoverSignatureService
import zues.app.money.FundService
import zues.app.money.HeadcountCheckService
import zues.app.money.IssuedPeriodsService
import zues.app.money.LedgerReads
import zues.app.money.PaymentService
import zues.app.money.StatementService
import zues.app.registry.BookAccessService
import zues.app.registry.BookDisclosures
import zues.app.registry.BookLists
import zues.app.registry.BookRetentionService
import zues.app.registry.BookService
import zues.app.registry.DeclarationService
import zues.app.registry.OwnershipService
import zues.app.registry.RegistryService
import java.io.File
import java.time.Clock

/**
 * The published HTTP contract is generated from the running code (ADR-013).
 *
 * Boots the web layer only — every controller, its collaborators mocked — so no database and no
 * Docker are needed. springdoc reads the controllers and their Kotlin types and the raw spec goes to
 * `build/openapi/api-docs.json`; `tools/build_openapi.py` (gate 6/9) merges each operation's rule
 * citations and publishes `docs/api/openapi.json`. A new controller collaborator is mocked here.
 */
@WebMvcTest(
    properties = [
        "springdoc.api-docs.version=openapi_3_1",
        "springdoc.default-produces-media-type=application/json",
    ],
)
@ImportAutoConfiguration(
    SpringDocConfiguration::class, SpringDocConfigProperties::class, SpringDocSpecPropertiesConfiguration::class,
    SpringDocWebMvcConfiguration::class, SpringDocKotlinConfiguration::class,
    SpringDocJacksonKotlinModuleConfiguration::class,
)
class OpenApiContractTest {

    @Autowired lateinit var mvc: MockMvc

    @MockitoBean lateinit var acting: Acting
    @MockitoBean lateinit var paymentIntents: zues.app.rail.PaymentIntents
    @MockitoBean lateinit var paymentIntentAccess: zues.app.rail.PaymentIntentAccess
    @MockitoBean lateinit var assemblyActs: AssemblyActs
    @MockitoBean lateinit var assemblyReads: zues.app.assembly.AssemblyReads
    @MockitoBean lateinit var postedNotices: zues.app.assembly.PostedNotices
    @MockitoBean lateinit var voteActs: zues.app.assembly.VoteActs
    @MockitoBean lateinit var decisionActs: zues.app.assembly.DecisionActs
    @MockitoBean lateinit var protocolPostings: zues.app.assembly.ProtocolPostingService
    @MockitoBean lateinit var paperProtocolPostings: zues.app.assembly.PaperProtocolPostings
    @MockitoBean lateinit var absenteeBallots: zues.app.assembly.AbsenteeBallotService
    @MockitoBean lateinit var paperDecisions: zues.app.assembly.PaperDecisions
    @MockitoBean lateinit var assemblyRows: zues.app.assembly.AssemblyRows
    @MockitoBean lateinit var expulsions: zues.app.assembly.Expulsions
    @MockitoBean lateinit var managementContracts: zues.app.registry.ManagementContracts
    @MockitoBean lateinit var filingParticularsEntries: zues.app.registry.FilingParticularsEntries
    @MockitoBean lateinit var municipalWaste: zues.app.registry.MunicipalWaste
    @MockitoBean lateinit var commonParts: zues.app.registry.CommonParts
    @MockitoBean lateinit var partyEntranceTie: zues.app.registry.PartyEntranceTie
    @MockitoBean lateinit var associationActivities: zues.app.compliance.AssociationActivities
    @MockitoBean lateinit var absenteeMerges: zues.app.assembly.AbsenteeMergeService
    @MockitoBean lateinit var assemblies: AssemblyService
    @MockitoBean lateinit var attendance: AttendanceService
    @MockitoBean lateinit var notices: NoticeService
    @MockitoBean lateinit var noticeSends: zues.app.assembly.NoticeSends
    @MockitoBean lateinit var noticeReleases: zues.app.assembly.NoticeReleases
    @MockitoBean lateinit var petitions: PetitionService
    @MockitoBean lateinit var proxies: ProxyService
    @MockitoBean lateinit var sittings: SittingService
    @MockitoBean lateinit var minutes: MinutesReading
    @MockitoBean lateinit var protocolArchive: ProtocolArchiveService
    @MockitoBean lateinit var minutesRecord: MinutesRecord
    @MockitoBean lateinit var yearly: zues.app.assembly.YearlyAssembly
    @MockitoBean lateinit var imports: ImportService
    @MockitoBean lateinit var reproductions: zues.app.intake.FeeSheetReproductions
    @MockitoBean lateinit var goLiveGate: zues.app.intake.GoLiveGate
    @MockitoBean lateinit var importGuard: zues.app.intake.ImportGuard
    @MockitoBean lateinit var logins: Logins
    @MockitoBean lateinit var names: PartyNames
    @MockitoBean lateinit var loginAdministration: LoginAdministration
    @MockitoBean lateinit var houseRulesAdministration: zues.app.identity_org.HouseRulesAdministration
    @MockitoBean lateinit var houseRulesReading: zues.app.identity_org.HouseRulesReading
    @MockitoBean lateinit var personalDataClocks: zues.app.policy.PersonalDataClocks
    @MockitoBean lateinit var mandateAdministration: MandateAdministration
    @MockitoBean lateinit var staffAssignments: zues.app.identity_org.StaffAssignmentAdministration
    @MockitoBean lateinit var municipalAccess: zues.app.identity_org.MunicipalAccessAdministration
    @MockitoBean lateinit var delegatedPowers: zues.app.identity_org.DelegatedPowersAdministration
    @MockitoBean lateinit var serviceLevels: zues.app.identity_org.ServiceLevels
    @MockitoBean lateinit var mandateReading: MandateReading
    @MockitoBean lateinit var refusalToServe: zues.app.identity_org.RefusalToServe
    @MockitoBean lateinit var pmRegistrations: zues.app.identity_org.PmRegistrations
    @MockitoBean lateinit var pmInsurances: zues.app.identity_org.PmInsurances
    @MockitoBean lateinit var dataAgreements: zues.app.identity_org.DataAgreements
    @MockitoBean lateinit var firmContracts: zues.app.identity_org.FirmContracts
    @MockitoBean lateinit var deployment: zues.app.identity_org.Deployment
    @MockitoBean lateinit var associations: zues.app.identity_org.Associations
    @MockitoBean lateinit var associationAgreements: zues.app.identity_org.AssociationAgreementGeneration
    @MockitoBean lateinit var whoAsks: WhoAsks
    @MockitoBean lateinit var executionTasks: zues.app.assembly.ExecutionTasks
    @MockitoBean lateinit var courtActs: zues.app.assembly.CourtActs
    @MockitoBean lateinit var moneyAccess: MoneyAccess
    @MockitoBean lateinit var headcount: HeadcountCheckService
    @MockitoBean lateinit var issuedPeriods: IssuedPeriodsService
    @MockitoBean lateinit var bookAccess: BookAccessService
    @MockitoBean lateinit var arrears: ArrearsService
    @MockitoBean lateinit var arrearsByOwner: zues.app.money.ArrearsByOwnerService
    @MockitoBean lateinit var arrearsNotices: zues.app.money.ArrearsNoticeService
    @MockitoBean lateinit var defaultInterest: zues.app.money.DefaultInterestService
    @MockitoBean lateinit var chargeRuns: ChargeRunService
    @MockitoBean lateinit var chargeRunStore: ChargeRunStore
    @MockitoBean lateinit var fund: FundAccountService
    @MockitoBean lateinit var tariffVersions: zues.app.money.TariffVersions
    @MockitoBean lateinit var budgets: zues.app.money.Budgets
    @MockitoBean lateinit var annualAccounts: zues.app.money.AnnualAccountsService
    @MockitoBean lateinit var fundAdequacies: zues.app.money.FundAdequacies
    @MockitoBean lateinit var handoverPacks: zues.app.evidence.HandoverPacks
    @MockitoBean lateinit var documentUploads: zues.app.evidence.DocumentUploads
    @MockitoBean lateinit var caseFiles: zues.app.evidence.CaseFiles
    @MockitoBean lateinit var constativeProtocols: zues.app.evidence.ConstativeProtocols
    @MockitoBean lateinit var fundView: FundService
    @MockitoBean lateinit var monthlyReports: zues.app.money.MonthlyReportService
    @MockitoBean lateinit var monthlyReportCorrections: zues.app.money.MonthlyReportCorrections
    @MockitoBean lateinit var fundHandover: FundHandoverService
    @MockitoBean lateinit var handoverSigning: HandoverSignatureService
    @MockitoBean lateinit var handoverPaperActs: zues.app.money.HandoverPaperActService
    @MockitoBean lateinit var ledger: LedgerReads
    @MockitoBean lateinit var payments: PaymentService
    @MockitoBean lateinit var remissions: zues.app.money.RemissionService
    @MockitoBean lateinit var chargeNotes: zues.app.money.ChargeNoteService
    @MockitoBean lateinit var firmLedger: zues.app.money.FirmLedger
    @MockitoBean lateinit var commonIncome: zues.app.money.CommonIncomeService
    @MockitoBean lateinit var dunning: zues.app.money.DunningService
    @MockitoBean lateinit var obligationCertificates: zues.app.money.ObligationCertificateService
    @MockitoBean lateinit var enforcementPackets: zues.app.money.EnforcementPacketService
    @MockitoBean lateinit var statements: StatementService
    @MockitoBean lateinit var unitStatements: zues.app.money.UnitStatements
    @MockitoBean lateinit var capabilityDispatcher: zues.app.agent.CapabilityDispatcher
    @MockitoBean lateinit var escalationStore: zues.app.agent.internal.EscalationStore
    @MockitoBean lateinit var evidenceReads: zues.app.agent.internal.EvidenceReads
    @MockitoBean lateinit var processingModes: zues.app.agent.ProcessingModes
    @MockitoBean lateinit var providerAgreements: zues.app.agent.ProviderAgreements
    @MockitoBean lateinit var book: BookService
    @MockitoBean lateinit var retention: BookRetentionService
    @MockitoBean lateinit var bookLists: BookLists
    @MockitoBean lateinit var disclosures: BookDisclosures
    @MockitoBean lateinit var deviations: zues.app.compliance.Deviations
    @MockitoBean lateinit var legalHealth: zues.app.compliance.LegalHealthReading
    @MockitoBean lateinit var penaltyRisks: zues.app.compliance.PenaltyRiskReading
    @MockitoBean lateinit var riskBoard: zues.app.compliance.RiskBoardReading
    @MockitoBean lateinit var filingPackets: zues.app.compliance.FilingPackets
    @MockitoBean lateinit var filingTasks: zues.app.compliance.FilingTasks
    @MockitoBean lateinit var cashboxAudits: zues.app.compliance.CashboxAudits
    @MockitoBean lateinit var agendaTemplate: zues.app.assembly.AgendaTemplate
    @MockitoBean lateinit var foundingFilings: zues.app.compliance.FoundingFilings
    @MockitoBean lateinit var obligations: zues.app.compliance.Obligations
    @MockitoBean lateinit var escalationNotices: zues.app.compliance.EscalationNotices
    @MockitoBean lateinit var processingRegister: zues.app.compliance.ProcessingRegisterReading
    @MockitoBean lateinit var demotionNotices: zues.app.compliance.DemotionNotices
    @MockitoBean lateinit var declarations: DeclarationService
    @MockitoBean lateinit var declarationFiling: zues.app.registry.DeclarationFiling
    @MockitoBean lateinit var bookEntries: zues.app.registry.BookEntries
    @MockitoBean lateinit var registrations: zues.app.registry.Registrations
    @MockitoBean lateinit var ownership: OwnershipService
    @MockitoBean lateinit var myUnits: zues.app.registry.MyUnits
    @MockitoBean lateinit var bindingDecisions: zues.app.registry.BindingDecisionsRead
    @MockitoBean lateinit var registry: RegistryService
    @MockitoBean lateinit var workOrders: zues.app.maintenance.WorkOrders
    @MockitoBean lateinit var technicalPassports: zues.app.maintenance.TechnicalPassports
    @MockitoBean lateinit var assets: zues.app.maintenance.Assets
    @MockitoBean lateinit var accessRequests: zues.app.maintenance.AccessRequests
    @MockitoBean lateinit var violations: zues.app.maintenance.Violations
    @MockitoBean lateinit var tenders: zues.app.maintenance.Tenders
    @MockitoBean lateinit var defectReports: zues.app.maintenance.DefectReports
    @MockitoBean lateinit var energyProgrammes: zues.app.maintenance.EnergyProgrammes
    @MockitoBean lateinit var repairPlans: zues.app.maintenance.RepairPlans
    @MockitoBean lateinit var planSummaries: zues.app.maintenance.PlanSummaries
    @MockitoBean lateinit var sharedFacilities: zues.app.maintenance.SharedFacilityService

    @TestConfiguration
    class SystemClock {
        @Bean fun clock(): Clock = Clock.systemUTC()
    }

    @Test
    fun `the published contract is generated from the controllers`() {
        val spec = mvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk)
            .andReturn().response.contentAsString
        File("build/openapi/api-docs.json").apply { parentFile.mkdirs() }.writeText(spec)
    }
}
