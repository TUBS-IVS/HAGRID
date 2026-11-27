package hagrid.core.simulation;

import hagrid.lausitz.simulation.RunMetadataWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runner keys {@code tourFoldCeilingS} / {@code tourFoldBudgetS} (user decision 2026-11-26: tour folding
 * is part of the v2 base configuration of 1d): parser and run metadata. The folding itself is
 * {@code hagrid.lausitz.freight.TourFoldingTest}.
 */
@DisplayName("tourFoldCeilingS / tourFoldBudgetS: parser and metadata")
class TourFoldKeyTest {

    private static final String BASE = "concept=drt_modular,date=2025-05-13,maxIter=3,tag=tf,maxTourDuration=10800";

    @Test
    @DisplayName("parser: off by default; ceiling and budget are read on drt_modular")
    void parses() {
        HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE);
        assertThat(off.getTourFoldCeilingSeconds()).as("default: no folding").isZero();
        assertThat(off.getTourFoldBudgetSeconds()).isEqualTo(3600);
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",tourFoldCeilingS=0").getTourFoldCeilingSeconds())
                .isZero();

        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",tourFoldCeilingS=14400");
        assertThat(on.getTourFoldCeilingSeconds()).isEqualTo(14400);
        assertThat(on.getTourFoldBudgetSeconds()).as("default budget: one hour per saved tour").isEqualTo(3600);

        HAGRIDSimulationConfig both = SimulationRunnerUtils.parseScenario(
                BASE + ",tourFoldCeilingS=12600,tourFoldBudgetS=7200");
        assertThat(both.getTourFoldCeilingSeconds()).isEqualTo(12600);
        assertThat(both.getTourFoldBudgetSeconds()).isEqualTo(7200);

        assertThat(SimulationRunnerUtils.KNOWN_KEYS).contains("tourFoldCeilingS", "tourFoldBudgetS");
        assertThat(SimulationRunnerUtils.usageText()).contains("tourFoldCeilingS", "tourFoldBudgetS");
    }

    @Test
    @DisplayName("parser: bad values fail")
    void badValues() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",tourFoldCeilingS=4h"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tourFoldCeilingS");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",tourFoldCeilingS=-1"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tourFoldCeilingS");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                BASE + ",tourFoldCeilingS=14400,tourFoldBudgetS=0"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("tourFoldBudgetS");
    }

    @Test
    @DisplayName("parser: the ceiling has to be above the tour duration target")
    void ceilingAboveTarget() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",tourFoldCeilingS=10800"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tourFoldCeilingS").hasMessageContaining("maxTourDuration");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",tourFoldCeilingS=9000"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxTourDuration");
        // against the default target as well (12600 s)
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=drt_modular,date=2025-05-13,maxIter=3,tourFoldCeilingS=12600"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxTourDuration");
    }

    @Test
    @DisplayName("the run hands target, ceiling and budget to the tour planning as parsed")
    void runHandsTheKeysToTheTourPlanning() {
        // different values for target, ceiling and budget: a swap anywhere on the way would show
        hagrid.lausitz.freight.LmdPreprocessInputs in = SimulationRunnerUtils.modularInputs(
                SimulationRunnerUtils.parseScenario(BASE + ",tourFoldCeilingS=14400,tourFoldBudgetS=1800"), null);
        assertThat(in.maxTourDurationSeconds()).isEqualTo(10800);
        assertThat(in.tourFoldCeilingSeconds()).isEqualTo(14400);
        assertThat(in.tourFoldBudgetSeconds()).isEqualTo(1800);

        hagrid.lausitz.freight.LmdPreprocessInputs off =
                SimulationRunnerUtils.modularInputs(SimulationRunnerUtils.parseScenario(BASE), null);
        assertThat(off.maxTourDurationSeconds()).isEqualTo(10800);
        assertThat(off.tourFoldCeilingSeconds()).as("no key = no folding").isNull();
        assertThat(off.tourFoldBudgetSeconds()).isNull();
    }

    @Test
    @DisplayName("parser: a budget without a ceiling is rejected (it would be recorded without effect)")
    void budgetNeedsCeiling() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",tourFoldBudgetS=7200"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tourFoldBudgetS").hasMessageContaining("tourFoldCeilingS");
    }

    @ParameterizedTest
    @ValueSource(strings = {"drt_baseline", "drt_sharedUse", "lmd_baseline", "basecase"})
    @DisplayName("parser: folding is rejected outside drt_modular (ceiling 0 stays accepted)")
    void rejectedOutsideModular(String concept) {
        String spec = "concept=" + concept + ",date=2025-05-13,maxIter=3,tag=tf";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(spec + ",tourFoldCeilingS=14400"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tourFoldCeilingS").hasMessageContaining("drt_modular");
        assertThat(SimulationRunnerUtils.parseScenario(spec + ",tourFoldCeilingS=0").getTourFoldCeilingSeconds())
                .isZero();
    }

    @Test
    @DisplayName("run_metadata.json: ceiling and budget when folding, 0 and null when not")
    void metadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(BASE),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"tour_fold_ceiling_s\"\\s*:\\s*0\\b");
        assertThat(off).containsPattern("\"tour_fold_budget_s\"\\s*:\\s*null");
        String on = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                BASE + ",tourFoldCeilingS=14400,tourFoldBudgetS=5400"), Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"tour_fold_ceiling_s\"\\s*:\\s*14400\\b");
        assertThat(on).containsPattern("\"tour_fold_budget_s\"\\s*:\\s*5400\\b");
    }
}
