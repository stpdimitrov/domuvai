package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.policy.Asking
import java.util.UUID

/** REG-15 against real PostgreSQL: the catalogue of common parts, seeded, entered and corrected append-only. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class CommonPartsIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var parts: CommonParts

    private val nobody = Asking(null, null)

    private fun entrance(): UUID {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Шипка 1')", it) }
        return UUID.randomUUID().also {
            jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium)
        }
    }

    @Test
    fun `PM-ORG-008 the catalogue is seeded once per building type, entered by nature or agreement with a cost centre, and corrected append-only`() {
        val a = entrance()
        val seeded = parts.seed(a, SeedCommonParts("WITH_LIFT"), nobody)
        assertThat(seeded.map { it.name }).containsExactlyInAnyOrder("покрив", "фасада", "стълбище", "асансьорна шахта")
        assertThat(seeded).allMatch { it.nature == CommonPartNature.BY_NATURE && it.seeded }
        assertThatThrownBy { parts.seed(a, SeedCommonParts("WITHOUT_LIFT"), nobody) }.isInstanceOf(CatalogueSeeded::class.java)

        val garden = parts.add(a, RecordCommonPart("градина", "BY_AGREEMENT", "поддръжка"), nobody)
        assertThat(garden.nature).isEqualTo(CommonPartNature.BY_AGREEMENT)
        assertThat(garden.costCentre).isEqualTo("поддръжка")
        assertThatThrownBy { parts.add(a, RecordCommonPart("Покрив", "BY_NATURE"), nobody) }.isInstanceOf(IllegalArgumentException::class.java)

        val roof = seeded.single { it.name == "покрив" }
        val corrected = parts.correct(a, roof.partId, RecordCommonPart("покрив", "BY_NATURE", "ремонт"), nobody)
        assertThat(corrected.corrects).isEqualTo(roof.entryId)
        val shaft = seeded.single { it.name == "асансьорна шахта" }
        parts.correct(a, shaft.partId, RecordCommonPart(withdrawn = true), nobody)

        val now = parts.catalogue(a, nobody)
        assertThat(now.map { it.name }).containsExactly("градина", "покрив", "стълбище", "фасада")
        assertThat(now.single { it.name == "покрив" }.costCentre).isEqualTo("ремонт")
        assertThat(parts.history(a, nobody)).hasSize(7)

        // the entries are never changed, deleted or emptied
        jdbc.update("UPDATE registry.common_part_entry SET name = 'x' WHERE entrance_id = ?", a)
        jdbc.update("DELETE FROM registry.common_part_entry WHERE entrance_id = ?", a)
        assertThat(parts.catalogue(a, nobody).map { it.name }).containsExactly("градина", "покрив", "стълбище", "фасада")
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.common_part_entry") }.hasMessageContaining("not emptied")
    }

    @Test
    fun `PM-ORG-008 a part of another entrance is not corrected through this one`() {
        val a = entrance()
        val b = entrance()
        val roofOfB = parts.seed(b, SeedCommonParts("WITHOUT_LIFT"), nobody).single { it.name == "покрив" }
        assertThatThrownBy { parts.correct(a, roofOfB.partId, RecordCommonPart("покрив", "BY_NATURE"), nobody) }
            .isInstanceOf(NoSuchElementException::class.java)
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO registry.common_part_entry (id, entrance_id, part_id, name, nature, corrects, entered_at) VALUES (gen_random_uuid(), ?, ?, 'покрив', 'BY_NATURE', ?, now())",
                a, roofOfB.partId, roofOfB.entryId,
            )
        }.hasMessageContaining("common_part_entry_part_in_entrance")
    }
}
