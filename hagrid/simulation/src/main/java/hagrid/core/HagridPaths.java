package hagrid.core;

import hagrid.core.util.StudyArea;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Centralized path management for the HAGRID pipeline.
 * 
 * <p>Provides consistent, well-structured paths for all pipeline inputs,
 * outputs, and MATSim simulation results. All outputs are organized
 * per-run under a unique run ID for full traceability.</p>
 * 
 * <h2>Directory Structure:</h2>
 * <pre>
 * {pipelineRoot}/
 * ├── input/                               All pipeline inputs
 * │   ├── README.md                        Tracked root marker (see detectPipelineRoot)
 * │   ├── common/emissions/                Shared EMEP/EEA emission factors
 * │   └── &lt;hannover|lausitz&gt;/               Per-study-area inputs (StudyArea.folder())
 * │       ├── demand/{runId}/              Demand shapefiles per scenario+date
 * │       ├── geodata/                     Region shapefiles
 * │       ├── hubs/                        Hub/depot data (KEP-hubs, shipping points)
 * │       ├── network/                     Road networks, zone files
 * │       └── vehicles/                    Vehicle type definitions
 * │
 * ├── hagrid-output/                       Pipeline results
 * │   ├── shared/                          Shared simulation inputs (same for ALL runs);
 * │   │                                    the file names below belong to HannoverPaths
 * │   │   ├── sim-config.xml               MATSim base configuration
 * │   │   ├── cargobike_network.xml.gz     Cargobike network
 * │   │   ├── network_change_events.xml.gz Time-dependent network change events
 * │   │   └── zones/                       Freight zone shapefile (all parts)
 * │   │
 * │   └── {RUN_ID}/                        Run-specific results (folders: this class; the
 * │       │                                Hannover file names in them: HannoverPaths)
 * │       ├── carriers/                    {RUN_ID}_delivery/supply_carriers_*.xml
 * │       ├── vehicles/                    {RUN_ID}_vehicle_types.xml
 * │       ├── network/                     {RUN_ID}_network_filtered.xml.gz
 * │       ├── routing/                     {RUN_ID}_routing_metrics/status.csv
 * │       ├── demand/clustering/           Demand analysis and clustering plots
 * │       ├── summary/                     {RUN_ID}_scenario_summary.txt
 * │       ├── cache/                       Routing cache
 * │       └── logs/                        Run-specific logs
 * │
 * └── hagrid-matsim-output/{RUN_ID}/       MATSim simulation results
 * </pre>
 *
 * <p>This class holds the study-neutral part: root detection, the bases above, the run folder
 * and its subfolders, plus the input/carrier file names the core {@code HagridConfig} derives.
 * Study-specific file names live in {@code hagrid.hannover.HannoverPaths} and
 * {@code hagrid.lausitz.LausitzPaths}, which resolve on top of an instance of this class.</p>
 *
 * @author HAGRID Team
 */
public class HagridPaths {

    private static final Logger LOGGER = LogManager.getLogger(HagridPaths.class);

    /** Modulordner relativ zur Repo-Wurzel (seit 2026-09-21: hagrid/simulation). */
    private static final Path PIPELINE_ROOT = Paths.get("hagrid", "simulation");

    /** Tracked file that marks the module root; every input subfolder is git-ignored. */
    private static final Path ROOT_MARKER = Paths.get("input", "README.md");

    // =========================================================================
    // BASE DIRECTORIES
    // =========================================================================

    private final Path pipelineRoot;
    private final Path inputBase;       // input/<area>/
    private final Path outputBase;      // hagrid-output/
    private final Path matsimOutputBase; // hagrid-matsim-output/
    private final StudyArea studyArea;

    // =========================================================================
    // RUN-SPECIFIC STATE
    // =========================================================================

    private String runId;
    private Path runDir;  // hagrid-output/{RUN_ID}/

    // =========================================================================
    // CONSTRUCTORS
    // =========================================================================

