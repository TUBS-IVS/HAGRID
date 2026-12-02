package hagrid.core.simulation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The Lausitz study moved to its own repository. A start string that names one of its concepts is
 * refused when it is parsed, before any key is checked, with a pointer to that repository - so an
 * old Lausitz launch line fails with "moved", not with "unknown key fleetSize". A Hannover start
 * string parses as before, and a Lausitz-only key on it is an unknown key like any other.
 */
@DisplayName("moved Lausitz concepts are refused at parse")
class MovedConceptGuardTest {

    @ParameterizedTest
    @ValueSource(strings = {"drt_baseline", "DRT_SHAREDUSE", "drt_modular", "lmd_baseline"})
    void lausitzConceptIsRefusedAtParse(String concept) {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario("concept=" + concept + ",date=2025-05-13"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(concept.toUpperCase())
                .hasMessageContaining(SimulationRunnerUtils.LAUSITZ_REPO_URL)
                .hasMessageContaining("lausitz-split");
    }

    @Test
    void basecaseStillParses() {
        assertThatCode(() -> SimulationRunnerUtils.parseScenario("concept=basecase,date=2025-05-13"))
                .doesNotThrowAnyException();
    }

    @Test
    void fullOldLausitzSpecWithConceptLastIsRefusedAsMoved() {
        // a real v2 launch line minus machine paths, concept deliberately at the end
        String spec = "date=2025-05-13,fleetSize=120,maxIter=3,jspritIter=100,chiThreshold=600,seed=1337,"
                + "drtThreads=12,ptBus=true,drtFare=A,concept=drt_baseline";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(spec))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DRT_BASELINE")
                .hasMessageContaining(SimulationRunnerUtils.LAUSITZ_REPO_URL)
                .hasMessageNotContaining("Known keys");
    }

    @Test
    void lausitzSpecWithBothMultiValueListsAndConceptLastIsRefusedAsMoved() {
        String spec = "date=2025-05-13,openDepots=hoy_sued,lauta,freightWindows=07:00-13:00,16:45-18:30,"
                + "concept=drt_modular";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(spec))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DRT_MODULAR")
                .hasMessageContaining(SimulationRunnerUtils.LAUSITZ_REPO_URL);
    }

    @Test
    void unknownKeyOnAHannoverSpecStillFailsAsUnknownKey() {   // green only after Step 4 removes fleetSize
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario("concept=basecase,date=2025-05-13,fleetSize=120"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fleetSize");
    }
}
