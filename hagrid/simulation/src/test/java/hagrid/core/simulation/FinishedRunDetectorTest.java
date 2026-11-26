package hagrid.core.simulation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("FinishedRunDetector")
class FinishedRunDetectorTest {

    @Test
    @DisplayName("run_metadata.json alone protects")
    void metadata(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("run_metadata.json"), "{}");
        assertThat(FinishedRunDetector.reason(dir, 250)).contains("run_metadata.json");
    }

    @Test
    @DisplayName("output_plans alone protects")
    void outputPlans(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("x.output_plans.xml.gz"), "x");
        assertThat(FinishedRunDetector.reason(dir, 250)).contains("output_plans");
    }

    @Test
    @DisplayName("ITERS/it.<maxIter> alone protects")
    void lastIteration(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("ITERS").resolve("it.250"));
        assertThat(FinishedRunDetector.reason(dir, 250)).contains("ITERS/it.250");
    }

    @Test
    @DisplayName("ITERS/it.3 with maxIter 250 is an aborted run and stays free")
    void abortedRunIsFree(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("ITERS").resolve("it.3"));
        assertThat(FinishedRunDetector.reason(dir, 250)).isEmpty();
    }

    @Test
    @DisplayName("legacy marker protects")
    void legacyMarker(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("LEGACY_FINISHED.marker"), "");
        assertThat(FinishedRunDetector.reason(dir, 250)).contains("legacy marker");
    }

    @Test
    @DisplayName("empty or missing folder is free")
    void emptyIsFree(@TempDir Path dir) {
        assertThat(FinishedRunDetector.reason(dir, 250)).isEmpty();
        assertThat(FinishedRunDetector.reason(dir.resolve("nope"), 250)).isEmpty();
    }

    @Test
    @DisplayName("requireFree throws with reason and path, unless overwrite is set")
    void requireFree(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("ITERS").resolve("it.250"));
        assertThatThrownBy(() -> FinishedRunDetector.requireFree(dir, 250, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Run output exists (ITERS/it.250): ");
        assertThatCode(() -> FinishedRunDetector.requireFree(dir, 250, true)).doesNotThrowAnyException();
    }
}
