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

/**
 * Pins how every accepted {@code concept=} value of a start string parses (code-hygiene wave H4,
 * handover point 6). Written green BEFORE the scenario-naming cleanup and kept unchanged by it:
 * the cleanup may rename Java identifiers, never the start-string vocabulary.
 *
 * <p>The concept spellings below are the ones found in {@code runs/} (.bat start strings), the
 * tests and the parser: lower case ({@code drt_modular}), upper case ({@code LMD_BASELINE}) and
 * mixed case ({@code drt_sharedUse}). Every enum constant is covered in lower and upper case.
 * Only plain JDK/enum calls and public config getters are used for the assertions, so the test
 * does not depend on any helper the cleanup introduces.</p>
 */
@DisplayName("Start strings: every accepted concept parses to the same scenario")
class ScenarioConceptStartStringTest {

    /** concept spelling, expected constant, expected study area after parsing. */
    static Stream<Arguments> concepts() {
        Stream.Builder<Arguments> b = Stream.builder();
        for (Scenario s : Scenario.values()) {
            boolean lausitz = s == Scenario.DRT_BASELINE || s == Scenario.DRT_SHAREDUSE
                    || s == Scenario.DRT_MODULAR || s == Scenario.LMD_BASELINE;
            StudyArea area = lausitz ? StudyArea.LAUSITZ_HOYERSWERDA : StudyArea.HANNOVER;
            b.add(Arguments.of(s.name(), s, area));
            b.add(Arguments.of(s.name().toLowerCase(), s, area));
        }
        // mixed case seen in a start string
        b.add(Arguments.of("drt_sharedUse", Scenario.DRT_SHAREDUSE, StudyArea.LAUSITZ_HOYERSWERDA));
        b.add(Arguments.of("Lmd_Baseline", Scenario.LMD_BASELINE, StudyArea.LAUSITZ_HOYERSWERDA));
        return b.build();
    }

    @ParameterizedTest(name = "concept={0}")
    @MethodSource("concepts")
    @DisplayName("parseScenario keeps the concept string, run id and scenario class")
    void parseScenarioPinsConcept(String concept, Scenario expected, StudyArea expectedArea) {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                "concept=" + concept + ",date=2025-05-13,tag=PIN,maxIter=3");

        assertThat(cfg.getConcept()).as("concept string is kept verbatim").isEqualTo(concept);
        assertThat(Scenario.valueOf(cfg.getConcept().toUpperCase())).isEqualTo(expected);
        assertThat(cfg.getStudyArea()).isEqualTo(expectedArea);
        assertThat(cfg.isDrtScenario()).isEqualTo(expected == Scenario.DRT_BASELINE
                || expected == Scenario.DRT_SHAREDUSE || expected == Scenario.DRT_MODULAR);
        assertThat(cfg.isLmdBaseline()).isEqualTo(expected == Scenario.LMD_BASELINE);
        assertThat(cfg.getRunId()).as("run id prefix = upper-case concept (run folder naming)")
                .startsWith(concept.toUpperCase() + "_13052025");
    }

    @ParameterizedTest(name = "concept={0}")
    @MethodSource("concepts")
    @DisplayName("HagridConfig.setConcept (Hannover pipeline) maps to the same constant")
    void hagridConfigSetConceptPinsScenario(String concept, Scenario expected, StudyArea ignored) {
        HagridConfig config = new HagridConfig();
        config.setConcept(concept);
        assertThat(config.getScenario()).isEqualTo(expected);
    }

    @Test
    @DisplayName("maxIter=0 is accepted for every LMD_BASELINE spelling")
    void lmdRoutingOnlyShortcut() {
        for (String concept : new String[]{"LMD_BASELINE", "lmd_baseline"}) {
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                    "concept=" + concept + ",date=2025-05-13,maxIter=0");
            assertThat(cfg.getMaxIterations()).isZero();
        }
    }

    @Test
    @DisplayName("an unknown concept still parses as a non-Lausitz concept, with a warning")
    void unknownConceptStaysAcceptedWithWarning() {
        try (LogCapture log = LogCapture.of(SimulationRunnerUtils.class)) {
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                    "concept=no_such_concept,date=2025-05-13,maxIter=3");
            assertThat(cfg.getStudyArea()).isEqualTo(StudyArea.HANNOVER);
            assertThat(cfg.isDrtScenario()).isFalse();
            assertThat(cfg.isLmdBaseline()).isFalse();
            assertThat(log.warnings()).anyMatch(m -> m.contains("Unknown concept 'no_such_concept'"));
        }
    }
}
