package hagrid.hannover;

import com.fasterxml.jackson.databind.ObjectMapper;
import hagrid.core.HagridPaths;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Hannover-specific paths of the legacy pipeline and its MATSim simulation, resolved on top of
 * the study-neutral layout of {@link HagridPaths} (root detection, input/output bases, run
 * folder). Split out of {@code HagridPaths} in the 2026-11 code-hygiene wave; every path resolves
 * exactly as before ({@code PathPinningTest}).
 *
 * <p>The input file names the core {@code HagridConfig} derives (network, vehicle types, hubs,
 * parcel lockers, demand shapefile, routed carriers) stay in {@link HagridPaths}, because core
 * may not reference this package.</p>
 *
 * <p>Not Hannover-only in use: {@code HAGRIDSimulationConfig} calls
 * {@link #ensureSharedSimulationInputs()} for every run, Lausitz included, so removing that call
 * "because Lausitz does not need it" is a behaviour change, not a cleanup.</p>
 */
public final class HannoverPaths {

    private static final Logger LOGGER = LogManager.getLogger(HannoverPaths.class);

    private final HagridPaths paths;

    public HannoverPaths(HagridPaths paths) {
        this.paths = paths;
    }

    /** Run-ID prefix for unique filenames, e.g. "BASECASE_13052025_". */
    private String p() {
        return paths.runFilePrefix();
    }

    // =========================================================================
    // INPUTS  (input/<area>/)
    // =========================================================================

    /** Region shapefiles ({@code Region Hannover.shp}). */
    public Path geodataDir() { return paths.inputBase().resolve("geodata"); }

    // =========================================================================
    // SHARED SIMULATION INPUTS  (hagrid-output/shared/)
    // =========================================================================

    public Path runBikeNetwork() {
        return paths.networkOutputDir().resolve(p() + "cargobike_network.xml.gz");
    }

    /** Prefer the exact graph used by Step A. Older runs can use their external or shared input. */
    public String cargobikeNetworkFile() {
        if (paths.getRunId() != null && Files.isRegularFile(runBikeNetwork())) {
            return runBikeNetwork().toString();
        }
        if (paths.getRunId() != null) {
            Path manifest = paths.runDir().resolve("scenario.json");
            if (Files.isRegularFile(manifest)) {
                try {
                    var network = new ObjectMapper().readTree(manifest.toFile()).path("network");
                    if (network.hasNonNull("bicycle") || network.path("bikeSpeedKmh").size() > 0) {
                        throw new IllegalStateException("Missing prepared bike network " + runBikeNetwork());
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException("Cannot read " + manifest, e);
                }
            }
        }
        String override = System.getProperty("hagrid.network.cargobike");
        if (override != null) return override;
        Path input = paths.networkInputDir().resolve("cargobike_network_zones_MH_V3_clean.xml.gz");
        return Files.isRegularFile(input)
                ? input.toString() : paths.sharedDir().resolve("cargobike_network.xml.gz").toString();
    }
    public String zoneShapefile() { return sharedZonesDir().resolve("RH_useful__zone.shp").toString(); }
    public String matsimConfigFile() { return paths.sharedDir().resolve("sim-config.xml").toString(); }

    /** Zone shapefile directory under shared. */
    public Path sharedZonesDir() { return paths.sharedDir().resolve("zones"); }

    /** Shared network change events (same for all runs). */
    public String sharedNetworkChangeEvents() { return paths.sharedDir().resolve("network_change_events.xml.gz").toString(); }

    /** A reduced run must never fall back to changes for links outside its network. */
    public String networkChangeEvents() {
        return paths.getRunId() != null && Files.exists(networkReductionManifest())
                ? reducedChangeEvents().toString() : sharedNetworkChangeEvents();
    }

    public Path networkReductionManifest() {
        return paths.networkOutputDir().resolve("network-reduction.json");
    }

    public Path reducedChangeEvents() {
        return paths.networkOutputDir().resolve(p() + "network_change_events.xml.gz");
    }

    // =========================================================================
    // RUN OUTPUTS  (hagrid-output/{RUN_ID}/)
    // =========================================================================

    // --- Carriers ---
    public String deliveryCarriersUnrouted() { return paths.carrierDir().resolve(p() + "delivery_carriers_unrouted.xml").toString(); }
    public String deliveryCarriersMerged()   { return paths.carrierDir().resolve(p() + "delivery_carriers_merged.xml").toString(); }
    public String supplyCarriersUnrouted()   { return paths.carrierDir().resolve(p() + "supply_carriers_unrouted.xml").toString(); }
    public String supplyCarriersSplitUnrouted() { return paths.carrierDir().resolve(p() + "supply_carriers_split_unrouted.xml").toString(); }
    public String carrierPlansCombined()     { return paths.carrierDir().resolve(p() + "carrier_plans_combined.xml").toString(); }

    // --- Vehicles ---
    public String vehicleTypesOutput() { return paths.vehicleOutputDir().resolve(p() + "vehicle_types.xml").toString(); }

    // --- Network ---
    public String networkFiltered() { return paths.networkOutputDir().resolve(p() + "network_filtered.xml.gz").toString(); }

    // --- Routing ---
    public String routingMetrics() { return paths.routingDir().resolve(p() + "routing_metrics.csv").toString(); }
    public String routingStatus()  { return paths.routingDir().resolve(p() + "routing_status.csv").toString(); }

    // --- Demand / Clustering ---
    public Path clusteringDir() { return paths.demandOutputDir().resolve("clustering"); }

    // --- Summary ---
    public String scenarioSummary() { return paths.summaryDir().resolve(p() + "scenario_summary.txt").toString(); }
    public String carrierRoutingCsv() { return paths.summaryDir().resolve(p() + "carrier_routing_detail.csv").toString(); }

    // =========================================================================
    // DIRECTORY CREATION
    // =========================================================================

    /**
     * Create all output directories for the current run.
     * Also ensures the shared simulation directory exists and copies
     * static simulation input files (config, networks, zones) there.
     * Call this once after {@link HagridPaths#initializeRun(String)}.
     */
    public void createOutputDirectories() throws IOException {
        Path runDir = paths.runDir();
        // Run-specific directories
        Files.createDirectories(paths.carrierDir());
        Files.createDirectories(paths.vehicleOutputDir());
        Files.createDirectories(paths.networkOutputDir());
        Files.createDirectories(paths.routingDir());
        Files.createDirectories(clusteringDir());
        Files.createDirectories(paths.summaryDir());
        Files.createDirectories(paths.cacheDir());
        Files.createDirectories(paths.logDir());
        LOGGER.info("Created output directories under: {}", runDir);

        // Shared simulation inputs (only copied once, idempotent)
        copySharedSimulationInputs();
    }

    /**
     * Ensures that the shared simulation input directory ({@code hagrid-output/shared/})
     * is populated with all static files needed for MATSim runs.
     * <p>
     * Safe to call multiple times — only copies files that are not yet present.
     * Can be called from both the pipeline ({@link #createOutputDirectories()})
     * and the simulation runner ({@link hagrid.core.simulation.HAGRIDSimulationConfig}).
     *
     * @throws IOException if any file-system operation fails
     */
    public void ensureSharedSimulationInputs() throws IOException {
        copySharedSimulationInputs();
    }

    /**
     * Copies static simulation input files into {@code hagrid-output/shared/}.
     * <p>These files are the same for ALL simulation runs and don't change
     * between scenarios or dates:</p>
     * <ul>
     *   <li>{@code sim-config.xml} — MATSim base configuration (from input/&lt;area&gt;/config/)</li>
     *   <li>{@code network_change_events.xml.gz} — Time-dependent link speed changes (from input/&lt;area&gt;/network/)</li>
     *   <li>{@code zones/RH_useful__zone.*} — Freight zone shapefile (from input/&lt;area&gt;/network/)</li>
     * </ul>
     * <p>Files are only copied if missing. Existing files are not overwritten.</p>
     */
    private void copySharedSimulationInputs() throws IOException {
        Path sharedDir = paths.sharedDir();
        Files.createDirectories(sharedDir);
        Files.createDirectories(sharedZonesDir());

        // Source locations (all files now live in input/<area>/)
        Path configInputDir = paths.inputBase().resolve("config");
        Path networkInputDir = paths.inputBase().resolve("network");

        // 1) sim-config.xml
        copyIfMissing(configInputDir.resolve("sim-config.xml"),
                      sharedDir.resolve("sim-config.xml"), "sim-config.xml");

        // 2) Network change events
        copyIfMissing(networkInputDir.resolve("car_network_filtered_V2_change_events.xml.gz"),
                      sharedDir.resolve("network_change_events.xml.gz"), "network change events");

        // 3) Zone shapefile (all parts: .shp, .dbf, .shx, .prj, .cpg, .ctf)
        //    Sources on disk may be upper-case; destinations use lower-case.
        String[][] zonePairs = {
            { ".SHP", ".shp" }, { ".DBF", ".dbf" }, { ".SHX", ".shx" },
            { ".PRJ", ".prj" }, { ".CPG", ".cpg" }, { ".CTF", ".ctf" }
        };
        String zoneBase = "RH_useful__zone";
        for (String[] pair : zonePairs) {
            Path src = networkInputDir.resolve(zoneBase + pair[0]);
            Path dst = sharedZonesDir().resolve(zoneBase + pair[1]);
            if (Files.exists(src)) {
                copyIfMissing(src, dst, "zone " + pair[1]);
            }
        }

        LOGGER.info("Shared simulation inputs ready at: {}", sharedDir.toAbsolutePath());
    }

    /**
     * Copy a file only if the destination does not yet exist. An existing copy is never
     * refreshed -- refreshing would change which input a run reads -- but a copy whose content
     * differs from its source is now reported instead of silently outliving the input change.
     */
    static void copyIfMissing(Path source, Path destination, String label) throws IOException {
        if (Files.exists(destination)) {
            if (Files.exists(source) && Files.mismatch(source, destination) != -1L) {
                LOGGER.warn("[shared] {} differs from its source {} - the existing copy {} is KEPT"
                                + " (shared/ inputs are never refreshed); delete it to pick up the source",
                        label, source, destination.toAbsolutePath());
            } else {
                LOGGER.debug("[shared] {} already exists, skipping", label);
            }
            return;
        }
        if (!Files.exists(source)) {
            LOGGER.warn("[shared] Source for {} not found: {} — skipping", label, source);
            return;
        }
        Files.copy(source, destination, StandardCopyOption.COPY_ATTRIBUTES);
        LOGGER.info("[shared] Copied {} → {}", label, destination.toAbsolutePath());
    }
}
