package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.whenever
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID
import java.math.BigDecimal

/**
 * The HTTP edge for units, with the service mocked — proves routing and how the two
 * failure modes surface (invalid parts → 400, unknown entrance → 404) without a database.
 */
@WebMvcTest(RegistryController::class)
@org.springframework.context.annotation.Import(zues.app.identity_org.WhoAsks::class, BookEntries::class, Registrations::class)
class RegistryUnitsWebTest {

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper

    @MockitoBean lateinit var registry: RegistryService
    @MockitoBean lateinit var ownership: OwnershipService
    @MockitoBean lateinit var ownerUserRights: OwnerUserRightsEntries
    @MockitoBean lateinit var temporaryOccupants: TemporaryOccupantEntries
    @MockitoBean lateinit var births: HouseholdBirthEntries
    @MockitoBean lateinit var policy: zues.app.policy.Policy
    @MockitoBean lateinit var logins: zues.app.identity_org.Logins
    @MockitoBean lateinit var clock: java.time.Clock

    private val entranceId = UUID.randomUUID()
    private val body = RegisterUnitsRequest(
        listOf(NewUnitRequest("ап. 1", "FLAT", null, "100.0000", false)),
    )

    private fun postUnits() = post("/api/registry/entrances/$entranceId/units")
        .contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(body))

    @Test
    fun `POST units returns 201 with the created ids`() {
        val id = UUID.randomUUID()
        whenever(registry.registerUnits(any(), any())).thenReturn(listOf(id))

        mvc.perform(postUnits())
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.unitIds[0]").value(id.toString()))
    }

    @Test
    fun `ideal parts that do not sum to 100 percent are a 400`() {
        whenever(registry.registerUnits(any(), any()))
            .thenThrow(IllegalStateException("ideal parts sum to 99.980000%, must be 100.000000% (PM-ORG-002)"))

        mvc.perform(postUnits()).andExpect(status().isBadRequest)
    }

    @Test
    fun `units for an unknown entrance are a 404`() {
        whenever(registry.registerUnits(any(), any()))
            .thenThrow(NoSuchElementException("no entrance $entranceId"))

        mvc.perform(postUnits()).andExpect(status().isNotFound)
    }

    @Test
    fun `PM-ORG-009 a unit is registered with its business use and its separate entrance as two facts`() {
        val commands = argumentCaptor<List<RegisterUnit>>()
        whenever(registry.registerUnits(any(), commands.capture())).thenReturn(List(4) { UUID.randomUUID() })

        mvc.perform(
            post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON).content(
                """{"units":[
                     {"designation":"магазин 1","unitType":"FLAT","idealParts":"30.0000","businessUse":true},
                     {"designation":"магазин 2","unitType":"FLAT","idealParts":"30.0000","businessUse":true,"separateEntrance":true},
                     {"designation":"ап. 1","unitType":"FLAT","idealParts":"20.0000","separateEntrance":true},
                     {"designation":"ап. 2","unitType":"FLAT","idealParts":"20.0000"}
                   ]}""",
            ),
        ).andExpect(status().isCreated)

        assertThat(commands.firstValue.map { it.businessUse to it.separateEntrance })
            .containsExactly(true to false, true to true, false to true, false to false)
    }

    @Test
    fun `PM-ORG-009 GET units returns business use and the separate entrance apart`() {
        whenever(registry.listUnits(entranceId)).thenReturn(
            listOf(
                PropertyUnit(UUID.randomUUID(), entranceId, "магазин 1", "FLAT", null, BigDecimal("60.0000"), separateEntrance = false, businessUse = true),
                PropertyUnit(UUID.randomUUID(), entranceId, "ап. 1", "FLAT", null, BigDecimal("40.0000"), separateEntrance = true, businessUse = false),
            ),
        )
        mvc.perform(get("/api/registry/entrances/$entranceId/units"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].businessUse").value(true))
            .andExpect(jsonPath("$[0].separateEntrance").value(false))
            .andExpect(jsonPath("$[1].businessUse").value(false))
            .andExpect(jsonPath("$[1].separateEntrance").value(true))
    }

    @Test
    fun `PM-ORG-003 units sent without ideal parts reach the registry with none, for it to derive`() {
        val commands = argumentCaptor<List<RegisterUnit>>()
        whenever(registry.registerUnits(any(), commands.capture())).thenReturn(List(2) { UUID.randomUUID() })
        mvc.perform(
            post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON).content(
                """{"units":[{"designation":"ап. 1","unitType":"FLAT","areaM2":60},{"designation":"ап. 2","unitType":"FLAT","areaM2":40}]}""",
            ),
        ).andExpect(status().isCreated)
        assertThat(commands.firstValue.map { it.idealParts }).containsExactly(null, null)
    }

    @Test
    fun `PM-ORG-003 GET units says whether each unit's ideal parts were declared or derived`() {
        whenever(registry.listUnits(entranceId)).thenReturn(
            listOf(
                PropertyUnit(UUID.randomUUID(), entranceId, "ап. 1", "FLAT", BigDecimal("60.00"), BigDecimal("60.0000"), false, idealPartsSource = "DERIVED"),
                PropertyUnit(UUID.randomUUID(), entranceId, "ап. 2", "FLAT", null, BigDecimal("40.0000"), false),
            ),
        )
        mvc.perform(get("/api/registry/entrances/$entranceId/units"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].idealPartsSource").value("DERIVED"))
            .andExpect(jsonPath("$[1].idealPartsSource").value("DECLARED"))
    }

    @Test
    fun `PM-ORG-002 GET units sends each unit's ideal parts as the exact decimal string, never a number`() {
        whenever(registry.listUnits(entranceId)).thenReturn(
            listOf(
                PropertyUnit(UUID.randomUUID(), entranceId, "ап. 1", "FLAT", null, BigDecimal("3.333"), false),
                PropertyUnit(UUID.randomUUID(), entranceId, "ап. 2", "FLAT", null, BigDecimal("96.6670"), false),
            ),
        )
        val body = mvc.perform(get("/api/registry/entrances/$entranceId/units"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].idealParts").value("3.333"))
            .andExpect(jsonPath("$[1].idealParts").value("96.6670"))     // the stored scale kept, not stripped
            .andReturn().response.contentAsString
        assertThat(body).contains("\"idealParts\":\"3.333\"").doesNotContain("idealPartsPct")   // a JSON string on the wire, not 3.333 as a number
    }
}
