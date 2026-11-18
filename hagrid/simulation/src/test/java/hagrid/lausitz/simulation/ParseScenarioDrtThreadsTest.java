package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.simulation.SimulationRunnerUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@code drtThreads} runner key (Lausitz v2 spec section 4.6): DRT thread count, default 12. */
@DisplayName("parseScenario: drtThreads key")
class ParseScenarioDrtThreadsTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3";

    @Test
    @DisplayName("absent: 12, what a 12-core-capped JVM got before the key existed")
    void defaultsTo12() {
        assertThat(SimulationRunnerUtils.parseScenario(BASE).getDrtThreads()).isEqualTo(12);
        assertThat(HAGRIDSimulationConfig.DEFAULT_DRT_THREADS).isEqualTo(12);
    }

    @Test
    @DisplayName("explicit value is carried")
    void explicit() {
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",drtThreads=8").getDrtThreads())
                .isEqualTo(8);
    }

    @Test
    @DisplayName("zero, negative and non-numeric values are rejected")
    void invalidRejected() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtThreads=0"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("drtThreads");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtThreads=-3"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtThreads=many"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a wrongly cased key is rejected with a hint, not silently ignored")
    void caseSensitiveKey() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtthreads=8"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("drtThreads");
    }

    @Test
    @DisplayName("the constructor rejects < 1 as well (wiring-time belt)")
    void constructorRejectsZero() {
        HAGRIDSimulationConfig ok = SimulationRunnerUtils.parseScenario(BASE);
        assertThat(ok.getDrtThreads()).isEqualTo(12);
        assertThatThrownBy(() -> new HAGRIDSimulationConfig("drt_baseline",
                java.time.LocalDate.of(2025, 5, 13), 3, 1, false, 0.0, 1.0, "",
                hagrid.core.util.StudyArea.LAUSITZ_HOYERSWERDA, 20, true, true, 600.0, false, 1337L,
                0.5, 3600, java.util.List.of(), 300, 0, java.util.List.of(),
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_MODE,
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_SMOOTHING,
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_HEADROOM,
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_URGENCY_LEAD_S, 0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("drtThreads");
    }

    @Test
    @DisplayName("run_metadata.json carries drt_threads for a DRT run")
    void metadataCarriesDrtThreads() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("drtthreads");
        try {
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + ",drtThreads=7");
            java.nio.file.Path f = RunMetadataWriter.write(cfg, dir, null);
            assertThat(java.nio.file.Files.readString(f)).contains("\"drt_threads\"").containsPattern("\"drt_threads\"\s*:\s*7");
        } finally {
            try (var w = java.nio.file.Files.walk(dir)) {
                w.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
