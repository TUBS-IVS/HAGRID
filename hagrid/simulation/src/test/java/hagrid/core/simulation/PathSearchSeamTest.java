package hagrid.core.simulation;

import hagrid.lausitz.drt.DrtConfigComposer;
import hagrid.lausitz.drt.SparsePathSearchModule;
import hagrid.lausitz.simulation.RunMetadataWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.AbstractModule;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The runner seam of the sparse-reset detour path search (user decision 2026-11-27): which module it adds and
 * what {@code run_metadata.json} records. The search itself: {@code SparseResetLeastCostPathTreeTest},
 * {@code SparseResetOneToManyPathSearchTest}; the QSim binding per arm: {@code SparseDetourPathSearchEndToEndTest}.
 */
@DisplayName("sparse detour path search: runner seam and run metadata")
class PathSearchSeamTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3,tag=ps";

    @AfterEach
    void clearSwitch() {
        System.clearProperty(DrtConfigComposer.NATIVE_PATH_SEARCH_PROPERTY);
    }

    private static Config drtConfig() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 1);
        return config;
    }

    @Test
    @DisplayName("default: one SparsePathSearchModule, metadata says sparse")
    void sparseByDefault(@TempDir Path dir) throws Exception {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE);
        assertThat(cfg.getDrtPathSearch()).as("before the runner installs its modules").isNull();
        List<AbstractModule> added = new ArrayList<>();
        SimulationRunnerUtils.installPathSearch(drtConfig(), added::add, cfg);
        assertThat(added).singleElement().isInstanceOf(SparsePathSearchModule.class);
        assertThat(cfg.getDrtPathSearch()).isEqualTo("sparse");
        assertThat(Files.readString(RunMetadataWriter.write(cfg, dir, null)))
                .containsPattern("\"drt_path_search\"\\s*:\\s*\"sparse\"");
    }

    @Test
    @DisplayName("-Dhagrid.drt.nativePathSearch=true: no module, metadata says native")
    void nativeOnRequest(@TempDir Path dir) throws Exception {
        System.setProperty(DrtConfigComposer.NATIVE_PATH_SEARCH_PROPERTY, "true");
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE);
        List<AbstractModule> added = new ArrayList<>();
        SimulationRunnerUtils.installPathSearch(drtConfig(), added::add, cfg);
        assertThat(added).isEmpty();
        assertThat(cfg.getDrtPathSearch()).isEqualTo("native");
        assertThat(Files.readString(RunMetadataWriter.write(cfg, dir, null)))
                .containsPattern("\"drt_path_search\"\\s*:\\s*\"native\"");
    }

    @Test
    @DisplayName("the key-driven passenger switch seam still adds nothing without keys")
    void passengerSwitchSeamUntouched() {
        List<AbstractModule> added = new ArrayList<>();
        SimulationRunnerUtils.installPassengerSwitchModules(drtConfig(), added::add,
                SimulationRunnerUtils.parseScenario(BASE), false);
        assertThat(added).isEmpty();
    }

    @Test
    @DisplayName("run metadata without a run: drt_path_search is null")
    void metadataBeforeTheRun(@TempDir Path dir) throws Exception {
        assertThat(Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(BASE), dir, null)))
                .containsPattern("\"drt_path_search\"\\s*:\\s*null");
    }
}
