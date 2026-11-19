package hagrid.core.simulation;

import hagrid.lausitz.modular.ModularDispatchMode;
import hagrid.lausitz.modular.ModularPlanStats;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runner key {@code modularDispatch} (spec 2026-11-17 section 4.8/10, audit MOD-01; Teilplan B task
 * B10): default {@code legacy} = the state before the key, {@code v2} = routed candidates with fallback
 * vehicle, core-only learning, expiry on the depot lower bound. drt_modular only.
 */
@DisplayName("parseScenario: modularDispatch (1d, Teilplan B task B10)")
class ParseScenarioModularDispatchTest {

    private static final String MOD = "concept=DRT_MODULAR,date=2025-05-13,maxIter=1,jspritIter=1,tag=md,fleetSize=130";

    @Test
    @DisplayName("default legacy; v2 parses case-insensitively to the canonical spelling; garbage is rejected by name")
    void keyParses() {
        assertThat(SimulationRunnerUtils.parseScenario(MOD).getModularDispatch()).isEqualTo("legacy");
        assertThat(SimulationRunnerUtils.parseScenario(MOD + ",modularDispatch=V2").getModularDispatch())
                .isEqualTo("v2");
        assertThat(SimulationRunnerUtils.parseScenario(MOD + ",modularDispatch=legacy").getModularDispatch())
                .isEqualTo("legacy");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(MOD + ",modularDispatch=v3"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("modularDispatch")
                .hasMessageContaining("v3")
                .hasMessageContaining("legacy");
    }

    @Test
    @DisplayName("v2 on a non-1d concept is rejected; the default stays accepted there")
    void rejectedOutsideModular() {
        String baseline = "concept=drt_baseline,date=2025-05-13,maxIter=3";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(baseline + ",modularDispatch=v2"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("modularDispatch");
        String su = "concept=drt_shareduse,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,tag=t";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(su + ",modularDispatch=v2"))
                .hasMessageContaining("modularDispatch");
        assertThat(SimulationRunnerUtils.parseScenario(baseline + ",modularDispatch=legacy")
                .getModularDispatch()).isEqualTo("legacy");
    }

    @Test
    @DisplayName("the runner hands the key to ModularDispatchModule")
    void runnerHandsTheKeyToTheModule() {
        var drtCfg = new org.matsim.contrib.drt.run.DrtConfigGroup();
        ModularPlanStats stats = new ModularPlanStats(0L, 0L, 0L, 0, Map.of(), Map.of());
        assertThat(SimulationRunnerUtils.modularDispatchModule(drtCfg, List.of(),
                SimulationRunnerUtils.parseScenario(MOD + ",modularDispatch=v2"), stats).dispatchMode())
                .isEqualTo(ModularDispatchMode.V2);
        assertThat(SimulationRunnerUtils.modularDispatchModule(drtCfg, List.of(),
                SimulationRunnerUtils.parseScenario(MOD), stats).dispatchMode())
                .isEqualTo(ModularDispatchMode.LEGACY);
    }

    @Test
    @DisplayName("run_metadata.json records modular_dispatch")
    void metadataRecordsTheKey(@TempDir Path dir) throws Exception {
        String off = Files.readString(hagrid.lausitz.simulation.RunMetadataWriter.write(
                SimulationRunnerUtils.parseScenario(MOD), Files.createDirectories(dir.resolve("off"))));
        assertThat(off).containsPattern("\"modular_dispatch\"\\s*:\\s*\"legacy\"");
        String on = Files.readString(hagrid.lausitz.simulation.RunMetadataWriter.write(
                SimulationRunnerUtils.parseScenario(MOD + ",modularDispatch=v2"),
                Files.createDirectories(dir.resolve("on"))));
        assertThat(on).containsPattern("\"modular_dispatch\"\\s*:\\s*\"v2\"");
    }
}
