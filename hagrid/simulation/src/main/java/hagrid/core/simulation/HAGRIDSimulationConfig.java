package hagrid.core.simulation;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import hagrid.core.HagridPaths;
import hagrid.hannover.HannoverPaths;
import hagrid.core.util.StudyArea;

/**
 * Container for configuration parameters of a single HAGRID simulation scenario.
 * <p>
 * The configuration includes input and output directories, run identifiers,
 * and iteration settings for both MATSim and jsprit. It also provides
 * convenience methods to resolve scenario specific file paths and validate
 * the existence of required input data.
 */
public class HAGRIDSimulationConfig {

    private static final Logger LOGGER = LogManager.getLogger(HAGRIDSimulationConfig.class);

    /**
     * Formatter used to generate the run identifier from the simulation date.
     */
    private static final DateTimeFormatter RUN_ID_DATE_FMT = DateTimeFormatter.ofPattern("ddMMyyyy");

    /**
     * Centralized path manager for all pipeline I/O.
     */
    private final HagridPaths paths;
    private final HannoverPaths hannoverPaths;

    /**
     * Scenario concept name, e.g. "basecase" or "policyA".
     */
    private final String concept;

    /**
     * Simulation date used to construct the run identifier and to select
     * dated input files.
     */
    private final LocalDate date;

    /**
     * Maximum number of MATSim iterations for this scenario.
     */
    private final int maxIterations;

    /**
     * Maximum number of jsprit iterations for the carrier routing step.
     */
    private final int jspritIterations;

    /**
     * Enables aggregation of transport cost cache entries by freight zone when true.
     */
    private final boolean zoneBasedCachingEnabled;

    /**
     * Minimum crow-fly distance (in metres) required to use zone-based caching between distinct zones.
     */
    private final double zoneBasedCachingThresholdMeters;

    /**
     * Soft U-turn penalty in score/cost units. Applied both during JSprit
     * route optimization and in the MATSim carrier scoring function.
     * Each detected U-turn subtracts this value from the MATSim utility score.
     * 0 = disabled.
     */
    private final double uTurnPenaltyCost;

    /**
     * Optional version tag appended to the run ID (empty string if not set).
     */
    private final String tag;

    /**
     * Unique run identifier, composed of the concept, date, and optional tag.
     */
    private final String runId;

    /**
     * Whether this launch may replace a COMPLETED run in its output directory (review 2026-10-02
     * #2). A launch decision, not a scenario parameter: it changes nothing the run computes, so it
     * is set from the {@code overwrite=} key by {@code SimulationRunnerUtils.parseScenario} instead
     * of being threaded through the constructor. See {@link #validateInputFiles()}.
     */
    private boolean overwriteCompletedRun = false;

    /**
     * Geographic study area for this scenario.
     */
    private final StudyArea studyArea;

    /**
     * MATSim global random seed; vary for error-band replicate runs. Applied to
     * {@code config.global().setRandomSeed(...)} (review F3); default 1337. The jsprit seed is a
     * separate system-property override and is NOT affected. Persisted as {@code matsim_seed} in
     * {@code run_metadata.json} so sweep/error-band assembly can bind replicates to their seed.
     */
    private final long seed;

    /**
     * Creates a new scenario configuration.
     *
     * <p>Before the Lausitz study moved to its own repository this class had some thirty overloads for
     * its DRT and freight keys; the one with the Hannover parameters is what is left.</p>
     *
     * @param concept          scenario concept name
     * @param date             simulation date
     * @param maxIterations    maximum number of MATSim iterations; must be positive
     * @param jspritIterations maximum number of jsprit iterations; must be positive
     * @param tag              optional version tag (null or empty to disable)
     * @param studyArea        geographic study area
     * @param seed             MATSim global random seed; vary for error-band replicate runs
     * @throws NullPointerException     if concept, date, or studyArea is null
     * @throws IllegalArgumentException if maxIterations or jspritIterations is not positive, or if
     *                                  zoneBasedCachingThresholdMeters is negative
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, long seed) {
        this.concept = Objects.requireNonNull(concept, "concept must not be null");
        this.date = Objects.requireNonNull(date, "date must not be null");
        if (maxIterations < 0) {
            throw new IllegalArgumentException("maxIterations must be >= 0");
        }
        if (maxIterations == 0) {
            // maxIterations=0 (routing only) was a shortcut of the Lausitz LMD baseline, which moved
            // with the study to its own repository.
            throw new IllegalArgumentException("concept '" + concept + "' requires maxIterations > 0");
        }
        if (jspritIterations <= 0) {
            throw new IllegalArgumentException("jspritIterations must be positive");
        }
        if (zoneBasedCachingThresholdMeters < 0) {
            throw new IllegalArgumentException("zoneBasedCachingThresholdMeters must be >= 0");
        }
        this.maxIterations = maxIterations;
        this.jspritIterations = jspritIterations;
        this.zoneBasedCachingEnabled = zoneBasedCachingEnabled;
        this.zoneBasedCachingThresholdMeters = zoneBasedCachingThresholdMeters;
        this.uTurnPenaltyCost = Math.max(0.0, uTurnPenaltyCost);
        this.tag = tag != null ? tag.trim() : "";
        this.studyArea = Objects.requireNonNull(studyArea, "studyArea must not be null");
        this.seed = seed;
        String baseRunId = concept.toUpperCase() + "_" + date.format(RUN_ID_DATE_FMT);
        this.runId = this.tag.isEmpty() ? baseRunId : baseRunId + "_" + this.tag;
        this.paths = new HagridPaths(studyArea);
        this.paths.initializeRun(runId);
        this.hannoverPaths = new HannoverPaths(this.paths);

        // Ensure shared simulation inputs are available in hagrid-output/shared/
        try {
            this.hannoverPaths.ensureSharedSimulationInputs();
        } catch (java.io.IOException e) {
            LOGGER.warn("Could not ensure shared simulation inputs: {}", e.getMessage());
        }
    }

    // === GETTERS ===

    /** @return true when this launch may replace a completed run (the {@code overwrite=} key) */
    public boolean isOverwriteCompletedRun() {
        return overwriteCompletedRun;
    }

