package hagrid.core;

import hagrid.core.util.StudyArea;
import hagrid.hannover.HannoverPaths;
import hagrid.lausitz.LausitzPaths;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for {@link HagridPaths} — centralized path management.
 */
@DisplayName("HagridPaths")
class HagridPathsTest {

    private static final String RUN_ID = "BASECASE_13052025";

    private HagridPaths paths;

    @BeforeEach
    void setUp() {
        paths = new HagridPaths();
    }

    // =========================================================================
    // INITIALIZATION
    // =========================================================================

    @Nested
    @DisplayName("Initialization")
    class Initialization {

        @Test
        @DisplayName("new instance has no runId")
        void noRunIdInitially() {
            assertThat(paths.getRunId()).isNull();
        }

        @Test
        @DisplayName("runDir() throws before initializeRun")
        void runDirThrowsBeforeInit() {
            assertThatThrownBy(() -> paths.runDir())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("call initializeRun");
        }

        @Test
        @DisplayName("carrierDir() throws before initializeRun (cascading)")
        void carrierDirThrowsBeforeInit() {
            assertThatThrownBy(() -> paths.carrierDir())
                .isInstanceOf(IllegalStateException.class);
        }

        @Test
        @DisplayName("initializeRun sets runId and runDir")
        void initializeRunSetsState() {
            paths.initializeRun(RUN_ID);

            assertThat(paths.getRunId()).isEqualTo(RUN_ID);
            assertThat(paths.runDir()).isNotNull();
            assertThat(paths.runDir().toString()).contains(RUN_ID);
        }
    }

    // =========================================================================
    // INPUT PATHS (no run init required)
    // =========================================================================

    @Nested
    @DisplayName("Input Paths")
    class InputPaths {

        @Test
        @DisplayName("input paths work without initializeRun")
        void inputPathsWithoutInit() {
            assertThatCode(() -> {
                paths.inputBase();
                paths.demandDir();
                new HannoverPaths(paths).geodataDir();
                paths.hubsDir();
                paths.networkInputDir();
                paths.vehicleInputDir();
                paths.configDir();
            }).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("input base is under pipeline root")
        void inputBaseUnderRoot() {
            assertThat(paths.inputBase().toString()).endsWith(Path.of("input", "hannover").toString());
        }

        @Test
        @DisplayName("demandShapefile contains date and day-of-week")
        void demandShapefilePath() {
            String shp = paths.demandShapefile("TEST_RUN", "2025-05-13", "Tuesday");
            assertThat(shp)
                .contains("TEST_RUN")
                .contains("2025-05-13")
                .contains("Tuesday")
                .endsWith(".shp");
        }

        @Test
        @DisplayName("network file ends with .xml.gz")
        void networkFileExtension() {
            assertThat(paths.networkFile()).endsWith(".xml.gz");
        }

        @Test
        @DisplayName("vehicleTypesFile points to HAGRID_vehicleTypes2.0.xml")
        void vehicleTypesFile() {
            assertThat(paths.vehicleTypesFile()).contains("HAGRID_vehicleTypes2.0.xml");
        }
    }

    // =========================================================================
    // OUTPUT PATHS (run init required)
    // =========================================================================

    @Nested
    @DisplayName("Output Paths (with RunID prefix)")
    class OutputPaths {

        @BeforeEach
        void initRun() {
            paths.initializeRun(RUN_ID);
        }

        @Test
        @DisplayName("all carrier output files contain RunID prefix")
        void carrierFilesHaveRunIdPrefix() {
            assertThat(new HannoverPaths(paths).deliveryCarriersUnrouted()).contains(RUN_ID + "_");
            assertThat(new HannoverPaths(paths).deliveryCarriersMerged()).contains(RUN_ID + "_");
            assertThat(paths.deliveryCarriersRouted()).contains(RUN_ID + "_");
            assertThat(new HannoverPaths(paths).supplyCarriersUnrouted()).contains(RUN_ID + "_");
            assertThat(new HannoverPaths(paths).supplyCarriersSplitUnrouted()).contains(RUN_ID + "_");
            assertThat(paths.supplyCarriersRouted()).contains(RUN_ID + "_");
            assertThat(new HannoverPaths(paths).carrierPlansCombined()).contains(RUN_ID + "_");
        }

        @Test
        @DisplayName("vehicle types output has RunID prefix")
        void vehicleTypesOutputPrefix() {
            assertThat(new HannoverPaths(paths).vehicleTypesOutput()).contains(RUN_ID + "_vehicle_types.xml");
        }

        @Test
        @DisplayName("network outputs have RunID prefix")
        void networkOutputPrefix() {
            assertThat(new HannoverPaths(paths).networkFiltered()).contains(RUN_ID + "_network_filtered");
        }

