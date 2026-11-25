package hagrid.hannover;

import hagrid.core.HagridPaths;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for {@link HannoverPaths}: run-folder creation and the shared/ input copy. Moved here
 * from {@code HagridPathsTest} with the split of {@code HagridPaths} (code-hygiene wave, point 4);
 * the resolved paths themselves are pinned in {@code hagrid.core.PathPinningTest}.
 */
@DisplayName("HannoverPaths")
class HannoverPathsTest {

    private static final String RUN_ID = "BASECASE_13052025";

    // =========================================================================
    // DIRECTORY CREATION
    // =========================================================================

    @Nested
    @DisplayName("Directory Creation")
    class DirectoryCreation {

        @Test
        @DisplayName("createOutputDirectories creates all subdirectories")
        void createsAllSubdirs(@TempDir Path tempDir) throws IOException {
            HagridPaths tempPaths = new HagridPaths(tempDir);
            tempPaths.initializeRun(RUN_ID);
            HannoverPaths hannover = new HannoverPaths(tempPaths);
            hannover.createOutputDirectories();

            assertThat(Files.isDirectory(tempPaths.carrierDir())).isTrue();
            assertThat(Files.isDirectory(tempPaths.vehicleOutputDir())).isTrue();
            assertThat(Files.isDirectory(tempPaths.networkOutputDir())).isTrue();
            assertThat(Files.isDirectory(tempPaths.routingDir())).isTrue();
            assertThat(Files.isDirectory(hannover.clusteringDir())).isTrue();
            assertThat(Files.isDirectory(tempPaths.summaryDir())).isTrue();
            assertThat(Files.isDirectory(tempPaths.cacheDir())).isTrue();
            assertThat(Files.isDirectory(tempPaths.logDir())).isTrue();
        }

        @Test
        @DisplayName("createOutputDirectories is idempotent")
        void idempotent(@TempDir Path tempDir) throws IOException {
            HagridPaths tempPaths = new HagridPaths(tempDir);
            tempPaths.initializeRun(RUN_ID);
            HannoverPaths hannover = new HannoverPaths(tempPaths);

            assertThatCode(() -> {
                hannover.createOutputDirectories();
                hannover.createOutputDirectories();  // Second call should not fail
            }).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("createOutputDirectories throws before initializeRun")
        void throwsBeforeInit() {
            assertThatThrownBy(() -> new HannoverPaths(new HagridPaths()).createOutputDirectories())
                .isInstanceOf(IllegalStateException.class);
        }
    }

    @Nested
    @DisplayName("copyIfMissing (shared/ inputs)")
    class CopyIfMissing {

        @Test
        @DisplayName("copies the source when the destination is missing")
        void copiesWhenMissing(@TempDir Path tmp) throws IOException {
            Path src = Files.writeString(tmp.resolve("src.xml"), "new");
            Path dst = tmp.resolve("dst.xml");
            HannoverPaths.copyIfMissing(src, dst, "sim-config.xml");
            assertThat(dst).hasContent("new");
        }

        @Test
        @DisplayName("a destination that differs from its source is KEPT (no refresh), but warned about")
        void staleDestinationIsKeptAndWarned(@TempDir Path tmp) throws IOException {
            Path src = Files.writeString(tmp.resolve("src.xml"), "new");
            Path dst = Files.writeString(tmp.resolve("dst.xml"), "old");
            try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(HannoverPaths.class)) {
                HannoverPaths.copyIfMissing(src, dst, "sim-config.xml");
                assertThat(log.warnings()).singleElement().satisfies(m ->
                        assertThat(m).contains("sim-config.xml").containsIgnoringCase("differs"));
            }
            // refreshing would change which input a run reads -- deliberately not done here
            assertThat(dst).hasContent("old");
        }

        @Test
        @DisplayName("an identical destination is skipped silently")
        void identicalDestinationIsQuiet(@TempDir Path tmp) throws IOException {
            Path src = Files.writeString(tmp.resolve("src.xml"), "same");
            Path dst = Files.writeString(tmp.resolve("dst.xml"), "same");
            try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(HannoverPaths.class)) {
                HannoverPaths.copyIfMissing(src, dst, "sim-config.xml");
                assertThat(log.warnings()).isEmpty();
            }
        }
    }
}