    /** @param overwrite true to let this launch replace a completed run in its output directory */
    public void setOverwriteCompletedRun(boolean overwrite) {
        this.overwriteCompletedRun = overwrite;
    }

    /**
     * Returns the unique run identifier of this scenario.
     *
     * @return run identifier
     */
    public String getRunId() {
        return runId;
    }

    /**
     * Returns the scenario concept name.
     *
     * @return concept name
     */
    public String getConcept() {
        return concept;
    }

    /**
     * Returns the optional version tag (empty string if not set).
     *
     * @return version tag
     */
    public String getTag() {
        return tag;
    }

    /**
     * Returns the scenario date formatted as ISO string.
     *
     * @return formatted date string
     */
    public String getFormattedDate() {
        return date.format(DateTimeFormatter.ISO_DATE);
    }

    /**
     * Returns the configured maximum number of MATSim iterations.
     *
     * @return MATSim iteration count
     */
    public int getMaxIterations() {
        return maxIterations;
    }

    /**
     * Returns the configured maximum number of jsprit iterations.
     *
     * @return jsprit iteration count
     */
    public int getJspritIterations() {
        return jspritIterations;
    }

    /**
     * Indicates whether zone-based transport-cost caching should be used for this scenario.
     */
    public boolean isZoneBasedCachingEnabled() {
        return zoneBasedCachingEnabled;
    }

    /**
     * Returns the minimum Euclidean distance (in metres) required to aggregate transport costs by zone.
     */
    public double getZoneBasedCachingThresholdMeters() {
        return zoneBasedCachingThresholdMeters;
    }

    /**
     * Returns the soft U-turn penalty in score/cost units.
     * Each detected U-turn subtracts this value from the utility score.
     * 0 = disabled.
     */
    public double getUTurnPenaltyCost() {
        return uTurnPenaltyCost;
    }

    /**
     * Returns the MATSim global random seed; vary for error-band replicate runs (review F3).
     * Default 1337. Applied to {@code config.global().setRandomSeed(...)}; the jsprit seed is a
     * separate system-property override and is NOT affected.
     *
     * @return MATSim global random seed
     */
    public long getSeed() {
        return seed;
    }

    /**
     * Returns the path to the freight zone shapefile.
     *
     * @return freight zone file path
     */
    public Path getFreightZonePath() {
        return Path.of(hannoverPaths.zoneShapefile());
    }

    /**
     * Returns the path to the run-specific vehicle type definition XML
     * (generated by CarrierGenerator into hagrid-output/{RUN_ID}/vehicles/).
     *
     * @return vehicle types file path for this run
     */
    public Path getVehicleTypePath() {
        return Path.of(hannoverPaths.vehicleTypesOutput());
    }

    /**
     * Returns the path to the car network file for this run.
     *
     * @return car network file path
     */
    public Path getCarNetworkPath() {
        return Path.of(hannoverPaths.networkFiltered());
    }

    /**
     * Returns the path to the bike network file.
     *
     * @return bike network file path
     */
    public Path getBikeNetworkPath() {
        return Path.of(hannoverPaths.cargobikeNetworkFile());
    }

    /**
     * Returns the path to the network change events file for this run.
     *
     * @return network change events file path
     */
    public Path getNetworkChangeEventPath() {
        return Path.of(hannoverPaths.networkChangeEvents());
    }

