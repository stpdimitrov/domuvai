package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.maintenance.ProgrammeStage.APPLICATION
import zues.app.maintenance.ProgrammeStage.AUDIT
import zues.app.maintenance.ProgrammeStage.MONITORING
import zues.app.maintenance.ProgrammeStage.WORKS

class EnergyProgrammeTest {

    @Test
    fun `PM-MNT-012 a programme tracks application, audit, works and monitoring, only in that order`() {
        assertThat(ProgrammeStage.entries).containsExactly(APPLICATION, AUDIT, WORKS, MONITORING)
        assertThat(ProgrammeStage.entries.map(::nextProgrammeStage)).containsExactly(AUDIT, WORKS, MONITORING, null)
    }
}