    /** Auto-detecting root, default study area (HANNOVER). */
    public HagridPaths() {
        this(detectPipelineRoot(), StudyArea.HANNOVER);
    }

    /** Auto-detecting root, explicit study area. */
    public HagridPaths(StudyArea studyArea) {
        this(detectPipelineRoot(), studyArea);
    }

    /** Explicit root, default study area (HANNOVER). */
    public HagridPaths(Path pipelineRoot) {
        this(pipelineRoot, StudyArea.HANNOVER);
    }

    /** Explicit root and study area. */
    public HagridPaths(Path pipelineRoot, StudyArea studyArea) {
        this.pipelineRoot = pipelineRoot;
        this.studyArea = studyArea;
        Path input = pipelineRoot.resolve("input");
        this.inputBase = input.resolve(studyArea.folder());
        this.outputBase = pipelineRoot.resolve("hagrid-output");
        this.matsimOutputBase = resolveMatsimOutputBase(pipelineRoot,
                System.getenv(OUTPUT_ROOT_ENV), System.getProperty(OUTPUT_ROOT_PROPERTY));
        if (!this.matsimOutputBase.equals(defaultMatsimOutputBase(pipelineRoot))) {
            LOGGER.info("MATSim output root overridden ({}): {}",
                    isSet(System.getProperty(OUTPUT_ROOT_PROPERTY)) ? "property " + OUTPUT_ROOT_PROPERTY
                            : "env " + OUTPUT_ROOT_ENV, this.matsimOutputBase);
        }
    }

    /** Environment variable that moves ONLY the MATSim output tree (hagrid-matsim-output) to another root. */
    public static final String OUTPUT_ROOT_ENV = "HAGRID_OUTPUT_ROOT";

    /** System property with the same meaning as {@link #OUTPUT_ROOT_ENV}; it takes precedence. */
    public static final String OUTPUT_ROOT_PROPERTY = "hagrid.output.root";

    private static boolean isSet(String value) {
        return value != null && !value.isBlank();
    }

    private static Path defaultMatsimOutputBase(Path pipelineRoot) {
        return pipelineRoot.resolve("hagrid-matsim-output").toAbsolutePath().normalize();
    }

    /**
     * Resolves the MATSim output base: property beats environment variable beats the default
     * {@code <pipelineRoot>/hagrid-matsim-output}. {@code null}, empty and blank values count as
     * unset; a relative value is resolved against {@code pipelineRoot}. Only the MATSim output
     * tree moves: {@code hagrid-output/} (including the jsprit plan cache) stays put.
     */
    static Path resolveMatsimOutputBase(Path pipelineRoot, String envValue, String propertyValue) {
        String chosen = isSet(propertyValue) ? propertyValue : isSet(envValue) ? envValue : null;
        if (chosen == null) {
            return defaultMatsimOutputBase(pipelineRoot);
        }
        return pipelineRoot.resolve(chosen.strip()).toAbsolutePath().normalize();
    }

    /** System property that, if set, overrides automatic root detection. */
    private static final String PIPELINE_ROOT_PROPERTY = "hagrid.pipeline.root";