        @Test
        @DisplayName("network change events point to shared directory")
        void networkChangeEventsShared() {
            assertThat(new HannoverPaths(paths).networkChangeEvents()).contains("shared");
            assertThat(new HannoverPaths(paths).networkChangeEvents()).contains("network_change_events");
        }

        @Test
        @DisplayName("routing outputs have RunID prefix")
        void routingOutputPrefix() {
            assertThat(new HannoverPaths(paths).routingMetrics()).contains(RUN_ID + "_routing_metrics.csv");
            assertThat(new HannoverPaths(paths).routingStatus()).contains(RUN_ID + "_routing_status.csv");
        }

        @Test
        @DisplayName("scenario summary has RunID prefix")
        void summaryOutputPrefix() {
            assertThat(new HannoverPaths(paths).scenarioSummary()).contains(RUN_ID + "_scenario_summary.txt");
        }

        @Test
        @DisplayName("output files are under hagrid-output/{RUN_ID}/")
        void outputFilesUnderRunDir() {
            String expected = "hagrid-output" + java.io.File.separator + RUN_ID;
            assertThat(paths.deliveryCarriersRouted()).contains(expected);
            assertThat(paths.supplyCarriersRouted()).contains(expected);
        }
    }

    // =========================================================================
    // MATSIM OUTPUT
    // =========================================================================

    @Nested
    @DisplayName("MATSim Output")
    class MatsimOutput {

        @Test
        @DisplayName("matsimRunDir throws before initializeRun")
        void matsimRunDirThrows() {
            assertThatThrownBy(() -> paths.matsimRunDir())
                .isInstanceOf(IllegalStateException.class);
        }

        @Test
        @DisplayName("matsimRunDir is under hagrid-matsim-output/{RUN_ID}")
        void matsimRunDirPath() {
            paths.initializeRun(RUN_ID);
            assertThat(paths.matsimRunDir().toString())
                .contains("hagrid-matsim-output")
                .contains(RUN_ID);
        }

        @Test
        @DisplayName("matsimRunDir with iterations includes suffix")
        void matsimRunDirWithIterations() {
            paths.initializeRun(RUN_ID);
            Path dir = paths.matsimRunDir(10, 50);
            assertThat(dir.toString()).contains("_iter10_jsprit50");
        }
    }

    // =========================================================================
    // CUSTOM PIPELINE ROOT
    // =========================================================================

    @Nested
    @DisplayName("Custom Pipeline Root")
    class CustomPipelineRoot {

        @Test
        @DisplayName("custom root changes all base paths")
        void customRootChangesBasePaths(@TempDir Path tempDir) {
            HagridPaths custom = new HagridPaths(tempDir);

            assertThat(custom.getPipelineRoot()).isEqualTo(tempDir);
            assertThat(custom.inputBase().toString()).startsWith(tempDir.toString());
            assertThat(custom.matsimOutputBase().toString()).startsWith(tempDir.toString());
        }
    }

    // =========================================================================
    // TOSTRING
    // =========================================================================

    @Test
    @DisplayName("toString contains key path elements")
    void toStringFormat() {
        paths.initializeRun(RUN_ID);
        assertThat(paths.toString())
            .contains(RUN_ID)
            .contains(Path.of("input", "hannover").toString())
            .contains("hagrid-output")
            .contains("hagrid-matsim-output");
    }

    // =========================================================================
    // LAUSITZ DRT PATHS
    // =========================================================================

    @Nested
    @DisplayName("Lausitz DRT paths")
    class LausitzDrtPaths {

        @Test
        @DisplayName("input getters resolve under the lausitz input folder")
        void inputsScopedToLausitz(@TempDir Path tempDir) {
            HagridPaths p = new HagridPaths(tempDir, StudyArea.LAUSITZ_HOYERSWERDA);
            assertThat(new LausitzPaths(p).drtServiceAreaShapefile()).contains("lausitz").endsWith("drt-service-area.shp");
            assertThat(new LausitzPaths(p).lausitzNetworkRaw()).contains("lausitz").endsWith("lausitz-network.xml.gz");
            assertThat(new LausitzPaths(p).passengerPlansRaw()).contains("lausitz").endsWith("lausitz-100pct.plans.xml.gz");
        }