    /**
     * Returns the directory with carrier files for this run.
     *
     * @return run specific carrier directory
     */
    public Path getRunCarrierDir() {
        return paths.carrierDir();
    }

    /**
     * Returns the path to the delivery carriers XML.
     *
     * @return delivery carriers file path
     */
    public Path getDeliveryCarrierPath() {
        return Path.of(paths.deliveryCarriersRouted());
    }

    /**
     * Returns the path to the supply carriers XML.
     *
     * @return supply carriers file path
     */
    public Path getSupplyCarrierPath() {
        return Path.of(paths.supplyCarriersRouted());
    }

    /**
     * Returns the path to the merged carriers file.
     *
     * @return merged carriers file path
     */
    public Path getMergedCarrierPath() {
        return Path.of(hannoverPaths.carrierPlansCombined());
    }

    /**
     * Returns the path to the MATSim configuration XML.
     *
     * @return MATSim config file path
     */
    public Path getConfigPath() {
        return Path.of(hannoverPaths.matsimConfigFile());
    }

    /**
     * Returns the directory where output for this run will be written.
     * <p>
     * Located under {@code hagrid-matsim-output/{runId}_iter{N}_jsprit{M}}
     * to avoid collisions between different iteration budgets.
     *
     * @return output directory path
     */
    public Path getOutputDirectory() {
        return paths.matsimRunDir(maxIterations, jspritIterations);
    }

    /**
     * Returns the output directory as a string.
     *
     * @return output directory string
     */
    public String getOutputDirectoryAsString() {
        return getOutputDirectory().toString();
    }

    /**
     * This run's preprocessing directory {@code hagrid-output/<runId>}. It does NOT move with
     * {@code HAGRID_OUTPUT_ROOT}, which is why {@code RunMetadataWriter} records it: an analysis
     * cannot derive it from the MATSim run dir.
     */
    public Path getPreprocessingRunDir() {
        return paths.runDir();
    }

    /** The input root {@code <pipelineRoot>/input} this run reads its study-area inputs from. */
    public Path getInputRoot() {
        return paths.inputRoot();
    }

    // === STUDY AREA ===

    /**
     * Returns the geographic study area for this scenario.
     *
     * @return study area
     */
    public StudyArea getStudyArea() {
        return studyArea;
    }

    // === VALIDATION ===

    /**
     * Validates that all required input files exist for this scenario and reports
     * the state of the output directory. Throws an exception if required inputs
     * are missing.
     */
    public void validateInputFiles() {
        List<String> missing = new ArrayList<>();

        checkFile(getConfigPath(), "Simulation config", missing);
        checkFile(getVehicleTypePath(), "Vehicle types", missing);
        checkFile(getCarNetworkPath(), "Car network", missing);
        checkFile(getBikeNetworkPath(), "Bike network", missing);
        checkFile(getNetworkChangeEventPath(), "Network change events", missing);
        checkFile(getFreightZonePath(), "Freight zone shapefile", missing);
        checkFile(getDeliveryCarrierPath(), "Delivery carriers", missing);
        checkFile(getSupplyCarrierPath(), "Supply carriers", missing);

        if (!missing.isEmpty()) {
            throw new IllegalStateException("Missing or stale required inputs:\n"
                    + String.join("\n", missing));
        }

        // Review 2026-10-02 #2 / audit RUN-01: MATSim deletes an existing output directory at
        // startup (deleteDirectoryIfExists) and the runId is only CONCEPT_date[_tag], so a spec
        // differing from a finished run only in seed/fleetSize/theta used to destroy it.
        // run_metadata.json is written after controler.run() returns, but runs finished before it
        // existed have none, so FinishedRunDetector also recognises output_plans, the last
        // iteration folder and the legacy marker. A crashed run (lower iteration only) restarts.
        FinishedRunDetector.requireFree(getOutputDirectory(), getMaxIterations(), overwriteCompletedRun);

        if (getOutputDirectory().toFile().exists()) {
            LOGGER.warn("Output directory already exists: {}", getOutputDirectory().toAbsolutePath());
            LOGGER.warn("Contents may be overwritten depending on MATSim settings such as OverwriteFileSetting.");
        } else {
            LOGGER.info("Output directory will be created: {}", getOutputDirectory().toAbsolutePath());
        }
    }

    /**
     * Verifies the existence of a file and records it as missing if not found.
     * <p>
     * Used by {@link #validateInputFiles()} to collect missing file messages.
     *
     * @param path    the file path to be checked
     * @param label   descriptive label for the file, used in log messages
     * @param missing list that collects descriptions of missing files
     */
    private void checkFile(Path path, String label, List<String> missing) {
        if (!path.toFile().exists()) {
            missing.add("Missing " + label + ": " + path.toAbsolutePath());
        }
    }
}
