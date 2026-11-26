package hagrid.lausitz.drt;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.util.StudyArea;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for {@link PrepareLausitzDrtInputs}.
 *
 * <p>The heavy preprocessor ({@link LausitzDrtPreprocessor}) is NOT invoked here
 * because no staged DRT input data is available in the unit-test environment.
 * The test covers the rejection path: a non-DRT config passed to
 * {@link PrepareLausitzDrtInputs#process(List)} must be rejected immediately
 * with a clear {@link IllegalArgumentException} before any preprocessor call.
 */
@DisplayName("PrepareLausitzDrtInputs")
class PrepareLausitzDrtInputsTest {

    /** Builds a minimal HANNOVER/BASECASE config (non-DRT) for the rejection-path test. */
    private static HAGRIDSimulationConfig nonDrtConfig() {
        return new HAGRIDSimulationConfig(
                "basecase",
                LocalDate.of(2025, 5, 13),
                1,   // maxIterations (min valid value)
                1,   // jspritIterations
                false, 0.0, 1.0, "",
                StudyArea.HANNOVER, 50);
    }

    @Test
    @DisplayName("runsPreprocessorForDrtScenarioOnly — rejects non-DRT config with clear message")
    void runsPreprocessorForDrtScenarioOnly() {
        HAGRIDSimulationConfig nonDrt = nonDrtConfig();

        assertThatThrownBy(() -> PrepareLausitzDrtInputs.process(List.of(nonDrt)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("PrepareLausitzDrtInputs only handles DRT scenarios:")
                .hasMessageContaining(nonDrt.getRunId());
    }

    @Test
    @DisplayName("process refuses a DRT run whose output folder holds a finished run, before any preprocessing")
    void processRefusesFinishedRunOutput(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig drt = new HAGRIDSimulationConfig(
                    "DRT_BASELINE", LocalDate.of(2025, 5, 13), 5, 1,
                    false, 0.0, 0.0, "", StudyArea.LAUSITZ_HOYERSWERDA, 20, false);
            // finished run WITHOUT run_metadata.json: only the last iteration folder
            Files.createDirectories(drt.getOutputDirectory().resolve("ITERS").resolve("it.5"));

            assertThatThrownBy(() -> PrepareLausitzDrtInputs.process(List.of(drt)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Run output exists (ITERS/it.5): ");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }
}