        @Test
        @DisplayName("run-scoped DRT outputs embed the runId")
        void outputsCarryRunId(@TempDir Path tempDir) {
            HagridPaths p = new HagridPaths(tempDir, StudyArea.LAUSITZ_HOYERSWERDA);
            p.initializeRun("DRT_BASELINE_13052025");
            assertThat(new LausitzPaths(p).drtNetworkClipped()).contains("DRT_BASELINE_13052025").endsWith("_drt_network.xml.gz");
            assertThat(new LausitzPaths(p).passengerPlansClipped()).contains("DRT_BASELINE_13052025").endsWith("_drt_population.xml.gz");
            assertThat(new LausitzPaths(p).drtFleetFile()).contains("DRT_BASELINE_13052025").endsWith("_drt_fleet.xml.gz");
        }
    }

    // =========================================================================
    // STUDY-AREA SCOPING
    // =========================================================================

    @Nested
    @DisplayName("Study-area scoping")
    class StudyAreaScoping {

        @Test
        @DisplayName("default constructor uses HANNOVER and input/hannover layout")
        void defaultIsHannoverInputLayout() {
            HagridPaths p = new HagridPaths();
            assertThat(p.getStudyArea()).isEqualTo(StudyArea.HANNOVER);
            assertThat(p.inputBase().toString()).endsWith(Path.of("input", "hannover").toString());
        }

        @Test
        @DisplayName("HANNOVER input base is input/hannover")
        void hannoverInputBaseIsInputHannover(@TempDir Path tempDir) {
            HagridPaths p = new HagridPaths(tempDir, StudyArea.HANNOVER);
            assertThat(p.inputBase()).isEqualTo(tempDir.resolve("input").resolve("hannover"));
        }

        @Test
        @DisplayName("LAUSITZ_HOYERSWERDA input base is scoped under input/lausitz")
        void lausitzScoped(@TempDir Path tempDir) {
            HagridPaths p = new HagridPaths(tempDir, StudyArea.LAUSITZ_HOYERSWERDA);
            assertThat(p.getStudyArea()).isEqualTo(StudyArea.LAUSITZ_HOYERSWERDA);
            assertThat(p.inputBase()).isEqualTo(tempDir.resolve("input").resolve("lausitz"));
            // network input file is scoped too
            assertThat(p.networkFile()).contains("lausitz");
        }

        @Test
        @DisplayName("output bases are NOT study-area-scoped (RUN_ID disambiguates outputs)")
        void outputsNotScoped(@TempDir Path tempDir) {
            HagridPaths p = new HagridPaths(tempDir, StudyArea.LAUSITZ_HOYERSWERDA);
            assertThat(p.matsimOutputBase()).isEqualTo(tempDir.resolve("hagrid-matsim-output"));
        }
    }

    // =========================================================================
    // ROOT-MARKER DETECTION
    // =========================================================================

    /**
     * Covers cases 2–4 of {@code detectPipelineRoot} against a real directory tree.
     * These deliberately do NOT go through {@code -Dhagrid.pipeline.root} (case 1),
     * which every other test injects and which would short-circuit the marker lookup:
     * a wrong marker path degrades silently to the case-4 fallback, so without these
     * the marker constant has no automated coverage at all.
     */
    @Nested
    @DisplayName("Root-marker detection")
    class RootMarkerDetection {

        @Test
        @DisplayName("marker in CWD -> module root is '.'")
        void markerInCwdMeansHere(@TempDir Path tempDir) throws IOException {
            Files.createDirectories(tempDir.resolve("input"));
            Files.createFile(tempDir.resolve("input").resolve("README.md"));

            assertThat(HagridPaths.detectPipelineRoot(tempDir)).isEqualTo(Path.of("."));
        }

        @Test
        @DisplayName("marker under hagrid/simulation -> module root is 'hagrid/simulation', and the marker is really there")
        void markerInSubfolderMeansHagridSimulation(@TempDir Path tempDir) throws IOException {
            Files.createDirectories(tempDir.resolve("hagrid").resolve("simulation").resolve("input"));
            Files.createFile(tempDir.resolve("hagrid").resolve("simulation").resolve("input").resolve("README.md"));

            Path detected = HagridPaths.detectPipelineRoot(tempDir);
            assertThat(detected).isEqualTo(Path.of("hagrid", "simulation"));
            // Cases 3 and 4 return the SAME path, so isEqualTo alone cannot tell a hit from the
            // fallback. The marker check below is what says case 3 really found something; its
            // negative is asserted in noMarkerFallsBack.
            assertThat(Files.exists(tempDir.resolve(detected).resolve("input").resolve("README.md"))).isTrue();
        }