    /**
     * Detects the pipeline root directory.
     *
     * <p>Resolution order:</p>
     * <ol>
     *   <li>System property {@code hagrid.pipeline.root} — set by the bat via
     *       {@code -Dhagrid.pipeline.root=.} so the simulation server always
     *       uses CWD directly (the bat already {@code cd}s into the pipeline
     *       directory).</li>
     *   <li>CWD contains the canonical marker file
     *       {@code input/README.md} → we are already inside the
     *       pipeline dir → use {@code "."}.</li>
     *   <li>CWD/{@code hagrid/simulation}/input/README.md exists
     *       → IDE case, workspace root is two levels above
     *       → use {@code PIPELINE_ROOT}.</li>
     *   <li>Fallback → {@code PIPELINE_ROOT}.</li>
     * </ol>
     *
     * <p><b>Note:</b> We deliberately check for a tracked <em>file</em> rather
     * than just the {@code input/} or {@code hagrid-output/} directories,
     * because a failed previous run may have created empty {@code hagrid-output/}
     * directories at the wrong level, which would trick a directory-only check.
     * {@code input/README.md} is the only tracked file guaranteed present in every
     * checkout (the folders hold {@code .gitkeep} and force-added data files
     * besides), so it is there even before the local inputs are filled in.</p>
     */
    private static Path detectPipelineRoot() {
        // 1) Explicit system property (set by run_hagrid_sim.bat)
        String prop = System.getProperty(PIPELINE_ROOT_PROPERTY);
        if (prop != null && !prop.isBlank()) {
            LOGGER.debug("Pipeline root from system property: {}", prop);
            return Paths.get(prop);
        }

        return detectPipelineRoot(Paths.get("").toAbsolutePath());
    }

    /**
     * Marker-based root detection (cases 2–4 of {@link #detectPipelineRoot()}), with the
     * working directory injected so it can be tested without changing the JVM's CWD.
     *
     * @param cwd absolute directory to resolve the marker against
     * @return {@code "."} if {@code cwd} is the module root, else {@code PIPELINE_ROOT}
     */
    static Path detectPipelineRoot(Path cwd) {
        // Canonical marker file — always present in the real pipeline dir
        Path marker = ROOT_MARKER;

        // 2) CWD IS the pipeline dir (marker file exists here)
        if (Files.exists(cwd.resolve(marker))) {
            LOGGER.debug("CWD is pipeline root (found {}): {}", marker, cwd);
            return Paths.get(".");
        }

        // 3) IDE / workspace-root case — pipeline dir is a subfolder
        Path sub = PIPELINE_ROOT;
        if (Files.exists(cwd.resolve(sub).resolve(marker))) {
            LOGGER.debug("Pipeline root detected at: {}", sub);
            return sub;
        }

        // 4) Fallback
        LOGGER.warn("Could not auto-detect pipeline root (CWD={}), falling back to '{}'", cwd, PIPELINE_ROOT);
        return sub;
    }

    /**
     * Initialize run-specific output paths. Called when the run ID becomes known.
     */
    public void initializeRun(String runId) {
        this.runId = runId;
        this.runDir = outputBase.resolve(runId);
        LOGGER.info("Initialized paths for run: {} -> {}", runId, runDir);
    }

    // =========================================================================
    // INPUT PATHS  (input/<area>/)
    // =========================================================================

    public Path inputBase() { return inputBase; }

    /** The input root {@code <pipelineRoot>/input} (parent of every study-area folder). */
    public Path inputRoot() { return pipelineRoot.resolve("input"); }

    // --- Demand ---
    public Path demandDir() { return inputBase.resolve("demand"); }
    public Path demandDir(String runId) { return demandDir().resolve(runId); }
    
    /** Build the full demand shapefile path for a given run ID, date, and day name. */
    public String demandShapefile(String runId, String isoDate, String dayOfWeek) {
        String fileName = "hagrid_parcel_demand_" + isoDate + "_(" + dayOfWeek + ").shp";
        return demandDir(runId).resolve(fileName).toString();
    }

    // --- Hubs ---
    public Path hubsDir() { return inputBase.resolve("hubs"); }
    public String hubDataFile() { return hubsDir().resolve("KEP-hubs_v3.csv").toString(); }
    public String shippingPointsDir() { return hubsDir().resolve("standorte_von_paket.net").toString() + "/"; }
    public String parcelLockersFile() { return hubsDir().resolve("standorte_von_dhl.de.csv").toString(); }

    // --- Network (pipeline reads from input, simulation reads from shared output) ---
    public Path networkInputDir() { return inputBase.resolve("network"); }
    public String networkFile() { return networkInputDir().resolve("car_network_filtered_V2.xml.gz").toString(); }

