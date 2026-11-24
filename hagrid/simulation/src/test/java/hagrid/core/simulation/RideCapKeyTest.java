package hagrid.core.simulation;

import hagrid.lausitz.drt.DrtConfigComposer;
import hagrid.lausitz.drt.DrtInputsFingerprint;
import hagrid.lausitz.drt.RideCapModule;
import hagrid.lausitz.simulation.RunMetadataWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.AbstractModule;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runner key {@code drtEnforceRideCap} (task DC): parser, runner glue, run metadata and the DRT inputs fingerprint. The
 * QSim behaviour per concept is {@code RideCapEndToEndTest}, the check itself {@code RideCapVehicleEntryTest}.
 */
@DisplayName("drtEnforceRideCap: parser, runner glue, metadata, fingerprint (task DC)")
class RideCapKeyTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3,tag=rc";

    @Test
    @DisplayName("parser: default false; true on drt_baseline, drt_sharedUse and drt_modular; bad value fails")
    void parses() {
        assertThat(SimulationRunnerUtils.parseScenario(BASE).isDrtEnforceRideCap()).isFalse();
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",drtEnforceRideCap=false").isDrtEnforceRideCap())
                .isFalse();
        for (String concept : List.of("drt_baseline", "drt_sharedUse", "drt_modular")) {
            HAGRIDSimulationConfig c = SimulationRunnerUtils.parseScenario("concept=" + concept
                    + ",date=2025-05-13,maxIter=3,tag=rc,drtEnforceRideCap=true");
            assertThat(c.isDrtEnforceRideCap()).as(concept).isTrue();
        }
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtEnforceRideCap=maybe"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("drtEnforceRideCap");
        assertThat(SimulationRunnerUtils.KNOWN_KEYS).contains("drtEnforceRideCap");
        assertThat(SimulationRunnerUtils.usageText()).contains("drtEnforceRideCap");
    }

    @ParameterizedTest
    @ValueSource(strings = {"lmd_baseline", "basecase"})
    @DisplayName("parser: true is rejected on non-DRT concepts (false stays accepted)")
    void rejectedOutsideDrt(String concept) {
        String spec = "concept=" + concept + ",date=2025-05-13,maxIter=3";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(spec + ",drtEnforceRideCap=true"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("drtEnforceRideCap").hasMessageContaining("drt_baseline");
        assertThat(SimulationRunnerUtils.parseScenario(spec + ",drtEnforceRideCap=false").isDrtEnforceRideCap())
                .isFalse();
    }

    @Test
    @DisplayName("parser: rejected with drtOff (a DRT-only key)")
    void rejectedWithDrtOff() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtOff=true,drtEnforceRideCap=true"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("drtEnforceRideCap")
                .hasMessageContaining("drtOff");
    }

    @Test
    @DisplayName("runner glue: on adds one RideCapModule in the base and the 1c arm, off adds none")
    void switchModules() {
        for (boolean sharedUse : new boolean[]{false, true}) {
            Config config = ConfigUtils.createConfig();
            DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 1);
            List<AbstractModule> on = new ArrayList<>();
            SimulationRunnerUtils.installPassengerSwitchModules(config, on::add,
                    SimulationRunnerUtils.parseScenario(BASE + ",drtEnforceRideCap=true"), sharedUse);
            assertThat(on).as("sharedUse=" + sharedUse).filteredOn(m -> m instanceof RideCapModule).hasSize(1);
            List<AbstractModule> off = new ArrayList<>();
            SimulationRunnerUtils.installPassengerSwitchModules(config, off::add,
                    SimulationRunnerUtils.parseScenario(BASE), sharedUse);
            assertThat(off).as("sharedUse=" + sharedUse).noneMatch(m -> m instanceof RideCapModule);
        }
    }

    @Test
    @DisplayName("run_metadata.json: drt_enforce_ride_cap true/false on a DRT run, null on LMD and drtOff")
    void metadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(BASE),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"drt_enforce_ride_cap\"\\s*:\\s*false");
        String on = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                BASE + ",drtEnforceRideCap=true"), Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"drt_enforce_ride_cap\"\\s*:\\s*true");
        String lmd = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                "concept=lmd_baseline,date=2025-05-13,maxIter=3"), Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"drt_enforce_ride_cap\"\\s*:\\s*null");
        String drtOff = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                BASE + ",drtOff=true"), Files.createDirectories(dir.resolve("drtoff")), null));
        assertThat(drtOff).containsPattern("\"drt_enforce_ride_cap\"\\s*:\\s*null");
    }

    @Test
    @DisplayName("DRT inputs fingerprint: the run-time key changes no prepared artifact, so on and off share one")
    void fingerprintUnchanged(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE + ",fleetSize=120");
            HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(
                    BASE + ",fleetSize=120,drtEnforceRideCap=true");
            Path fp = Path.of(off.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());
            DrtInputsFingerprint.write(off, fp);
            String written = Files.readString(fp);
            assertThat(written).doesNotContainIgnoringCase("ridecap").doesNotContainIgnoringCase("ride_cap");
            assertThat(DrtInputsFingerprint.mismatches(on, fp)).isEmpty();
            DrtInputsFingerprint.write(on, fp);
            assertThat(Files.readString(fp)).isEqualTo(written);
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }
}
