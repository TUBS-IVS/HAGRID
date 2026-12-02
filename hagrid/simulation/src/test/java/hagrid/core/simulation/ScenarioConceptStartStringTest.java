package hagrid.core.simulation;

import hagrid.core.HagridConfig;
import hagrid.core.HagridConfig.Scenario;
import hagrid.core.util.LogCapture;
import hagrid.core.util.StudyArea;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Pins how every accepted {@code concept=} value of a start string parses (code-hygiene wave H4,
 * handover point 6). Written green BEFORE the scenario-naming cleanup and kept unchanged by it:
 * the cleanup may rename Java identifiers, never the start-string vocabulary.
 *
 * <p>Every enum constant is covered in lower and upper case, plus one mixed-case spelling. Only
 * plain JDK/enum calls and public config getters are used for the assertions, so the test does not
 * depend on any helper the cleanup introduces. The Lausitz concepts left with their study; see
 * {@code MovedConceptGuardTest}.</p>
 */
@DisplayName("Start strings: every accepted concept parses to the same scenario")
class ScenarioConceptStartStringTest {

    /** concept spelling, expected constant. */
    static Stream<Arguments> concepts() {
        Stream.Builder<Arguments> b = Stream.builder();
        for (Scenario s : Scenario.values()) {
            b.add(Arguments.of(s.name(), s));
            b.add(Arguments.of(s.name().toLowerCase(), s));
        }
        // mixed case
        b.add(Arguments.of("White_Label", Scenario.WHITE_LABEL));
        return b.build();
    }

    @ParameterizedTest(name = "concept={0}")
    @MethodSource("concepts")
    @DisplayName("parseScenario keeps the concept string, run id and scenario class")
    void parseScenarioPinsConcept(String concept, Scenario expected) {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                "concept=" + concept + ",date=2025-05-13,tag=PIN,maxIter=3");

        assertThat(cfg.getConcept()).as("concept string is kept verbatim").isEqualTo(concept);
        assertThat(Scenario.valueOf(cfg.getConcept().toUpperCase())).isEqualTo(expected);
        assertThat(cfg.getStudyArea()).isEqualTo(StudyArea.HANNOVER);
        assertThat(cfg.getRunId()).as("run id prefix = upper-case concept (run folder naming)")
                .startsWith(concept.toUpperCase() + "_13052025");
    }

    @ParameterizedTest(name = "concept={0}")
    @MethodSource("concepts")
    @DisplayName("HagridConfig.setConcept (Hannover pipeline) maps to the same constant")
    void hagridConfigSetConceptPinsScenario(String concept, Scenario expected) {
        HagridConfig config = new HagridConfig();
        config.setConcept(concept);
        assertThat(config.getScenario()).isEqualTo(expected);
    }

    @Test
    @DisplayName("maxIter=0 (the routing-only shortcut of the moved LMD baseline) is refused")
    void maxIterZeroIsRefused() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario("concept=basecase,date=2025-05-13,maxIter=0"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxIter > 0");
    }

    @Test
    @DisplayName("an unknown concept still parses, with a warning")
    void unknownConceptStaysAcceptedWithWarning() {
        try (LogCapture log = LogCapture.of(SimulationRunnerUtils.class)) {
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                    "concept=no_such_concept,date=2025-05-13,maxIter=3");
            assertThat(cfg.getStudyArea()).isEqualTo(StudyArea.HANNOVER);
            assertThat(log.warnings()).anyMatch(m -> m.contains("Unknown concept 'no_such_concept'"));
        }
    }
}