    // --- Vehicles ---
    public Path vehicleInputDir() { return inputBase.resolve("vehicles"); }
    public String vehicleTypesFile() { return vehicleInputDir().resolve("HAGRID_vehicleTypes2.0.xml").toString(); }

    // --- Config ---
    public Path configDir() { return inputBase.resolve("config"); }
    public String jspritAlgorithmFile() { return configDir().resolve("jsprit-algorithm.xml").toString(); }

    // =========================================================================
    // SHARED SIMULATION INPUTS  (hagrid-output/shared/)
    // =========================================================================

    /** Shared directory for files needed by ALL simulation runs (config, networks, zones). */
    public Path sharedDir() { return outputBase.resolve("shared"); }

    // =========================================================================
    // OUTPUT PATHS  (hagrid-output/{RUN_ID}/)
    // =========================================================================

    /** Root output directory for the current run. */
    public Path runDir() {
        checkRunInitialized();
        return runDir;
    }

    /**
     * Run-ID prefix for unique filenames, e.g. "BASECASE_13052025_". Used by the study-specific
     * path classes ({@code HannoverPaths}, {@code LausitzPaths}) to name run-scoped files.
     *
     * @throws IllegalStateException before {@link #initializeRun(String)}
     */
    public String runFilePrefix() {
        checkRunInitialized();
        return runId + "_";
    }

    private String p() {
        return runFilePrefix();
    }

    // --- Carriers ---
    public Path carrierDir() { return runDir().resolve("carriers"); }

    public String deliveryCarriersRouted()   { return carrierDir().resolve(p() + "delivery_carriers_routed.xml").toString(); }

    public String supplyCarriersRouted()     { return carrierDir().resolve(p() + "supply_carriers_routed.xml").toString(); }

    // --- Vehicles ---
    public Path vehicleOutputDir() { return runDir().resolve("vehicles"); }

    // --- Network ---
    public Path networkOutputDir() { return runDir().resolve("network"); }

    // --- Routing ---
    public Path routingDir() { return runDir().resolve("routing"); }

    // --- Demand / Clustering ---
    public Path demandOutputDir() { return runDir().resolve("demand"); }

    // --- Summary ---
    public Path summaryDir() { return runDir().resolve("summary"); }

    // --- Cache ---
    public Path cacheDir() { return runDir().resolve("cache"); }

    // --- Logs ---
    public Path logDir() { return runDir().resolve("logs"); }
    public String runnerLog() { return logDir().resolve("runner.log").toString(); }

    // =========================================================================
    // MATSIM OUTPUT  (hagrid-matsim-output/{RUN_ID}/)
    // =========================================================================

    public Path matsimOutputBase() { return matsimOutputBase; }
    
    public Path matsimRunDir() {
        checkRunInitialized();
        return matsimOutputBase.resolve(runId);
    }

    /** MATSim output directory with iteration/jsprit suffix for detailed tracking. */
    public Path matsimRunDir(int matsimIterations, int jspritIterations) {
        checkRunInitialized();
        String dirName = runId + "_iter" + matsimIterations + "_jsprit" + jspritIterations;
        return matsimOutputBase.resolve(dirName);
    }

    // =========================================================================
    // ACCESSORS
    // =========================================================================

    public String getRunId() { return runId; }
    public Path getPipelineRoot() { return pipelineRoot; }
    public StudyArea getStudyArea() { return studyArea; }

    // =========================================================================
    // INTERNAL
    // =========================================================================

    private void checkRunInitialized() {
        if (runId == null || runDir == null) {
            throw new IllegalStateException(
                "HagridPaths not initialized for run - call initializeRun(runId) first");
        }
    }

    @Override
    public String toString() {
        return String.format("HagridPaths[run=%s, input=%s, output=%s, matsim=%s]",
            runId, inputBase, outputBase, matsimOutputBase);
    }
}
