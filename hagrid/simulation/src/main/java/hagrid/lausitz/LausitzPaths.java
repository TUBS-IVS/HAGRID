package hagrid.lausitz;

import hagrid.core.HagridPaths;
import hagrid.lausitz.drt.DrtInputsFingerprint;

import java.nio.file.Path;

/**
 * Lausitz-specific paths (DRT, rail, LMD freight), resolved on top of the study-neutral layout of
 * {@link HagridPaths} (root detection, input/output bases, run folder). Split out of
 * {@code HagridPaths} in the 2026-11 code-hygiene wave; every path resolves exactly as before
 * ({@code PathPinningTest}).
 */
public final class LausitzPaths {

    private final HagridPaths paths;

    public LausitzPaths(HagridPaths paths) {
        this.paths = paths;
    }

    private Path inputBase() {
        return paths.inputBase();
    }

    /** Run-ID prefix for unique filenames, e.g. "DRT_BASELINE_13052025_". */
    private String p() {
        return paths.runFilePrefix();
    }

    // =========================================================================
    // SHARED  (hagrid-output/shared/)
    // =========================================================================

    /** Machine-local jsprit result cache of the Lausitz LMD preprocessing (spec 2026-10-01). */
    public Path jspritCacheDir() { return paths.sharedDir().resolve("jsprit-cache"); }

    // =========================================================================
    // INPUTS  (study-area-scoped under inputBase)
    // =========================================================================

    /** DRT service-area shapefile (parameterised; defines the Hoyerswerda DRT zone). */
    public String drtServiceAreaShapefile() {
        return inputBase().resolve("drt").resolve("drt-service-area.shp").toString();
    }

    /** Raw Lausitz car network (before clipping to the DRT service area). */
    public String lausitzNetworkRaw() {
        return inputBase().resolve("network").resolve("lausitz-network.xml.gz").toString();
    }

    /** Raw 100 % matsim-lausitz passenger plans (before clipping to the service area). */
    public String passengerPlansRaw() {
        return inputBase().resolve("population").resolve("lausitz-100pct.plans.xml.gz").toString();
    }

    /** Native matsim-lausitz base config (scoring/activity-param source for DRT runs). */
    public String lausitzBaseConfig() {
        return inputBase().resolve("config").resolve("lausitz-v2024.2-100pct.config.xml").toString();
    }

    /** Staged native transit schedule (full: rail+bus+tram) before rail-filtering. */
    public String lausitzTransitScheduleRaw() {
        return inputBase().resolve("transit").resolve("lausitz-transitSchedule.xml.gz").toString();
    }

    /** Staged native transit vehicles (full) before rail-filtering. */
    public String lausitzTransitVehiclesRaw() {
        return inputBase().resolve("transit").resolve("lausitz-transitVehicles.xml.gz").toString();
    }

    /** Staged native passenger vehicle-types (car etc.) — enables modeVehicleTypesFromVehiclesData. */
    public String lausitzVehicleTypes() {
        return inputBase().resolve("vehicles").resolve("lausitz-vehicle-types.xml").toString();
    }

    /** Provider-tagged synthetic LMD depot CSV (one row per LSP). */
    public String lmdDepotCsv() {
        return inputBase().resolve("hubs").resolve("lmd-depots.csv").toString();
    }

    /** PANDA parcel-demand shapefile staged for the LMD baseline (date-named as exported). */
    public String lmdDemandShapefile() {
        return inputBase().resolve("demand")
                .resolve("hagrid_parcel_demand_2025-05-13_(Tuesday).shp").toString();
    }

    /** Lausitz freight van vehicle-types: ct_cep_size_s / _m / _l, all three offered to jsprit. */
    public String lmdVehicleTypes() {
        return inputBase().resolve("vehicles").resolve("lmd-vehicle-types.xml").toString();
    }

    // =========================================================================
    // RUN-SCOPED OUTPUTS  (require initializeRun)
    // =========================================================================

    /** Routed LMD carrier plans for this run (jsprit output). */
    public String lmdCarriersRouted() {
        return paths.carrierDir().resolve(p() + "lmd_carriers_routed.xml").toString();
    }

    /** Network clipped to the DRT service area with drt added as an allowed mode. */
    public String drtNetworkClipped() {
        return paths.runDir().resolve(p() + "drt_network.xml.gz").toString();
    }

    /** Passenger plans clipped to the DRT service area. */
    public String passengerPlansClipped() {
        return paths.runDir().resolve(p() + "drt_population.xml.gz").toString();
    }

    /** Generated DVRP fleet vehicles file for the DRT fleet. */
    public String drtFleetFile() {
        return paths.runDir().resolve(p() + "drt_fleet.xml.gz").toString();
    }

    /**
     * Fingerprint of the prepared DRT inputs above (parameters + raw-input identities),
     * written by the preprocessor and re-checked by {@code validateInputFiles()} so a run
     * cannot silently reuse artifacts prepared for a different fleet size / seat count /
     * noParcels setting — none of which appear in the run id.
     */
    public String drtInputsFingerprint() {
        return paths.runDir().resolve(p() + DrtInputsFingerprint.FILE_SUFFIX).toString();
    }

    /** Virtual DRT stops for passengers ({@code drtStops=virtual} only), a transit schedule of stop facilities. */
    public String drtStopsFile() {
        return paths.runDir().resolve(p() + "drt-stops.xml").toString();
    }

    /**
     * Coverage report of the virtual stops ({@code drtStops=virtual} only); outliers and gaps sit next to it
     * ({@code _outliers.csv}, {@code _gaps.csv}).
     */
    public String drtStopCoverageReport() {
        return paths.runDir().resolve(p() + "drt_stop_coverage.csv").toString();
    }

    /** Rail-only transit schedule for this run (bus + tram filtered out). */
    public String railScheduleFiltered() {
        return paths.runDir().resolve(p() + "rail-transitSchedule.xml.gz").toString();
    }

    /** Transit vehicles referenced by the rail-only schedule. */
    public String railTransitVehiclesFiltered() {
        return paths.runDir().resolve(p() + "rail-transitVehicles.xml.gz").toString();
    }
}