        @Test
        @DisplayName("marker directly under hagrid/ (pre-2026-09-21 layout) is NOT the module root any more")
        void oldLayoutIsNotDetected(@TempDir Path tempDir) throws IOException {
            Files.createDirectories(tempDir.resolve("hagrid").resolve("input"));
            Files.createFile(tempDir.resolve("hagrid").resolve("input").resolve("README.md"));

            Path detected = HagridPaths.detectPipelineRoot(tempDir);
            assertThat(detected).isEqualTo(Path.of("hagrid", "simulation"));
            assertThat(Files.exists(tempDir.resolve(detected).resolve("input").resolve("README.md"))).isFalse();
        }

        @Test
        @DisplayName("no marker anywhere -> falls back to 'hagrid/simulation' (same path, nothing found)")
        void noMarkerFallsBack(@TempDir Path tempDir) {
            Path detected = HagridPaths.detectPipelineRoot(tempDir);
            assertThat(detected).isEqualTo(Path.of("hagrid", "simulation"));
            assertThat(Files.exists(tempDir.resolve(detected).resolve("input").resolve("README.md"))).isFalse();
        }
    }

    // =========================================================================
    // OUTPUT ROOT OVERRIDE (HAGRID_OUTPUT_ROOT / hagrid.output.root)
    // =========================================================================

    @Nested
    @DisplayName("MATSim output root override")
    class OutputRootOverride {

        private final Path root = Path.of("some", "module");

        @Test
        @DisplayName("no override -> <pipelineRoot>/hagrid-matsim-output")
        void defaultWithoutOverride() {
            assertThat(HagridPaths.resolveMatsimOutputBase(root, null, null))
                .isEqualTo(root.resolve("hagrid-matsim-output").toAbsolutePath().normalize());
        }

        @Test
        @DisplayName("env value beats the default")
        void envOverridesDefault() {
            Path env = Path.of("hmo-env").toAbsolutePath();
            assertThat(HagridPaths.resolveMatsimOutputBase(root, env.toString(), null)).isEqualTo(env);
        }

        @Test
        @DisplayName("property beats env")
        void propertyOverridesEnv() {
            Path env = Path.of("hmo-env").toAbsolutePath();
            Path prop = Path.of("hmo-prop").toAbsolutePath();
            assertThat(HagridPaths.resolveMatsimOutputBase(root, env.toString(), prop.toString())).isEqualTo(prop);
        }

        @Test
        @DisplayName("null, empty and blank count as unset")
        void blankOverrideFallsBackToDefault() {
            Path expected = root.resolve("hagrid-matsim-output").toAbsolutePath().normalize();
            assertThat(HagridPaths.resolveMatsimOutputBase(root, "  ", "")).isEqualTo(expected);
            assertThat(HagridPaths.resolveMatsimOutputBase(root, "", "   ")).isEqualTo(expected);
            assertThat(HagridPaths.resolveMatsimOutputBase(root, null, "\t")).isEqualTo(expected);
        }

        @Test
        @DisplayName("a relative override is resolved against the pipeline root")
        void relativeOverrideResolvedAgainstPipelineRoot() {
            assertThat(HagridPaths.resolveMatsimOutputBase(root, null, "short"))
                .isEqualTo(root.resolve("short").toAbsolutePath().normalize());
        }

        @Test
        @DisplayName("constants carry the documented names")
        void constantNames() {
            assertThat(HagridPaths.OUTPUT_ROOT_ENV).isEqualTo("HAGRID_OUTPUT_ROOT");
            assertThat(HagridPaths.OUTPUT_ROOT_PROPERTY).isEqualTo("hagrid.output.root");
        }

        @Test
        @DisplayName("the constructor reads the property; hagrid-output and the jsprit cache stay under the pipeline root")
        void overrideMovesOnlyMatsimOutput(@TempDir Path tempDir) {
            Path short_ = tempDir.resolve("short-root").toAbsolutePath();
            String old = System.getProperty(HagridPaths.OUTPUT_ROOT_PROPERTY);
            System.setProperty(HagridPaths.OUTPUT_ROOT_PROPERTY, short_.toString());
            try {
                HagridPaths p = new HagridPaths(tempDir);
                p.initializeRun(RUN_ID);
                assertThat(p.matsimOutputBase()).isEqualTo(short_);
                assertThat(p.matsimRunDir(3, 7).startsWith(short_)).isTrue();
                assertThat(p.sharedDir().startsWith(tempDir.resolve("hagrid-output"))).isTrue();
                assertThat(p.runDir().startsWith(tempDir.resolve("hagrid-output"))).isTrue();
                assertThat(new LausitzPaths(p).jspritCacheDir().startsWith(tempDir.resolve("hagrid-output"))).isTrue();
            } finally {
                if (old == null) System.clearProperty(HagridPaths.OUTPUT_ROOT_PROPERTY);
                else System.setProperty(HagridPaths.OUTPUT_ROOT_PROPERTY, old);
            }
        }
    }
}
