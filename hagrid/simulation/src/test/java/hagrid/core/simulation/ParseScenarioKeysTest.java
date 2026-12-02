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
            "concept=basecase,date=2025-05-13,tag=keystest,seed=1337";

    @Test
    @DisplayName("a misspelt key aborts instead of running the default")
    void unknownKeyIsRejected() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(SPEC + ",jspritIetr=100"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("jspritIetr")
                .hasMessageContaining("jspritIter");   // the allowed keys are listed
    }

    @Test
    @DisplayName("a key in the wrong case names the right spelling")
    void wrongCaseNamesTheKnownKey() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(SPEC + ",ZoneCaching=true"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("did you mean 'zoneCaching'");
    }

    @Test
    @DisplayName("a key set twice aborts instead of keeping the last value")
    void duplicateKeyIsRejected() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(SPEC + ",seed=1338"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("seed")
                .hasMessageContaining("1337")
                .hasMessageContaining("1338");
    }

    @Test
    @DisplayName("writeDashboard is read elsewhere but is a known key")
    void writeDashboardIsAKnownKey() {
        String spec = SPEC + ",writeDashboard=true";
        assertThatCode(() -> SimulationRunnerUtils.parseScenario(spec)).doesNotThrowAnyException();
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
        assertThat(usage).contains(SimulationRunnerUtils.LAUSITZ_REPO_URL);
        assertThat(usage).contains("TUBS-IVS/LUPIN").contains("lausitz-split")
                .contains("(private repository; last state here: tag lausitz-split)");
    }
}
