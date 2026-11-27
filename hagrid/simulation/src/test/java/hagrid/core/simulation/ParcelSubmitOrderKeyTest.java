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
 * Runner key {@code parcelSubmitOrder} (user decision 2026-11-27): parser and run metadata. The submit times are
 * {@code ParcelAgentGeneratorTest}, the preprocessing and the inputs fingerprint {@code SharedUsePreprocessorTest}.
 */
@DisplayName("parcelSubmitOrder: parser, metadata")
class ParcelSubmitOrderKeyTest {

    private static final String BASE = "concept=drt_sharedUse,date=2025-05-13,maxIter=3,tag=po";

    @Test
    @DisplayName("parser: default random; sweep on drt_sharedUse; canonical spelling; bad value fails")
    void parses() {
        assertThat(SimulationRunnerUtils.parseScenario(BASE).getParcelSubmitOrder()).isEqualTo("random");
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",parcelSubmitOrder=random").getParcelSubmitOrder())
                .isEqualTo("random");
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",parcelSubmitOrder=sweep").getParcelSubmitOrder())
                .isEqualTo("sweep");
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",parcelSubmitOrder=SWEEP").getParcelSubmitOrder())
                .isEqualTo("sweep");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",parcelSubmitOrder=sorted"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("parcelSubmitOrder");
        assertThat(SimulationRunnerUtils.KNOWN_KEYS).contains("parcelSubmitOrder");
        assertThat(SimulationRunnerUtils.usageText()).contains("parcelSubmitOrder");
    }

    @ParameterizedTest
    @ValueSource(strings = {"drt_baseline", "drt_modular", "lmd_baseline", "basecase"})
    @DisplayName("parser: sweep is rejected where no parcel agents exist (random stays accepted)")
    void rejectedWithoutParcelAgents(String concept) {
        String spec = "concept=" + concept + ",date=2025-05-13,maxIter=3";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(spec + ",parcelSubmitOrder=sweep"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("parcelSubmitOrder").hasMessageContaining("drt_sharedUse");
        assertThat(SimulationRunnerUtils.parseScenario(spec + ",parcelSubmitOrder=random").getParcelSubmitOrder())
                .isEqualTo("random");
    }

    @Test
    @DisplayName("parser: sweep is rejected on drt_sharedUse with noParcels=true")
    void rejectedWithNoParcels() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",noParcels=true,parcelSubmitOrder=sweep"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("parcelSubmitOrder")
                .hasMessageContaining("noParcels");
    }

    @Test
    @DisplayName("programmatic config: the constructors below the fullest one keep random")
    void constructorGuards() {
        HAGRIDSimulationConfig ok = SimulationRunnerUtils.parseScenario(BASE + ",parcelSubmitOrder=sweep");
        assertThat(ok.getParcelSubmitOrder()).isEqualTo("sweep");
        // the forms below the fullest one keep the state before the key
        assertThat(new HAGRIDSimulationConfig("drt_sharedUse", java.time.LocalDate.of(2025, 5, 13), 3, 1,
                false, 0.0, 0.0, "po")
                .getParcelSubmitOrder()).isEqualTo("random");
    }

    @Test
    @DisplayName("run_metadata.json: parcel_submit_order carries the key, random elsewhere")
    void metadata(@TempDir Path dir) throws Exception {
        String random = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(BASE),
                Files.createDirectories(dir.resolve("random")), null));
        assertThat(random).containsPattern("\"parcel_submit_order\"\\s*:\\s*\"random\"");
        String sweep = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                BASE + ",parcelSubmitOrder=sweep"), Files.createDirectories(dir.resolve("sweep")), null));
        assertThat(sweep).containsPattern("\"parcel_submit_order\"\\s*:\\s*\"sweep\"");
        String lmd = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                "concept=lmd_baseline,date=2025-05-13,maxIter=3"), Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"parcel_submit_order\"\\s*:\\s*\"random\"");
    }
}
