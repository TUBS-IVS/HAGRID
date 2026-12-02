package hagrid.core.simulation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The legacy Java dashboard ({@code writeDashboard=true}) reads {@code <runId>.output_carriers.xml.gz}.
 * Until the Lausitz study moved to its own repository, {@code generateDashboard} skipped the carrier-less
 * DRT concepts; that special case went with them. What must survive is that a Hannover concept is never
 * skipped: the Hannover sweep reads its SUMMARY blob from exactly this dashboard.
 *
 * <p>Hermetic: the run directory does not exist, so the call fails on the missing-file check before any
 * MATSim file is read.</p>
 */
@DisplayName("generateDashboard: a Hannover concept reaches the dashboard")
class GenerateDashboardGuardTest {

    @Test
    @DisplayName("a carrier scenario still fails loudly on missing outputs instead of being skipped")
    void carrierScenarioStillThrows() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                "concept=basecase,date=2025-05-13,tag=dashguard");
        assertThatThrownBy(() -> SimulationRunnerUtils.generateDashboard(cfg))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Missing output files");
    }
}
