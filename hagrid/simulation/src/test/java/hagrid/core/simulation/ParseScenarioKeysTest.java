package hagrid.core.simulation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Review 2026-10-02 #11: parseScenario put every token into a map and then read the keys it
 * knew. A misspelt key was therefore never read and the run took the default - 16 h on the wrong
 * value, logged but not stopped - and a key set twice silently kept its LAST value. One whole
 * comparison rested on a .bat whose BASE variable already carried fleetSize (RunMetadataWriter
 * comment). Both now fail at parse time, in seconds.
 */
@DisplayName("parseScenario: unknown and duplicate keys")
class ParseScenarioKeysTest {

    private static final String SPEC =
            "concept=drt_modular,date=2025-05-13,tag=keystest,fleetSize=130";

    @Test
    @DisplayName("a misspelt key aborts instead of running the default")
    void unknownKeyIsRejected() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(SPEC + ",budgetMdoe=selfref"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("budgetMdoe")
                .hasMessageContaining("budgetMode");   // the allowed keys are listed
    }

    @Test
    @DisplayName("a key in the wrong case names the right spelling")
    void wrongCaseNamesTheKnownKey() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(SPEC + ",IdleThreshold=0.15"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("did you mean 'idleThreshold'");
    }

    @Test
    @DisplayName("a key set twice aborts instead of keeping the last value")
    void duplicateKeyIsRejected() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(SPEC + ",fleetSize=120"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fleetSize")
                .hasMessageContaining("130")
                .hasMessageContaining("120");
    }

    @Test
    @DisplayName("writeDashboard is read elsewhere but is a known key; multi-value keys still continue")
    void writeDashboardAndMultiValueKeysStillParse() {
        String spec = SPEC + ",writeDashboard=true,openDepots=hoy_sued,lauta,"
                + "freightWindows=07:00-13:00,16:45-18:30";
        assertThatCode(() -> SimulationRunnerUtils.parseScenario(spec)).doesNotThrowAnyException();
        assertThat(SimulationRunnerUtils.parseScenario(spec).getOpenDepots())
                .containsExactly("hoy_sued", "lauta");
        assertThat(SimulationRunnerUtils.extractDashboardFlags(new String[]{spec})).containsExactly(true);
    }

    @Test
    @DisplayName("the help text names every known key")
    void usageTextNamesEveryKnownKey() {
        String usage = SimulationRunnerUtils.usageText();
        for (String key : SimulationRunnerUtils.KNOWN_KEYS) {
            // as a key at the start of its help line, not merely as a substring of another key's text
            assertThat(usage)
                    .as("key '%s' is accepted by parseScenario but missing from printUsage", key)
                    .containsPattern("(?m)^\\s+" + java.util.regex.Pattern.quote(key) + "\\s");
        }
        assertThat(usage).contains("PrepareLausitzDrtInputs");
    }

    @Test
    @DisplayName("a Lausitz concept without maxIter is parsed with the default 150, and that is warned")
    void lausitzWithoutMaxIterWarns() {
        try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(SimulationRunnerUtils.class)) {
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(SPEC);
            assertThat(cfg.getMaxIterations()).as("the default itself is unchanged").isEqualTo(150);
            assertThat(log.warnings()).filteredOn(m -> m.contains("maxIter")).singleElement()
                    .satisfies(m -> assertThat(m).contains("drt_modular").contains("150").contains("250"));
        }
    }

    @Test
    @DisplayName("no maxIter warning when maxIter is set, nor for a non-Lausitz concept")
    void maxIterWarningIsSpecific() {
        try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(SimulationRunnerUtils.class)) {
            SimulationRunnerUtils.parseScenario(SPEC + ",maxIter=250");
            SimulationRunnerUtils.parseScenario(SPEC + ",maxIter=150");
            SimulationRunnerUtils.parseScenario("concept=basecase,date=2025-05-13");
            assertThat(log.warnings()).noneMatch(m -> m.contains("maxIter"));
        }
    }
}
