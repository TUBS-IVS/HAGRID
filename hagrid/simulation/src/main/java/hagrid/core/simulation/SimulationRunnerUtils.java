package hagrid.core.simulation;

import hagrid.core.HagridConfig;
import hagrid.core.HagridPaths;
import hagrid.core.util.StudyArea;
import hagrid.hannover.analysis.CarrierXmlParser;
import hagrid.hannover.analysis.CarrierXmlParser.ParsedCarrier;
import hagrid.hannover.analysis.DashboardGenerator;
import hagrid.hannover.analysis.FreightEventHandler;
import hagrid.lausitz.simulation.DrtScenarioBuilder;
import hagrid.lausitz.simulation.KpiDashboardTrigger;
import hagrid.lausitz.simulation.RunMetadataWriter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.geotools.api.feature.simple.SimpleFeature;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.events.MatsimEventsReader;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.MatsimNetworkReader;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.utils.gis.GeoFileReader;
import org.matsim.freight.carriers.controller.CarrierModule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Shared utility methods for running HAGRID simulations and generating
 * analysis dashboards afterwards.
 * <p>
 * Extracted from the old monolithic {@code HAGRIDSimulationRunner} so that
 * the runner class itself stays clean and declarative.
 */
public final class SimulationRunnerUtils {

    /**
     * Lazy holder: the Logger must NOT be created in this class's static initialiser. The runner calls
     * {@link #initLogging()} from its own static block, which class-initialises this class first; an eager
     * static Logger would configure Log4j2 before {@code hagrid.log.dir} is set, so the main log would
     * ignore {@code hagrid.log.dir} / HAGRID_OUTPUT_ROOT and land in the log4j2.xml default.
     */
    private static final class LogHolder {
        static final Logger LOG = LogManager.getLogger(SimulationRunnerUtils.class);
    }

    private static Logger log() { return LogHolder.LOG; }

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;

    private SimulationRunnerUtils() {} // utility class

    // ====================================================================
    // Bootstrap & logging
    // ====================================================================

    /**
     * Sets {@code hagrid.log.dir} to {@code hagrid-matsim-output/logs/} so that
     * Log4j2 bootstrap logs land inside the MATSim output tree instead of
     * creating a stale top-level {@code hagrid-output/} folder.
     * <p>
     * <b>Must be called before any Log4j2 Logger is obtained</b> (i.e. from a
     * {@code static} initializer in the main class).
     */
    public static void initLogging() {
        if (System.getProperty(LOG_DIR_PROPERTY) == null) {
            Path intendedLogDir = null;
            String intendedText = null;   // what the folder was meant to be, also when Path.of itself throws
            try {
                // Only the compile-time constants are read here (javac inlines them, so HagridPaths is
                // not class-initialised): HagridPaths has a static Logger, and no Log4j2 Logger may
                // exist before hagrid.log.dir is set. Same precedence/blank rule as
                // HagridPaths.resolveMatsimOutputBase: property beats env, blank = unset.
                String outRoot = System.getProperty(HagridPaths.OUTPUT_ROOT_PROPERTY);
                if (outRoot == null || outRoot.isBlank()) outRoot = System.getenv(HagridPaths.OUTPUT_ROOT_ENV);
                intendedText = (outRoot == null || outRoot.isBlank()) ? "hagrid-matsim-output/logs"
                        : outRoot.strip() + "/logs";
                intendedLogDir = (outRoot == null || outRoot.isBlank())
                        ? Path.of("hagrid-matsim-output", "logs")
                        : Path.of(outRoot.strip(), "logs");
                Files.createDirectories(intendedLogDir);
                setOwnLogDir(intendedLogDir);
            } catch (Exception e) {
                // No logger is usable yet (Log4j2 must not be initialised before hagrid.log.dir is set),
                // so report on stderr; log4j2.xml's default folder then applies.
                System.err.println("HAGRID: cannot create log folder "
                        + (intendedLogDir != null ? intendedLogDir : "'" + intendedText + "'")
                        + " (" + e + "); falling back to the log4j2.xml default");
            }
        }
    }

    private static final String LOG_DIR_PROPERTY = "hagrid.log.dir";

    /**
     * The last value THIS class wrote into {@code hagrid.log.dir}. Anything else found in the
     * property was set from outside (a {@code -D} flag) and is respected. Tracking our own
     * value, instead of a one-shot "was it set at startup" flag, keeps the second scenario of
     * a multi-scenario JVM from mistaking the first run's directory for an explicit choice.
     */
    private static volatile String ownLogDir;

    private static void setOwnLogDir(Path logDir) {
        ownLogDir = logDir.toAbsolutePath().toString();
        System.setProperty(LOG_DIR_PROPERTY, ownLogDir);
    }

    // ====================================================================
    // Console banners
    // ====================================================================

    /** Prints the startup banner to the log. */
    public static void printStartBanner() {
        log().info("═══════════════════════════════════════════════");
        log().info("  HAGRID Simulation Runner");
        log().info("═══════════════════════════════════════════════");
    }

    /** Prints the completion banner to the log. */
    public static void printEndBanner() {
        log().info("═══════════════════════════════════════════════");
        log().info("  All done.");
        log().info("═══════════════════════════════════════════════");
    }

    // ====================================================================
    // Argument parsing
    // ====================================================================

    /**
     * Parses a single scenario specification of the form
     * {@code concept=...,date=...,maxIter=...,jspritIter=...,writeDashboard=true}.
     *
     * <p>Comma is both the delimiter BETWEEN {@code key=value} tokens and, for the two
     * multi-value keys {@code openDepots} (district-based depot assignment, spec 2026-08-17, e.g.
     * {@code openDepots=wittichenau,hoy_sued,doergenhausen}) and {@code freightWindows}
     * (dispatch windows, e.g. {@code freightWindows=07:00-13:00,16:45-18:30}), the delimiter
     * WITHIN its value - there is no escaping mechanism. A token with no {@code =} is therefore
     * accepted ONLY when the immediately preceding key was one of those two: it is then a
     * continuation of that value and is re-joined with a comma. Deliberately narrow:
     * for every OTHER key a bare token is still rejected with {@code "Invalid token: ..."}, the
     * same as before this key existed - otherwise a stray token after e.g. {@code tag=...} would
     * be silently absorbed into that key's value (a mangled run-directory name with no error),
     * or after {@code concept=...} would silently corrupt the concept string instead of failing
     * the enum lookup loudly.</p>
     *
     * @param spec comma-separated key=value string
     * @return parsed configuration
     */
    /** Keys whose VALUE may itself contain commas, so a bare token continues them. */
    private static final java.util.Set<String> MULTI_VALUE_KEYS =
            java.util.Set.of("openDepots", "freightWindows");

    /**
     * Every key {@link #parseScenario} reads, plus {@code writeDashboard}, which
     * {@link #extractDashboardFlags} reads from the raw spec. Anything else is rejected (review
     * 2026-10-02 #11): a key outside this set used to be dropped silently, so a typo such as
     * {@code budgetMdoe=selfref} ran the default with nothing but a log line to show for it. A key
     * added to parseScenario without being added here fails loudly on first use, never silently.
     */
    static final java.util.Set<String> KNOWN_KEYS = java.util.Set.of(
            "concept", "date", "tag", "maxIter", "jspritIter", "zoneCaching", "zoneThreshold",
            "uTurnPenalty", "studyArea", "fleetSize", "freight", "kpiDashboard", "chiThreshold",
            "noParcels", "seed", "idleThreshold", "maxTourDuration", "openDepots",
            "maxJobsPerDistrict", "maxConcurrentFreight", "freightWindows", "budgetMode",
            "budgetSmoothing", "budgetHeadroom", "budgetUrgencyLeadS", "overwrite",
            "writeDashboard", "drtThreads", "incomeDependentMoney", "rideCongested",
            "accessEgressNative", "ptBus", "drtFare", "drtFareBSurchargeEur", "drtAscOffset",
            "parcelFareExempt", "paxStopTimes", "drtMaxDetourAlpha", "drtMaxAbsoluteDetourS",
            "drtMaxPickupDelayS", "drtRequestOpen", "drtLastPickup", "drtStops", "drtPaxMaxWalkM",
            "chiGateForm", "depotLoading", "modularDispatch", "backgroundTraffic", "drtOff",
            "fixFreezeLinks", "rebalancingDepotZones", "drtEnforceRideCap", "tourFoldCeilingS",
            "tourFoldBudgetS", "parcelSubmitOrder");

    /**
     * Keys that act on the DRT fleet, its optimiser or its fares only. With {@code drtOff=true} there is no
     * DRT, so each of them is rejected when present (any value, the default included) instead of being
     * recorded without effect. {@code fleetSize} is handled separately (0 is allowed, it is the drtOff default).
     */
    static final java.util.List<String> DRT_ONLY_KEYS = java.util.List.of(
            "drtThreads", "drtFare", "drtFareBSurchargeEur", "drtAscOffset", "parcelFareExempt", "paxStopTimes",
            "drtMaxDetourAlpha", "drtMaxAbsoluteDetourS", "drtMaxPickupDelayS", "drtRequestOpen", "drtLastPickup",
            "drtStops", "drtPaxMaxWalkM", "rebalancingDepotZones", "drtEnforceRideCap");

    /**
     * The passenger-side switch modules of a DRT run, added right after
     * {@code DrtConfigComposer.installModules} (before any arm module such as {@code SharedUseModule}).
     * Package-private seam so a test can check what {@code runSimulation} adds.
     * <ul>
     *   <li>{@code paxStopTimes} (spec 2026-11-17 section 4.4): legacy adds nothing (native 60 s
     *       stops); 1c takes the setting in {@code SharedUseModule}, which binds its own stop times.</li>
     *   <li>{@code drtMaxDetourAlpha} / {@code drtMaxAbsoluteDetourS} (section 4.12), every arm: off
     *       adds nothing (native chooser, default set for every request); on binds the per-person
     *       chooser ({@code parcel_} -> default set, others -> the 'passenger' set that
     *       {@code DrtScenarioBuilder} added, which also carries {@code drtMaxPickupDelayS}).
     *       {@code SharedUseModule} does not bind this key.</li>
     *   <li>{@code drtRequestOpen} / {@code drtLastPickup} (section 7.2), every arm: off adds nothing;
     *       on adds the {@code ServiceWindowModule} (mode-choice guard, last-pickup cap, window
     *       validator, feeder routing guard) after the chooser, so its route-constraints calculator
     *       wraps whichever chooser is bound. {@code window} is {@code ServiceWindow.forRun(cfg)}.</li>
     *   <li>{@code drtStops} (sections 4.3, 4.7), every arm: door adds nothing; virtual adds
     *       {@code PersonTypeDrtRoutingModule.Module} (virtual-stop finder for passengers, door-to-door
     *       leg for parcels). Its routing binding and the window's are composed by {@code DrtRoutingChain}
     *       (window outside, person-type split inside) whichever comes first.</li>
     *   <li>{@code drtEnforceRideCap} (task DC), every arm: off adds nothing; on adds the
     *       {@code RideCapModule} (QSim overrides of the modal {@code CostCalculationStrategy} and
     *       {@code VehicleDataEntryFactoryImpl}, the two keys base, 1c and 1d all resolve).</li>
     * </ul>
     */
    static void installPassengerSwitchModules(org.matsim.core.config.Config config,
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
            HAGRIDSimulationConfig cfg, boolean sharedUse, hagrid.lausitz.drt.ServiceWindow window) {
        if (window.isOn() != cfg.isServiceWindowOn()) {
            throw new IllegalArgumentException("service window " + window + " does not belong to drtLastPickup="
                    + cfg.getDrtLastPickupS());
        }
        if (!sharedUse) {
            hagrid.lausitz.drt.DrtConfigComposer.installPaxStopTimes(addOverridingModule,
                    hagrid.lausitz.drt.PaxStopTimes.fromKey(cfg.getPaxStopTimes()));
        }
        hagrid.lausitz.drt.DrtConfigComposer.installPassengerDetourLimit(config, addOverridingModule,
                cfg.getDrtMaxDetourAlpha(), cfg.getDrtMaxAbsoluteDetourS());
        hagrid.lausitz.drt.DrtConfigComposer.installDrtStops(config, addOverridingModule,
                hagrid.lausitz.drt.stops.DrtStops.fromKey(cfg.getDrtStops()));
        hagrid.lausitz.drt.DrtConfigComposer.installServiceWindow(config, addOverridingModule, window);
        hagrid.lausitz.drt.DrtConfigComposer.installRideCap(config, addOverridingModule, cfg.isDrtEnforceRideCap());
    }

    /**
     * Every DRT arm with a fleet, no runner key: the sparse-reset detour path search
     * ({@code hagrid.lausitz.drt.SparsePathSearchModule}, same results as MATSim's native search) unless the
     * system property {@code hagrid.drt.nativePathSearch=true} asks for the native one. Which of the two the run
     * uses is recorded in {@code cfg} for {@code run_metadata.json} ({@code drt_path_search}). A seam of its own,
     * apart from {@link #installPassengerSwitchModules}: that one adds nothing without keys.
     */
    static void installPathSearch(org.matsim.core.config.Config config,
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
            HAGRIDSimulationConfig cfg) {
        int modes = hagrid.lausitz.drt.DrtConfigComposer.installSparsePathSearch(config, addOverridingModule);
        cfg.setDrtPathSearch(modes > 0 ? "sparse" : "native");
    }

    /** As the 5-arg seam with the operating window off ({@code drtLastPickup} default). */
    static void installPassengerSwitchModules(org.matsim.core.config.Config config,
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
            HAGRIDSimulationConfig cfg, boolean sharedUse) {
        installPassengerSwitchModules(config, addOverridingModule, cfg, sharedUse, hagrid.lausitz.drt.ServiceWindow.OFF);
    }

    /**
     * The 1c {@code SharedUseModule} of a drt_shareduse run with its runner keys: {@code chiThreshold},
     * {@code paxStopTimes}, {@code chiGateForm} and {@code depotLoading} (spec 2026-11-17 sections 4.4,
     * 4.13). A seam so a test can check that every key reaches the module.
     */
    static hagrid.lausitz.shareduse.SharedUseModule sharedUseModule(
            org.matsim.contrib.drt.run.DrtConfigGroup drtCfg, HAGRIDSimulationConfig cfg) {
        return new hagrid.lausitz.shareduse.SharedUseModule(drtCfg, cfg.getChiThreshold(),
                hagrid.lausitz.drt.PaxStopTimes.fromKey(cfg.getPaxStopTimes()),
                hagrid.lausitz.shareduse.ChiGateForm.fromKey(cfg.getChiGateForm()),
                hagrid.lausitz.shareduse.DepotLoading.fromKey(cfg.getDepotLoading()));
    }

    /**
     * The 1d {@code ModularDispatchModule} of a drt_modular run with its runner keys (idle gate, cap,
     * windows, budget, {@code modularDispatch}). A seam so a test can check that every key reaches the
     * module.
     */
    static hagrid.lausitz.modular.ModularDispatchModule modularDispatchModule(
            org.matsim.contrib.drt.run.DrtConfigGroup drtCfg,
            java.util.List<hagrid.lausitz.modular.ModularFreightTour> tours, HAGRIDSimulationConfig cfg,
            hagrid.lausitz.modular.ModularPlanStats planStats) {
        return new hagrid.lausitz.modular.ModularDispatchModule(
                drtCfg, tours, cfg.getIdleThreshold(), cfg.getMaxConcurrentFreight(),
                cfg.getFreightWindows(), cfg.getBudgetMode(), cfg.getBudgetSmoothing(),
                cfg.getBudgetHeadroom(), cfg.getBudgetUrgencyLeadS(),
                hagrid.lausitz.modular.ModularDispatchMode.fromKey(cfg.getModularDispatch()), planStats);
    }

    private static String unknownKeyMessage(String key) {
        for (String known : KNOWN_KEYS) {
            if (known.equalsIgnoreCase(key)) {
                return "Unknown key '" + key + "' - did you mean '" + known + "'? Keys are"
                        + " case-sensitive, and an unknown one used to be ignored silently.";
            }
        }
        return "Unknown key '" + key + "' - it would have been ignored silently and the run would"
                + " have used the default. Known keys: " + new java.util.TreeSet<>(KNOWN_KEYS);
    }

    public static HAGRIDSimulationConfig parseScenario(String spec) {
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("Empty scenario specification");
        }

        Map<String, String> map = new LinkedHashMap<>();
        String lastKey = null;
        for (String token : spec.split(",")) {
            if (!token.contains("=")) {
                // Only openDepots and freightWindows are multi-value keys - narrowed here
                // (not "any bare token continues the previous key") so a typo after an unrelated
                // key still fails loudly instead of being silently absorbed (review Important 1).
                if (lastKey == null || !MULTI_VALUE_KEYS.contains(lastKey) || token.isBlank()) {
                    throw new IllegalArgumentException("Invalid token: " + token);
                }
                map.put(lastKey, map.get(lastKey) + "," + token.trim());
                continue;
            }
            String[] kv = token.split("=", 2);
            if (kv.length != 2 || kv[0].isBlank() || kv[1].isBlank()) {
                throw new IllegalArgumentException("Invalid token: " + token);
            }
            lastKey = kv[0].trim();
            if (!KNOWN_KEYS.contains(lastKey)) {
                throw new IllegalArgumentException(unknownKeyMessage(lastKey));
            }
            if (map.containsKey(lastKey)) {
                // Review 2026-10-02 #11: the later value used to win silently. One comparison
                // rested on a .bat whose BASE variable already carried fleetSize.
                throw new IllegalArgumentException("Key '" + lastKey + "' is set twice ('"
                        + map.get(lastKey) + "' and '" + kv[1].trim() + "') - the later value"
                        + " used to win silently. Set it once.");
            }
            map.put(lastKey, kv[1].trim());
        }

        String concept = require(map, "concept");
        // Empty for a concept that names no Scenario constant (warned about below, kept accepted).
        Optional<HagridConfig.Scenario> parsedConcept = HagridConfig.Scenario.tryParse(concept);
        LocalDate date;
        try {
            date = LocalDate.parse(require(map, "date"), DATE_FMT);
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Invalid date (use yyyy-MM-dd): " + map.get("date"), ex);
        }

        // Control arm without DRT (spec 2026-11-17 section 4.11, Teilplan C task C9). Checked before every other
        // key, so a DRT-only key fails with the drtOff message, not with its own value check.
        boolean drtOff = bool(map.getOrDefault("drtOff", "false"), "drtOff");
        if (drtOff) {
            boolean baseline = parsedConcept.map(s -> s == HagridConfig.Scenario.DRT_BASELINE).orElse(false);
            if (!baseline) {
                throw new IllegalArgumentException("drtOff=true is only valid with concept=drt_baseline (the control"
                        + " arm 'same scenario, no DRT'), not with concept '" + concept + "'.");
            }
            if (map.getOrDefault("tag", "").isBlank()) {
                throw new IllegalArgumentException("drtOff=true requires a non-blank tag: the run id is"
                        + " CONCEPT_date[_tag], so without one the control run would take the DRT Baseline's run id"
                        + " and output directory (e.g. tag=nodrt).");
            }
            for (String key : DRT_ONLY_KEYS) {
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException(key + "=" + map.get(key) + " has no effect with drtOff=true:"
                            + " the control run has no DRT fleet, optimiser or DRT fare. Remove the key.");
                }
            }
        }

        int maxIter      = nonNegInt(map.getOrDefault("maxIter", "150"), "maxIter");
        int jspritIter   = positiveInt(map.getOrDefault("jspritIter", "100"), "jspritIter");
        boolean zoneCaching = bool(map.getOrDefault("zoneCaching", "false"), "zoneCaching");
        double zoneThreshold = map.containsKey("zoneThreshold")
                ? nonNegDouble(map.get("zoneThreshold"), "zoneThreshold")
                : (zoneCaching ? 1500.0 : 0.0);
        double uTurnPenaltyCost = nonNegDouble(map.getOrDefault("uTurnPenalty", "1.0"), "uTurnPenalty");
        String tag = map.getOrDefault("tag", "").trim();

        StudyArea studyArea = StudyArea.valueOf(
                map.getOrDefault("studyArea", "HANNOVER").trim().toUpperCase());
        // fleetSize 0 only with drtOff (its default there); drtOff with a fleet > 0 is rejected.
        int fleetSize = nonNegInt(map.getOrDefault("fleetSize", drtOff ? "0" : "50"), "fleetSize");
        if (drtOff && fleetSize != 0) {
            throw new IllegalArgumentException("fleetSize=" + fleetSize + " has no effect with drtOff=true: the"
                    + " control run has no DRT fleet. Remove the key (or set fleetSize=0).");
        }
        if (!drtOff && fleetSize == 0) {
            throw new IllegalArgumentException("fleetSize must be positive: 0. A run without DRT is the control arm"
                    + " drtOff=true (concept=drt_baseline), which writes no fleet file.");
        }
        // DrtConfigGroup.numberOfThreads. Default 12 = what production got on a 12-core-capped JVM
        // (MATSim's own default is the machine's core count, which made runs machine-dependent).
        int drtThreads = positiveInt(map.getOrDefault("drtThreads",
                Integer.toString(HAGRIDSimulationConfig.DEFAULT_DRT_THREADS)), "drtThreads");
        // Model-fidelity switch DRT-02 (spec 2026-11-17): income-dependent marginal utility of
        // money with the native reference income. Default false = the state before the key.
        boolean incomeDependentMoney = bool(map.getOrDefault("incomeDependentMoney", "false"),
                "incomeDependentMoney");
        // Model-fidelity switch DRT-03 (spec 2026-11-17): ride routed on the congested car travel
        // time and with the car travel disutility. Default false = the state before the key.
        boolean rideCongested = bool(map.getOrDefault("rideCongested", "false"), "rideCongested");
        // Model-fidelity switch DRT-04 (spec 2026-11-17): network modes with walk access/egress
        // legs (accessEgressModeToLink). Default false = the state before the key (none).
        boolean accessEgressNative = bool(map.getOrDefault("accessEgressNative", "false"),
                "accessEgressNative");
        // Model-fidelity switch PT-01 (spec 2026-11-17 section 4.1): bus routes in the DRT service
        // area, DRT feeder to rail stops only. Default false = the state before the key (rail only).
        boolean ptBus = bool(map.getOrDefault("ptBus", "false"), "ptBus");
        // Lausitz v2 fares (spec 2026-11-17 section 4.2, KPI-04). Defaults = the state before the
        // keys: DRT priced like pt by the native PtAndDrtFareModule, drt ASC = pt ASC, parcel
        // agents pay. The surcharge only acts with drtFare=B, so setting it otherwise is rejected.
        String drtFare = hagrid.lausitz.drt.fare.DrtFareSettings.Tariff.fromKey(
                map.getOrDefault("drtFare", "pt")).key();
        double drtFareBSurchargeEur = finiteNonNegDouble(map.getOrDefault("drtFareBSurchargeEur",
                Double.toString(hagrid.lausitz.drt.fare.DrtFareSettings.DEFAULT_SURCHARGE_B_EUR)),
                "drtFareBSurchargeEur");
        if (map.containsKey("drtFareBSurchargeEur") && !drtFare.equals("B")) {
            throw new IllegalArgumentException("drtFareBSurchargeEur has no effect with drtFare="
                    + drtFare + ": the surcharge is charged by tariff B only (drtFare=B). Remove the key.");
        }
        double drtAscOffset = anyDouble(map.getOrDefault("drtAscOffset", "0.0"), "drtAscOffset");
        if (Double.isInfinite(drtAscOffset)) {
            throw new IllegalArgumentException("drtAscOffset must be finite: " + drtAscOffset);
        }
        boolean parcelFareExempt = bool(map.getOrDefault("parcelFareExempt", "false"), "parcelFareExempt");
        // Passenger stop times (spec 2026-11-17 section 4.4). Default legacy = the state before the
        // key: one native stop duration of 60 s, 1c floors every stop at 60 s.
        String paxStopTimes = hagrid.lausitz.drt.PaxStopTimes.fromKey(
                map.getOrDefault("paxStopTimes", "legacy")).key();
        // Passenger detour limit (spec 2026-11-17 section 4.12). Default 0/0 = the state before the
        // keys: one default constraint set for every request, no detour bound.
        double drtMaxDetourAlpha = finiteNonNegDouble(map.getOrDefault("drtMaxDetourAlpha", "0"),
                "drtMaxDetourAlpha");
        double drtMaxAbsoluteDetourS = finiteNonNegDouble(map.getOrDefault("drtMaxAbsoluteDetourS", "0"),
                "drtMaxAbsoluteDetourS");
        hagrid.lausitz.drt.DrtConfigComposer.checkPassengerDetourLimit(drtMaxDetourAlpha, drtMaxAbsoluteDetourS);
        // Pickup-delay bound of the passenger set (section 4.12, B5 fix round). Absent = +Infinity =
        // the native default, the state before the key; a value needs a passenger set (drtMaxDetourAlpha
        // or drtMaxAbsoluteDetourS on).
        double drtMaxPickupDelayS = map.containsKey("drtMaxPickupDelayS")
                ? finiteNonNegDouble(map.get("drtMaxPickupDelayS"), "drtMaxPickupDelayS")
                : hagrid.lausitz.drt.DrtConfigComposer.PICKUP_DELAY_OFF;
        hagrid.lausitz.drt.DrtConfigComposer.checkPassengerPickupDelay(drtMaxDetourAlpha, drtMaxAbsoluteDetourS,
                drtMaxPickupDelayS);
        // DRT operating window (spec 2026-11-17 section 7.2). Defaults 0 / 86400 = the state before the
        // keys: service 00-24 h, homing from 22:30. drtLastPickup below 86400 switches the window on.
        double drtRequestOpen = finiteNonNegDouble(map.getOrDefault("drtRequestOpen", "0"), "drtRequestOpen");
        double drtLastPickup = finiteNonNegDouble(map.getOrDefault("drtLastPickup",
                Double.toString(hagrid.lausitz.drt.ServiceWindow.DAY_END_S)), "drtLastPickup");
        hagrid.lausitz.drt.ServiceWindow.checkKeys(concept, drtRequestOpen, drtLastPickup);
        // DRT stops (spec 2026-11-17 sections 4.3, 4.7). Default door = the state before the keys: the native
        // service-area stops for passengers and parcels alike. virtual needs drtPaxMaxWalkM; door takes none.
        String drtStops = hagrid.lausitz.drt.stops.DrtStops.fromKey(map.getOrDefault("drtStops", "door")).key();
        double drtPaxMaxWalkM = map.containsKey("drtPaxMaxWalkM")
                ? finiteNonNegDouble(map.get("drtPaxMaxWalkM"), "drtPaxMaxWalkM")
                : hagrid.lausitz.drt.stops.DrtStops.PAX_MAX_WALK_UNSET;
        hagrid.lausitz.drt.stops.DrtStops.checkKeys(drtStops, drtPaxMaxWalkM);
        // 1c chi gate and depot loading (spec 2026-11-17 section 4.13 SU-01, SU-03). Defaults legs / parallel
        // = the state before the keys; drt_shareduse only (checked below).
        String chiGateForm = hagrid.lausitz.shareduse.ChiGateForm.fromKey(
                map.getOrDefault("chiGateForm", "legs")).key();
        String depotLoading = hagrid.lausitz.shareduse.DepotLoading.fromKey(
                map.getOrDefault("depotLoading", "parallel")).key();
        // 1d candidate and expiry rule (spec 2026-11-17 section 4.8/10, audit MOD-01). Default legacy =
        // the state before the key; drt_modular only (checked below).
        String modularDispatch = hagrid.lausitz.modular.ModularDispatchMode.fromKey(
                map.getOrDefault("modularDispatch", "legacy")).key();
        // Background traffic (spec 2026-11-17 section 4.10, Teilplan C task C3): the C2 output directory.
        // Absent (default) = off, the state before the key: time-invariant network, free-flow B6 bounds.
        String backgroundTraffic = map.getOrDefault("backgroundTraffic", "").trim();
        // QSim freeze links (Teilplan C task C10b, user decision D1 = A): lengthen, at network load, the car links on
        // which the kinematic-waves inflow accumulator freezes. Default false = the state before the key.
        boolean fixFreezeLinks = bool(map.getOrDefault("fixFreezeLinks", "false"), "fixFreezeLinks");
        // Rebalancing zones for depots outside the service area (task B8b, user decision 2026-11-24 option A): the
        // cells of the depot links join the rebalancing zones. Default false = the state before the key.
        boolean rebalancingDepotZones = bool(map.getOrDefault("rebalancingDepotZones", "false"),
                "rebalancingDepotZones");
        // Ride-time cap for passengers already in the schedule (task DC, user decision 2026-11-24 option B): an
        // insertion may not push a scheduled passenger past its own maxRideDuration. Default false = the state
        // before the key.
        boolean drtEnforceRideCap = bool(map.getOrDefault("drtEnforceRideCap", "false"), "drtEnforceRideCap");
        // Submit order of the 1c parcel sub-loads (user decision 2026-11-27): sweep = by angle around the depot.
        // Default random = the state before the key.
        String parcelSubmitOrder = hagrid.lausitz.shareduse.ParcelAgentGenerator.SubmitOrder.fromKey(
                map.getOrDefault("parcelSubmitOrder", "random")).key();
        boolean drtWithFreight = bool(map.getOrDefault("freight", "true"), "freight");
        boolean kpiDashboard = bool(map.getOrDefault("kpiDashboard", "true"), "kpiDashboard");
        // chi-gate threshold (seconds): max acceptable DRIVE-only added vehicle time per parcel
        // insertion (the gate subtracts each leg's own stop duration from that leg). Negative are
        // deliberately ACCEPTED: < 0 = gate hard-closed, rejects ALL parcels (Task-10 leakage
        // probe). Only consumed by DRT_SHAREDUSE (SharedUseModule); harmless default otherwise.
        double chiThreshold = anyDouble(map.getOrDefault("chiThreshold", "600.0"), "chiThreshold");
        // Reference-run switch: skip parcel injection for a DRT_SHAREDUSE run (8-seat DRT with the
        // Shared-Use module stack installed but inert). Leakage control for the χ→0 validation
        // (Task 10 / D10 (e)). Harmless default for every other concept (none inject parcels).
        boolean noParcels = bool(map.getOrDefault("noParcels", "false"), "noParcels");
        // MATSim global random seed (review F3): vary for error-band replicate runs. Default
        // 1337 keeps identical specs identical. NOTE: the jsprit seed is a separate
        // system-property override and is NOT affected by this key.
        long seed = anyLong(map.getOrDefault("seed", "1337"), "seed");
        // Modular dispatch gate (design D6) and jsprit tour cap (design D5, seconds). Same
        // parse/ctor pattern as chiThreshold; harmless defaults for every other concept.
        // shareDouble, not nonNegDouble: idleThreshold is a share in [0, 1] (1.0 = never-dispatch
        // control arm), and NaN must fail here - it passes every "< 0 || > 1" range test and
        // would make the gate "idleShare > NaN" false all day, a green run without any dispatch.
        double idleThreshold = shareDouble(map.getOrDefault("idleThreshold",
                Double.toString(hagrid.lausitz.modular.Modular.DEFAULT_IDLE_THRESHOLD)), "idleThreshold");
        int maxTourDuration = positiveInt(map.getOrDefault("maxTourDuration",
                Integer.toString(hagrid.lausitz.modular.Modular.DEFAULT_MAX_TOUR_DURATION_S)), "maxTourDuration");
        // Tour folding (user decision 2026-11-26, METHODS-LOG 2.110): with a ceiling, maxTourDuration is the
        // target and a depot's tours are folded up to the ceiling. Default 0 = the state before the keys;
        // drt_modular only (checked below).
        int tourFoldCeilingS = nonNegInt(map.getOrDefault("tourFoldCeilingS", "0"), "tourFoldCeilingS");
        int tourFoldBudgetS = positiveInt(map.getOrDefault("tourFoldBudgetS",
                Integer.toString(hagrid.lausitz.modular.Modular.DEFAULT_TOUR_FOLD_BUDGET_S)), "tourFoldBudgetS");
        // District-based depot assignment for the INTEGRATED arms (spec 2026-08-17). Ignored by
        // the Baseline, which keeps one depot per provider. Same parse pattern as chiThreshold.
        String openDepotsRaw = map.getOrDefault("openDepots", "all").trim();
        List<String> openDepots = "all".equalsIgnoreCase(openDepotsRaw)
                ? List.of()
                : Arrays.stream(openDepotsRaw.split(","))
                        .map(s -> s.trim().toLowerCase())
                        .filter(s -> !s.isEmpty())
                        .toList();
        int maxJobsPerDistrict = positiveInt(map.getOrDefault("maxJobsPerDistrict", "300"), "maxJobsPerDistrict");
        // Two-wave freight dispatch (2026-08-30). BOTH default to the pre-2026-08-30 behaviour,
        // so an unset key leaves every existing run bit-identical. maxConcurrentFreight states
        // the PASSENGER-side budget the idle-share gate cannot express; freightWindows shifts
        // work off the passenger peak. See Modular.parseWindows for why a window later than
        // ~16:38 expires tours instead of deferring them.
        int maxConcurrentFreight = nonNegInt(map.getOrDefault("maxConcurrentFreight",
                Integer.toString(hagrid.lausitz.modular.Modular.DEFAULT_MAX_CONCURRENT_FREIGHT)),
                "maxConcurrentFreight");
        java.util.List<hagrid.lausitz.modular.Modular.DispatchWindow> freightWindows =
                hagrid.lausitz.modular.Modular.parseWindows(
                        map.getOrDefault("freightWindows", "").trim());
        // Self-referential capacity budget (plan 2026-09-04). All three default to the
        // pre-2026-09-04 behaviour: budgetMode=off constructs no PassengerLoadProfile at all, so
        // an unset key leaves every existing run bit-identical AND free of the per-tick
        // passenger-busy scan. These are plain scalar keys - deliberately NOT in MULTI_VALUE_KEYS,
        // which exists only for keys whose own value may contain a comma.
        hagrid.lausitz.modular.Modular.BudgetMode budgetMode = budgetMode(
                map.getOrDefault("budgetMode",
                        hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_MODE.name()),
                "budgetMode");
        int budgetSmoothing = positiveInt(map.getOrDefault("budgetSmoothing",
                Integer.toString(hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_SMOOTHING)),
                "budgetSmoothing");
        // Share of fleet size, not a vehicle count; the default IS theta, which is what makes the
        // first budget arm a one-factor experiment (see Modular.DEFAULT_BUDGET_HEADROOM).
        double budgetHeadroom = shareDouble(map.getOrDefault("budgetHeadroom",
                Double.toString(hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_HEADROOM)),
                "budgetHeadroom");
        // Urgency ramp lead (plan 2026-09-05). Seconds of remaining slack over which a pending
        // tour's urgency ramps from 0 to the full reserve, replacing the binary "last dispatch
        // opportunity" override that killed d1d_f130_bud. Inert while budgetMode=off - the ramp
        // only offsets the budget - but the honest chain duration it is measured against applies
        // in every arm.
        double budgetUrgencyLeadS = positiveDouble(map.getOrDefault("budgetUrgencyLeadS",
                Double.toString(hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_URGENCY_LEAD_S)),
                "budgetUrgencyLeadS");
        // Launch decision, not a scenario parameter: may this launch replace a COMPLETED run in
        // its output directory? See HAGRIDSimulationConfig#validateInputFiles (review 2026-10-02 #2).
        boolean overwrite = bool(map.getOrDefault("overwrite", "false"), "overwrite");

        // Output-collision guard (review I2/M5): runId = CONCEPT_date[_tag], and MATSim's
        // deleteDirectoryIfExists wipes an existing output directory at startup. chiThreshold,
        // noParcels and openDepots are deliberately NOT encoded in the runId, so two sweep
        // points differing only in one of these with the same/no tag would silently destroy
        // each other's outputs. Require the tag to encode the sweep point instead of
        // auto-mangling the runId (run-dir naming conventions must stay stable).
        boolean isSharedUse = parsedConcept.map(s -> s == HagridConfig.Scenario.DRT_SHAREDUSE).orElse(false);
        boolean isModular = parsedConcept.map(s -> s == HagridConfig.Scenario.DRT_MODULAR).orElse(false);
        // DRT_SHAREDUSE always requires a tag (chiThreshold/noParcels are never the runId-default
        // case); DRT_MODULAR only needs one once openDepots deviates from "all" (idleThreshold/
        // maxTourDuration are out of scope for this guard - task 7 covers openDepots only).
        boolean nonDefaultOpenDepots = !openDepots.isEmpty();
        if ((isSharedUse || (isModular && nonDefaultOpenDepots)) && tag.isEmpty()) {
            throw new IllegalArgumentException(
                    "DRT_SHAREDUSE requires a non-blank tag; DRT_MODULAR requires one whenever"
                            + " openDepots is set: chiThreshold/noParcels/openDepots are not part"
                            + " of the runId (CONCEPT_date[_tag]) and MATSim deletes an existing"
                            + " output directory, so two sweep points differing only in one of"
                            + " these would silently overwrite each other. Encode the sweep point"
                            + " in the tag, e.g. tag=chi600, tag=chi0noparcels or tag=depot3.");
        }

        // chiGateForm / depotLoading act on the 1c chi gate and stop-time calculator (SharedUseModule) only;
        // set to a non-default elsewhere they would be recorded without any effect, so they are rejected
        // (the defaults stay accepted, as for the passenger switches below).
        if (!isSharedUse) {
            for (Map.Entry<String, Boolean> sw : List.of(
                    Map.entry("chiGateForm", !chiGateForm.equals("legs")),
                    Map.entry("depotLoading", !depotLoading.equals("parallel")))) {
                if (sw.getValue()) {
                    throw new IllegalArgumentException(sw.getKey() + "=" + map.get(sw.getKey())
                            + " has no effect on concept '" + concept + "': it acts on the 1c parcel"
                            + " insertion of drt_sharedUse only. Remove the key.");
                }
            }
        }
        // modularDispatch acts on the 1d ModularTourDispatcher only (same rule: non-default elsewhere is
        // rejected, the default stays accepted).
        if (!isModular && !modularDispatch.equals("legacy")) {
            throw new IllegalArgumentException("modularDispatch=" + map.get("modularDispatch")
                    + " has no effect on concept '" + concept + "': it acts on the 1d freight dispatcher"
                    + " of drt_modular only. Remove the key.");
        }
        // Tour folding acts on the jsprit plan of the 1d capsule tours only (same rule); the ceiling has to
        // leave room above the target, and a budget without a ceiling would be recorded without effect.
        if (!isModular && tourFoldCeilingS > 0) {
            throw new IllegalArgumentException("tourFoldCeilingS=" + map.get("tourFoldCeilingS")
                    + " has no effect on concept '" + concept + "': it acts on the jsprit tour plan"
                    + " of drt_modular only. Remove the key.");
        }
        if (tourFoldCeilingS > 0 && tourFoldCeilingS <= maxTourDuration) {
            throw new IllegalArgumentException("tourFoldCeilingS=" + tourFoldCeilingS + " must be above"
                    + " maxTourDuration=" + maxTourDuration + ": maxTourDuration is the target of the folded"
                    + " tours, tourFoldCeilingS their hard cap.");
        }
        if (tourFoldCeilingS == 0 && map.containsKey("tourFoldBudgetS")) {
            throw new IllegalArgumentException("tourFoldBudgetS=" + map.get("tourFoldBudgetS")
                    + " has no effect without tourFoldCeilingS > 0. Remove the key"
                    + (isModular ? " or set tourFoldCeilingS." : "."));
        }

        // Lausitz-bound concepts (all DRT scenarios + LMD_BASELINE) require LAUSITZ_HOYERSWERDA.
        if (parsedConcept.isEmpty()) {
            // Every legitimate concept, Hannover's included, is a Scenario constant, so this
            // branch means a typo. Behaviour kept (treated as non-Lausitz), but not silently.
            log().warn("Unknown concept '{}' (not a HagridConfig.Scenario) - treated as a non-Lausitz"
                    + " concept; check the spelling", concept);
        }
        boolean lausitz = parsedConcept.map(HagridConfig.Scenario::isLausitz).orElse(false);
        if (lausitz) {
            if (!map.containsKey("studyArea")) {
                studyArea = StudyArea.LAUSITZ_HOYERSWERDA;   // default it for the user
            } else if (studyArea != StudyArea.LAUSITZ_HOYERSWERDA) {
                throw new IllegalArgumentException(
                        "concept '" + concept + "' requires studyArea=LAUSITZ_HOYERSWERDA, got " + studyArea);
            }
            // The parser default (150) is deliberately left as it is; this only makes its use
            // visible. Lausitz runs are not converged at 150 iterations, 250 is their standard
            // (METHODS-LOG 2.47).
            if (!map.containsKey("maxIter")) {
                log().warn("maxIter is not set for the Lausitz concept '{}' - using the parser default {}."
                        + " Lausitz runs are not converged at 150 iterations, the Lausitz standard"
                        + " is maxIter=250 (METHODS-LOG 2.47). Set maxIter explicitly.", concept, maxIter);
            }
        }

        // Model-fidelity switches act on the passenger population of the DRT concepts. LMD_BASELINE
        // has no passengers; the Hannover concepts route car and cargobike only (no ride, no
        // income scoring). A switch set true there would have no effect yet be recorded as true,
        // so it is rejected (false stays accepted: it is the state such a concept runs in anyway).
        boolean drtConcept = parsedConcept.map(HagridConfig.Scenario::isDrt).orElse(false);
        if (!drtConcept) {
            for (Map.Entry<String, Boolean> sw : List.of(
                    Map.entry("incomeDependentMoney", incomeDependentMoney),
                    Map.entry("rideCongested", rideCongested),
                    Map.entry("accessEgressNative", accessEgressNative),
                    Map.entry("ptBus", ptBus),
                    Map.entry("parcelFareExempt", parcelFareExempt),
                    Map.entry("drtFare", !drtFare.equals("pt")),
                    // no drtFareBSurchargeEur entry: the key alone is rejected without drtFare=B above,
                    // and drtFare=B is rejected by the entry before
                    Map.entry("drtAscOffset", drtAscOffset != 0.0),
                    Map.entry("paxStopTimes", !paxStopTimes.equals("legacy")),
                    Map.entry("drtMaxDetourAlpha", drtMaxDetourAlpha != 0.0),
                    Map.entry("drtMaxAbsoluteDetourS", drtMaxAbsoluteDetourS != 0.0),
                    Map.entry("drtMaxPickupDelayS", map.containsKey("drtMaxPickupDelayS")),
                    Map.entry("drtRequestOpen", map.containsKey("drtRequestOpen")),
                    Map.entry("drtLastPickup", map.containsKey("drtLastPickup")),
                    Map.entry("drtStops", !drtStops.equals("door")),
                    Map.entry("drtPaxMaxWalkM", map.containsKey("drtPaxMaxWalkM")))) {
                if (sw.getValue()) {
                    throw new IllegalArgumentException(sw.getKey() + "=" + map.get(sw.getKey())
                            + " has no effect on concept '"
                            + concept + "': it acts on the passenger population of the DRT concepts"
                            + " (drt_baseline, drt_sharedUse, drt_modular) only. Remove the key.");
                }
            }
        }
        // backgroundTraffic acts on the network of the Lausitz DRT scenario (DrtScenarioBuilder) and on the
        // B6 bounds; the LMD baseline and Hannover never read it, so it is rejected there.
        if (!drtConcept && !backgroundTraffic.isEmpty()) {
            throw new IllegalArgumentException("backgroundTraffic=" + backgroundTraffic + " has no effect on concept '"
                    + concept + "': it acts on the network of the Lausitz DRT concepts (drt_baseline,"
                    + " drt_sharedUse, drt_modular) only. Remove the key.");
        }
        // fixFreezeLinks acts on the network of the Lausitz DRT scenario (prepare, jsprit, QSim); the LMD baseline and
        // Hannover never read it, so true is rejected there (false stays accepted).
        if (!drtConcept && fixFreezeLinks) {
            throw new IllegalArgumentException("fixFreezeLinks=true has no effect on concept '" + concept + "': it"
                    + " acts on the network of the Lausitz DRT concepts (drt_baseline, drt_sharedUse, drt_modular)"
                    + " only. Remove the key.");
        }
        // rebalancingDepotZones acts on the rebalancing of the Lausitz DRT fleet; the LMD baseline and Hannover have
        // none, so true is rejected there (false stays accepted). With drtOff it is a DRT_ONLY_KEY (rejected above).
        if (!drtConcept && rebalancingDepotZones) {
            throw new IllegalArgumentException("rebalancingDepotZones=true has no effect on concept '" + concept
                    + "': it acts on the rebalancing of the Lausitz DRT fleet (drt_baseline, drt_sharedUse,"
                    + " drt_modular) only. Remove the key.");
        }
        // drtEnforceRideCap acts on the insertion of the Lausitz DRT fleet; the LMD baseline and Hannover have none,
        // so true is rejected there (false stays accepted). With drtOff it is a DRT_ONLY_KEY (rejected above).
        if (!drtConcept && drtEnforceRideCap) {
            throw new IllegalArgumentException("drtEnforceRideCap=true has no effect on concept '" + concept
                    + "': it acts on the insertion of the Lausitz DRT fleet (drt_baseline, drt_sharedUse,"
                    + " drt_modular) only. Remove the key.");
        }
        // Parcel fares (final review of Teilplan B, I1/B2). parcelFareExempt acts on parcel_ persons, and
        // those exist only in drt_sharedUse with noParcels=false; set true elsewhere it would be recorded
        // without any effect. Under drtStops=virtual a 1c parcel rides door to door as ONE drt leg without
        // a drt interaction, and every fare handler (native and v2) only starts a chargeable trip on an
        // interaction: the parcels would ride free while parcelFareExempt=false claims they pay. So that
        // combination has to state the exemption explicitly.
        boolean parcelAgents = isSharedUse && !noParcels;
        if (parcelFareExempt && !parcelAgents) {
            throw new IllegalArgumentException("parcelFareExempt=true has no effect on concept '" + concept + "'"
                    + (isSharedUse ? " with noParcels=true" : "") + ": it acts on the parcel agents of"
                    + " drt_sharedUse (noParcels=false) only. Remove the key.");
        }
        // parcelSubmitOrder acts on the same parcel agents; sweep is rejected without them (random stays accepted).
        if (!parcelSubmitOrder.equals("random") && !parcelAgents) {
            throw new IllegalArgumentException("parcelSubmitOrder=" + parcelSubmitOrder + " has no effect on concept '"
                    + concept + "'" + (isSharedUse ? " with noParcels=true" : "") + ": it acts on the parcel agents"
                    + " of drt_sharedUse (noParcels=false) only. Remove the key.");
        }
        if (parcelAgents && drtStops.equals("virtual") && !parcelFareExempt) {
            throw new IllegalArgumentException("drtStops=virtual with parcelFareExempt=false on drt_sharedUse:"
                    + " door-to-door parcels (drtStops=virtual) have no stop interaction and cannot be fared;"
                    + " set parcelFareExempt=true.");
        }

        // maxIter=0 is a routing-only shortcut exclusively for LMD_BASELINE.
        // All other concepts (including DRT and BASECASE) require at least one MATSim iteration.
        if (maxIter == 0) {
            boolean lmdBaseline = parsedConcept.map(s -> s == HagridConfig.Scenario.LMD_BASELINE).orElse(false);
            if (!lmdBaseline) {
                throw new IllegalArgumentException(
                        "maxIter=0 is only allowed for LMD_BASELINE; concept '"
                                + concept + "' requires maxIter > 0");
            }
        }

        log().info("Scenario: concept={} date={} tag={} maxIter={} jspritIter={} zoneCaching={} zoneThreshold={}m uTurnPenalty={} studyArea={} fleetSize={} freight={} kpiDashboard={} chiThreshold={} noParcels={} seed={} idleThreshold={} maxTourDuration={} openDepots={} maxJobsPerDistrict={} maxConcurrentFreight={} freightWindows={} budgetMode={} budgetSmoothing={} budgetHeadroom={} budgetUrgencyLeadS={} overwrite={} drtThreads={} incomeDependentMoney={} rideCongested={} accessEgressNative={} ptBus={} drtFare={} drtFareBSurchargeEur={} drtAscOffset={} parcelFareExempt={} paxStopTimes={} drtMaxDetourAlpha={} drtMaxAbsoluteDetourS={} drtMaxPickupDelayS={} drtRequestOpen={} drtLastPickup={} drtStops={} drtPaxMaxWalkM={} chiGateForm={} depotLoading={} modularDispatch={} backgroundTraffic={} drtOff={} fixFreezeLinks={} rebalancingDepotZones={} drtEnforceRideCap={} tourFoldCeilingS={} tourFoldBudgetS={} parcelSubmitOrder={}",
                concept, date, tag.isEmpty() ? "(none)" : tag, maxIter, jspritIter, zoneCaching, zoneThreshold, uTurnPenaltyCost, studyArea, fleetSize, drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold, maxTourDuration, openDepots.isEmpty() ? "all" : openDepots, maxJobsPerDistrict,
                maxConcurrentFreight == 0 ? "unlimited" : maxConcurrentFreight,
                freightWindows.isEmpty() ? "always-open" : freightWindows,
                budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS, overwrite, drtThreads,
                incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpen, drtLastPickup,
                drtStops, Double.isNaN(drtPaxMaxWalkM) ? "(unset)" : drtPaxMaxWalkM, chiGateForm, depotLoading,
                modularDispatch, backgroundTraffic.isEmpty() ? "(off)" : backgroundTraffic, drtOff, fixFreezeLinks,
                rebalancingDepotZones, drtEnforceRideCap, tourFoldCeilingS == 0 ? "(off)" : tourFoldCeilingS,
                tourFoldCeilingS == 0 ? "(off)" : tourFoldBudgetS, parcelSubmitOrder);

        HAGRIDSimulationConfig cfg = new HAGRIDSimulationConfig(concept, date, maxIter, jspritIter,
                zoneCaching, zoneThreshold, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed,
                idleThreshold, maxTourDuration, openDepots, maxJobsPerDistrict,
                maxConcurrentFreight, freightWindows,
                budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS, drtThreads,
                incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpen, drtLastPickup,
                drtStops, drtPaxMaxWalkM, chiGateForm, depotLoading, modularDispatch, backgroundTraffic, drtOff,
                fixFreezeLinks, rebalancingDepotZones, drtEnforceRideCap, tourFoldCeilingS, tourFoldBudgetS,
                parcelSubmitOrder);
        cfg.setOverwriteCompletedRun(overwrite);
        return cfg;
    }

    /**
     * Parses an array of scenario specification strings.
     */
    public static List<HAGRIDSimulationConfig> parseScenarios(String[] args) {
        List<HAGRIDSimulationConfig> list = new ArrayList<>();
        for (String arg : args) {
            list.add(parseScenario(arg.trim()));
        }
        log().info("Parsed {} scenario(s)", list.size());
        return list;
    }

    // ====================================================================
    // Validation
    // ====================================================================

    /**
     * Validates required input files for all scenarios. Throws on first batch
     * of errors to prevent running with incomplete inputs.
     */
    public static void validateAll(List<HAGRIDSimulationConfig> configs) {
        // Review 2026-10-02 #2: two specs of ONE launch with the same output directory run one
        // after the other, and the second deletes the first at its own startup. The completed-run
        // guard in validateInputFiles cannot see this - at validation time neither has run yet.
        Map<Path, Integer> firstSpec = new LinkedHashMap<>();
        List<String> collisions = new ArrayList<>();
        for (int i = 0; i < configs.size(); i++) {
            Path out = configs.get(i).getOutputDirectory().toAbsolutePath().normalize();
            Integer first = firstSpec.putIfAbsent(out, i);
            if (first != null) {
                collisions.add("scenario " + (first + 1) + " and " + (i + 1) + " -> " + out);
            }
        }
        if (!collisions.isEmpty()) {
            throw new IllegalStateException("Scenarios of this launch write to the same output"
                    + " directory, so the later one would delete the earlier one's results."
                    + " Give each its own tag: " + String.join("; ", collisions));
        }

        // Final review I2: the per-run guard in runSimulation would let scenario k abort only after
        // 1..k-1 spent their compute; check every DRT scenario's output path up front (the per-run
        // check stays, for callers that skip validateAll).
        OutputPathGuard.enforceAll(configs);

        log().info("Validating input files for {} scenario(s)...", configs.size());
        List<String> errors = new ArrayList<>();
        for (HAGRIDSimulationConfig cfg : configs) {
            try {
                cfg.validateInputFiles();
            } catch (IllegalStateException e) {
                errors.add("[" + cfg.getRunId() + "] " + e.getMessage());
            }
        }
        if (!errors.isEmpty()) {
            errors.forEach(log()::error);
            throw new IllegalStateException("Aborting — missing input files (see above).");
        }
        log().info("All input files OK.");
    }

    // ====================================================================
    // Simulation execution
    // ====================================================================

    /**
     * Whether a run carries the offline-routed LMD carriers INSIDE the mobsim ({@code CarrierModule}).
     * DRT_SHAREDUSE: parcels ride the DRT fleet as passengers - no carriers (1c D7).
     * DRT_MODULAR: the DRT fleet executes the jsprit tours itself via task splicing - running
     * the CarrierModule too would deliver every parcel TWICE (phantom vans + DRT), silently
     * corrupting every freight KPI (design §3.4). This is the SINGLE source of that rule; every
     * call site in {@link #runSimulation} routes through this method instead of re-deriving it.
     */
    static boolean runsCarrierModules(HagridConfig.Scenario scenario, boolean drtWithFreight) {
        return drtWithFreight
                && scenario != HagridConfig.Scenario.DRT_SHAREDUSE
                && scenario != HagridConfig.Scenario.DRT_MODULAR;
    }

    /**
     * Points {@code hagrid.log.dir} at this run's {@code logs/} directory -- unless it was set
     * explicitly with {@code -Dhagrid.log.dir}. Before 2026-09-28 the explicit value was
     * overwritten unconditionally; on Windows the MATSim controler then clears the run
     * directory while hagrid.log is open inside it, and the run dies before iteration 0
     * (the reason logging/log4j2_runlocal.xml exists). With the explicit value kept, a
     * {@code -Dhagrid.log.dir} outside the run directory is enough. Logging destination only.
     */
    static void pointLogDirAt(Path logDir) {
        String current = System.getProperty(LOG_DIR_PROPERTY);
        if (current != null && !current.equals(ownLogDir)) {
            log().info("hagrid.log.dir set explicitly ({}) - kept, not repointed into the run directory",
                    current);
            return;
        }
        try {
            Files.createDirectories(logDir);
        } catch (IOException e) {
            log().warn("Could not create run log directory {}: {}", logDir, e.toString());
        }
        setOwnLogDir(logDir);
    }

    /**
     * Runs a single HAGRID MATSim simulation.
     */
    /**
     * The jsprit inputs of the 1d capsule tours exactly as the run takes them from {@code cfg}: tour
     * duration target, tour folding, open depots, district size, background traffic and freeze rule. The
     * one place where the run configuration is handed to the tour planning, and package-visible so a test
     * can read what arrives there (review 2026-11-27, I1: a slip here would plan unfolded tours while
     * {@code run_metadata.json} says they were folded).
     */
    static hagrid.lausitz.freight.LmdPreprocessInputs modularInputs(
            HAGRIDSimulationConfig cfg, hagrid.lausitz.simulation.FreezeLinks.Rule freezeRule) {
        return hagrid.lausitz.freight.LausitzFreightPreprocessor.modularInputs(
                cfg.getLmdDemandShapefile(), cfg.getLmdDepotCsv(), cfg.getLausitzNetworkRaw(),
                cfg.getLmdVehicleTypes(), cfg.getJspritIterations(), cfg.getDrtServiceAreaShapefile(),
                cfg.getMaxTourDurationSeconds(), cfg.getOpenDepots(), cfg.getMaxJobsPerDistrict(),
                cfg.getBackgroundTraffic(), freezeRule, cfg.getTourFoldCeilingSeconds(),
                cfg.getTourFoldBudgetSeconds());
    }

    public static void runSimulation(HAGRIDSimulationConfig cfg) throws Exception {
        // Fail fast on an output path native SQLite cannot write (METHODS-LOG 2.51), before any work.
        OutputPathGuard.enforce(cfg);

        Instant t0 = Instant.now();

        pointLogDirAt(cfg.getOutputDirectory().resolve("logs"));

        log().info("─── Simulation '{}' ───", cfg.getRunId());

        // DRT path: passenger DRT; married baseline additionally carries the LMD carriers.
        if (cfg.isDrtScenario()) {
            HagridConfig.Scenario concept = HagridConfig.Scenario.parse(cfg.getConcept());
            // DRT_SHAREDUSE (cargo hitching) rides the SAME DRT fleet as the parcel carrier —
            // it never runs the offline jsprit routing / carrier modules (D7), even if the
            // scenario spec left freight=true (its default) unset.
            boolean sharedUse = concept == HagridConfig.Scenario.DRT_SHAREDUSE;
            // DRT_MODULAR (1d, capsule swap): jsprit routing YES, CarrierModule NO — the DRT
            // fleet executes the tours itself via schedule splicing (design §3.4).
            boolean modular = concept == HagridConfig.Scenario.DRT_MODULAR;
            boolean carrierModules = runsCarrierModules(concept, cfg.isDrtWithFreight());

            hagrid.lausitz.freight.JspritCacheResult jspritCache = null;
            // fixFreezeLinks (task C10b): the rule of the base config's qsim group; PrepareLausitzDrtInputs applied the
            // same rule to the DRT network the QSim reads (DrtScenarioBuilder checks it). Off: null, nothing touched.
            hagrid.lausitz.simulation.FreezeLinks.Rule freezeRule = cfg.isFixFreezeLinks()
                    ? hagrid.lausitz.simulation.FreezeLinks.ruleOfConfig(cfg.getLausitzBaseConfig()) : null;
            if (carrierModules) {
                // 1. offline jsprit routing - the exact same call the LMD_BASELINE uses,
                //    clipped to the SAME service-area shapefile (identical geography). backgroundTraffic
                //    (Task C5): jsprit on the congested static link times of the C2 output; absent = free flow.
                jspritCache = hagrid.lausitz.freight.LausitzFreightPreprocessor.run(
                        cfg.getLmdDemandShapefile(), cfg.getLmdDepotCsv(),
                        cfg.getLausitzNetworkRaw(), cfg.getLmdVehicleTypes(),
                        cfg.getLmdCarriersRouted(), cfg.getJspritIterations(),
                        cfg.getDrtServiceAreaShapefile(), cfg.getJspritCacheDir(), cfg.getBackgroundTraffic(),
                        freezeRule);
            } else if (modular) {
                // jsprit YES (capsule type + tour cap), CarrierModule NO (design §3.4). Always
                // runs regardless of the freight flag — 1d needs the LMD trio unconditionally.
                jspritCache = hagrid.lausitz.freight.LausitzFreightPreprocessor.runModular(
                        modularInputs(cfg, freezeRule), freezeRule, cfg.getLmdCarriersRouted(),
                        cfg.getJspritCacheDir());
                log().info("DRT_MODULAR: jsprit tours routed (cap {}s, tour folding {}, openDepots={}, "
                        + "maxJobsPerDistrict={}); freight flag ignored - the DRT fleet executes "
                        + "them (no CarrierModule).", cfg.getMaxTourDurationSeconds(),
                        cfg.getTourFoldCeilingSeconds() == 0 ? "off" : "up to " + cfg.getTourFoldCeilingSeconds()
                                + "s, " + cfg.getTourFoldBudgetSeconds() + "s per saved tour",
                        cfg.getOpenDepots().isEmpty() ? "all" : cfg.getOpenDepots(),
                        cfg.getMaxJobsPerDistrict());
            } else if (sharedUse && cfg.isDrtWithFreight()) {
                log().info("DRT_SHAREDUSE: freight flag ignored - parcels ride the DRT fleet (no jsprit/carriers)");
            }

            Scenario scenario = DrtScenarioBuilder.build(cfg);
            if (sharedUse) {
                // Must run BEFORE `new Controler(scenario)` below: DRT config groups are read
                // at controler construction time.
                hagrid.lausitz.drt.DrtConfigComposer.composeSharedUse(scenario.getConfig());
            }
            if (carrierModules) {
                hagrid.lausitz.freight.FreightRunComposer.addCarriers(
                        scenario, cfg.getLmdCarriersRouted(), cfg.getLmdVehicleTypes());
            }

            Controler controler = new Controler(scenario);
            // DRT-02 switch: no-op when off; when on, aborts on a population without incomes and
            // binds ScoringParametersForPerson with the native reference income.
            hagrid.lausitz.simulation.IncomeDependentMoney.install(controler, cfg);
            // DRT-03 switch: no-op when off; when on, ride routes on the congested car travel time
            // with the car travel disutility (the two bindings of the native LausitzScenario).
            hagrid.lausitz.simulation.RideCongested.install(controler, cfg);
            if (cfg.isDrtOff()) {
                // Control arm without DRT (spec 4.11, task C9): no DVRP/DRT modules, no passenger switch
                // modules (all at their defaults, the parser rejects them), only the pt fares - the same fare
                // modules installModules adds, so pt pays and is capped exactly as in the DRT arm.
                hagrid.lausitz.drt.DrtConfigComposer.installFaresWithoutDrt(controler,
                        hagrid.lausitz.drt.fare.DrtFareSettings.of(cfg));
                hagrid.lausitz.simulation.SimEndRecorder simEnd =
                        hagrid.lausitz.simulation.SimEndRecorder.install(controler);
                if (carrierModules) {
                    hagrid.lausitz.freight.FreightRunComposer.installCarrierModules(controler, scenario);
                }
                log().info("drtOff CONTROL run '{}' without DRT (no DRT fleet, no DRT feeder, drt not in mode"
                        + " choice){}.", cfg.getRunId(), carrierModules ? " + LMD carriers" : ", no freight");
                controler.run();
                logDuration("Simulation '" + cfg.getRunId() + "'", t0);
                writeRunMetadataSafely(cfg, jspritCache, t0, simEnd);
                KpiDashboardTrigger.triggerSafely(cfg);
                return;
            }
            java.util.List<org.matsim.api.core.v01.Coord> depots =
                    hagrid.lausitz.drt.DrtDepotReader.readCoords(java.nio.file.Path.of(cfg.getLmdDepotCsv()));
            // Service end and homing start have ONE source (audit DRT-01): ServiceWindow.forRun - off,
            // the constants of ServiceWindow.OFF (86400 / 81000, tick 1800 s); on, rebuilt from the bound
            // and reserve the preprocessing wrote into the fingerprint, the same values the fleet file's
            // t_1 came from. RunMetadataWriter records the same window.
            hagrid.lausitz.drt.ServiceWindow window = hagrid.lausitz.drt.ServiceWindow.forRun(cfg);
            if (window.isOn()) {
                cfg.setServiceWindowBounds(hagrid.lausitz.drt.ServiceWindow.boundsForRun(cfg));
            }
            // Depot parking capacity = even fleet split (matches the spawn distribution): each depot
            // zone absorbs at most ceil(fleet/depots) returning vehicles, so the end-of-day return
            // fills the nearest depot first and overflows to the next once full.
            double perDepotCapacity = Math.ceil((double) cfg.getFleetSize() / Math.max(1, depots.size()));
            // Fares (drtFare / drtFareBSurchargeEur / parcelFareExempt): the defaults keep the
            // native PtAndDrtFareModule binding untouched.
            hagrid.lausitz.drt.DrtConfigComposer.installModulesWithDepotZones(controler, depots,
                    window.homingStart(), perDepotCapacity,
                    hagrid.lausitz.drt.DrtConfigComposer.DEMAND_ESTIMATION_PERIOD_S,
                    hagrid.lausitz.drt.fare.DrtFareSettings.of(cfg), window, cfg.isRebalancingDepotZones());
            installPassengerSwitchModules(controler.getConfig(), controler::addOverridingModule, cfg, sharedUse,
                    window);
            installPathSearch(controler.getConfig(), controler::addOverridingModule, cfg);
            hagrid.lausitz.simulation.SimEndRecorder simEnd =
                    hagrid.lausitz.simulation.SimEndRecorder.install(controler);
            if (carrierModules) {
                hagrid.lausitz.freight.FreightRunComposer.installCarrierModules(controler, scenario);
                log().info("MARRIED baseline run '{}' (DRT fleet {} + LMD carriers).",
                        cfg.getRunId(), cfg.getFleetSize());
            } else if (sharedUse) {
                // LAST overriding module: overrides the base DRT bindings installed above
                // (PassengerStopDurationProvider / StopTimeCalculator / DvrpLoadFromFleet at
                // controller scope, InsertionCostCalculator / DrtRequestInsertionRetryQueue at
                // QSim scope) with the Shared-Use cargo-hitching versions.
                org.matsim.contrib.drt.run.DrtConfigGroup drtCfg =
                        org.matsim.contrib.drt.run.MultiModeDrtConfigGroup.get(scenario.getConfig())
                                .getModalElements().iterator().next();
                controler.addOverridingModule(sharedUseModule(drtCfg, cfg));
                if (cfg.isNoParcels()) {
                    log().info("SHARED-USE run '{}' (DRT fleet {}, noParcels=true - 8-seat leakage "
                            + "control, module stack inert, chiThreshold={}s ignored).",
                            cfg.getRunId(), cfg.getFleetSize(), cfg.getChiThreshold());
                } else {
                    log().info("SHARED-USE run '{}' (DRT fleet {} carrying parcels, chiThreshold={}s).",
                            cfg.getRunId(), cfg.getFleetSize(), cfg.getChiThreshold());
                }
            } else if (modular) {
                org.matsim.contrib.drt.run.DrtConfigGroup drtCfg =
                        org.matsim.contrib.drt.run.MultiModeDrtConfigGroup.get(scenario.getConfig())
                                .getModalElements().iterator().next();
                // Tour-loading sequence mirrors ModularEndToEndTest (Task 10) exactly: read the
                // routed carriers this same runSimulation() call just wrote above (sequential,
                // single-threaded — the file exists by the time this executes), build the car and
                // DRT networks, convert, and install the dispatch module.
                // NOTE (Task 11 review, positional note): ModularEndToEndTest computes `tours`
                // BEFORE `new Controler(scenario)` (it needs them earlier only incidentally, to
                // mutate the rebalancing zone-cell-size config first) — here they are read AFTER
                // `installModules`/`new Controler` instead. This is not drift: reading the routed
                // carriers off disk and filtering the network are pure file/network reads with no
                // dependency on Controler state, so the two orderings are equivalent. Both must
                // still run before `controler.run()`, which they do.
                org.matsim.freight.carriers.Carriers routed = hagrid.lausitz.modular.ModularTourConverter
                        .read(cfg.getLmdCarriersRouted(),
                                hagrid.lausitz.modular.ModularVehicleTypes
                                        .createCapsuleTypes(cfg.getLmdVehicleTypes()));
                // fixFreezeLinks (task C10b): the raw network with the same lengths jsprit routed on
                org.matsim.api.core.v01.network.Network rawNet =
                        org.matsim.core.network.NetworkUtils.readNetwork(cfg.getLausitzNetworkRaw());
                if (freezeRule != null) {
                    hagrid.lausitz.simulation.FreezeLinks.patch(rawNet, freezeRule);
                }
                org.matsim.api.core.v01.network.Network carNet =
                        hagrid.lausitz.freight.LausitzFreightPreprocessor.carNetwork(rawNet);
                org.matsim.api.core.v01.network.Network drtNet =
                        org.matsim.core.network.NetworkUtils.createNetwork();
                new org.matsim.core.network.algorithms.TransportModeNetworkFilter(
                        org.matsim.core.network.NetworkUtils.readNetwork(cfg.getDrtNetworkClipped()))
                        .filter(drtNet, java.util.Set.of(org.matsim.api.core.v01.TransportMode.drt));
                java.util.List<hagrid.lausitz.modular.ModularFreightTour> tours =
                        hagrid.lausitz.modular.ModularTourConverter.convert(routed, carNet, drtNet);
                // Task 1 (paper-readiness review F1/F3/F5/F7, METHODS-LOG 2.16): plan-time
                // accounting computed ONCE right after convert(), same pattern ModularEndToEndTest
                // / ModularE2eStaging use, and handed into the module so ModularKpiHandler can
                // publish parcels_demand/parcels_unassigned_jsprit/parcels_missed_overlay/
                // max_parcels_per_tour/peak_concurrent_swaps without ever touching Carriers itself.
                hagrid.lausitz.modular.ModularPlanStats planStats =
                        hagrid.lausitz.modular.ModularTourConverter.planStats(routed, tours);
                controler.addOverridingModule(modularDispatchModule(drtCfg, tours, cfg, planStats));
                log().info("MODULAR run '{}' (DRT fleet {}, {} freight tours, idleThreshold={}, cap={}s,"
                        + " maxConcurrentFreight={}, freightWindows={}, budgetMode={},"
                        + " budgetSmoothing={}, budgetHeadroom={}, budgetUrgencyLeadS={},"
                        + " modularDispatch={}, unassigned={}).",
                        cfg.getRunId(), cfg.getFleetSize(), tours.size(), cfg.getIdleThreshold(),
                        cfg.getMaxTourDurationSeconds(), cfg.getMaxConcurrentFreight(),
                        cfg.getFreightWindows(), cfg.getBudgetMode(), cfg.getBudgetSmoothing(),
                        cfg.getBudgetHeadroom(), cfg.getBudgetUrgencyLeadS(),
                        cfg.getModularDispatch(), planStats.parcelsUnassignedJsprit());
            } else {
                log().info("DRT passenger-only run '{}' (fleet {}).", cfg.getRunId(), cfg.getFleetSize());
            }
            controler.run();
            logDuration("Simulation '" + cfg.getRunId() + "'", t0);
            writeRunMetadataSafely(cfg, jspritCache, t0, simEnd);
            KpiDashboardTrigger.triggerSafely(cfg);
            return;
        }

        // LMD baseline: dedicated conventional multi-LSP delivery on the Lausitz network.
        if (cfg.isLmdBaseline()) {
            // 1. preprocess: produce the routed carrier XML
            // Clip LMD demand to the SAME service-area shapefile the DRT uses, so both baselines
            // cover identical geography (no out-of-area outliers like Ruhland that DRT can't reach).
            hagrid.lausitz.freight.JspritCacheResult jspritCache = hagrid.lausitz.freight.LausitzFreightPreprocessor.run(
                    cfg.getLmdDemandShapefile(), cfg.getLmdDepotCsv(),
                    cfg.getLausitzNetworkRaw(), cfg.getLmdVehicleTypes(),
                    cfg.getLmdCarriersRouted(), cfg.getJspritIterations(),
                    cfg.getDrtServiceAreaShapefile(), cfg.getJspritCacheDir());

            // 2. build the run scenario on the Lausitz network with the routed carriers
            Config config = ConfigUtils.createConfig();
            // F3: runner-key seed (default 1337; was the MATSim default 4711 before the key
            // existed). LMD KPIs are plan-pinned/deterministic, but keep every simulation
            // path consistently seeded so error-band replicates only vary via seed=.
            config.global().setRandomSeed(cfg.getSeed());
            config.network().setInputFile(cfg.getLausitzNetworkRaw());
            config.controller().setOutputDirectory(cfg.getOutputDirectoryAsString());
            config.controller().setRunId(cfg.getRunId());
            config.controller().setLastIteration(cfg.getMaxIterations());
            config.controller().setOverwriteFileSetting(
                    OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
            Scenario scenario = ScenarioUtils.loadScenario(config);
            hagrid.lausitz.freight.FreightRunComposer.addCarriers(
                    scenario, cfg.getLmdCarriersRouted(), cfg.getLmdVehicleTypes());

            Controler controler = new Controler(scenario);
            hagrid.lausitz.freight.FreightRunComposer.installCarrierModules(controler, scenario);
            log().info("LMD baseline run '{}' on the Lausitz network.", cfg.getRunId());
            controler.run();
            logDuration("Simulation '" + cfg.getRunId() + "'", t0);
            writeRunMetadataSafely(cfg, jspritCache, t0, null);
            KpiDashboardTrigger.triggerSafely(cfg);
            return;
        }

        // --- Freight / Hannover path (unchanged) ---

        // Load freight zones
        Collection<SimpleFeature> zones =
                GeoFileReader.getAllFeatures(cfg.getFreightZonePath().toString());
        log().info("Freight zones: {} features", zones.size());

        // Build scenario
        Scenario scenario = HAGRIDScenarioBuilder.build(cfg, zones);

        // Setup MATSim
        Controler controler = new Controler(scenario);
        controler.addOverridingModule(new CarrierModule());
        controler.addOverridingModule(new HAGRIDSimulationModule(
                scenario, true,
                cfg.getMaxIterations(), cfg.getJspritIterations(),
                cfg.isZoneBasedCachingEnabled(),
                cfg.getZoneBasedCachingThresholdMeters(),
                cfg.getUTurnPenaltyCost()));

        // Run
        log().info("Output: {}", cfg.getOutputDirectoryAsString());
        controler.run();

        logDuration("Simulation '" + cfg.getRunId() + "'", t0);
        writeRunMetadataSafely(cfg, null, t0, null);
        KpiDashboardTrigger.triggerSafely(cfg);

        // GC hint between scenarios
        System.gc();
        try { Thread.sleep(5000); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Writes {@code run_metadata.json} for a completed run, never throwing: a bug in the
     * metadata writer must not kill a multi-hour MATSim run. Catches {@code Exception} (not just
     * {@code IOException}) so that any future unchecked failure inside {@code RunMetadataWriter}
     * is swallowed the same way.
     */
    private static void writeRunMetadataSafely(HAGRIDSimulationConfig cfg,
                                               hagrid.lausitz.freight.JspritCacheResult jspritCache,
                                               Instant startedAt,
                                               hagrid.lausitz.simulation.SimEndRecorder simEnd) {
        // fixFreezeLinks (task C10b): the prepared list of lengthened links goes into the run output too (the
        // controller cleared the output directory at start-up, so it is copied at the end); never throws
        if (cfg.isFixFreezeLinks()) {
            try {
                java.nio.file.Path csv = java.nio.file.Path.of(cfg.getFreezeLinksCsv());
                if (java.nio.file.Files.isRegularFile(csv)) {
                    java.nio.file.Files.copy(csv, cfg.getOutputDirectory().resolve(
                            hagrid.lausitz.simulation.FreezeLinks.CSV_FILE),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception e) {
                log().warn("Could not copy {} into the run output", hagrid.lausitz.simulation.FreezeLinks.CSV_FILE, e);
            }
        }
        try {
            RunMetadataWriter.write(cfg, cfg.getOutputDirectory(), jspritCache,
                    LocalDateTime.ofInstant(startedAt, java.time.ZoneId.systemDefault()),
                    simEnd == null ? null : simEnd.simEndS());
            log().info("run_metadata.json written to {}", cfg.getOutputDirectory());
        } catch (Exception e) {
            log().warn("Could not write run_metadata.json (analysis falls back to dir-name parsing)", e);
        }
    }

    // ====================================================================
    // Dashboard generation (reuses HAGRIDAnalysisRunner logic)
    // ====================================================================

    /**
     * Generates the analysis dashboard for a completed simulation run.
     * Reads events, carriers, network from MATSim output → produces HTML.
     *
     * <p>No-op for scenarios that do not run the carrier modules (1c/1d): this dashboard is built
     * from {@code output_carriers.xml.gz}, which those runs never write. Before the guard, a
     * {@code writeDashboard=true} spec made every 1c/1d run exit non-zero from
     * {@code HAGRIDSimulationRunner.main} although simulation, KPIs and the v2 dashboard had all
     * completed. Their analysis channel is the Python v2 dashboard ({@link KpiDashboardTrigger}).</p>
     */
    public static void generateDashboard(HAGRIDSimulationConfig cfg) throws Exception {
        HagridConfig.Scenario concept = HagridConfig.Scenario.parse(cfg.getConcept());
        // The `isDrtScenario()` prefix is load-bearing, not defensive: isDrtWithFreight() is
        // `isDrtScenario() && drtWithFreight`, so it is false for LMD_BASELINE and for the
        // Hannover BASECASE — gating on runsCarrierModules alone would silently skip the
        // dashboard the Hannover sweep reads its SUMMARY blob from.
        if (cfg.isDrtScenario() && !runsCarrierModules(concept, cfg.isDrtWithFreight())) {
            log().warn("writeDashboard=true ignored for {}: the legacy dashboard needs carriers, "
                    + "which {} never routes. Use the v2 KPI dashboard (kpiDashboard=true).",
                    cfg.getRunId(), concept);
            return;
        }
        Instant t0 = Instant.now();
        HagridPaths paths = new HagridPaths();
        paths.initializeRun(cfg.getRunId());

        Path matsimDir = paths.matsimRunDir(cfg.getMaxIterations(), cfg.getJspritIterations());
        log().info("─── Dashboard for '{}' ───", cfg.getRunId());

        String prefix = cfg.getRunId();
        Path eventsFile  = matsimDir.resolve(prefix + ".output_events.xml.gz");
        Path carriersFile = matsimDir.resolve(prefix + ".output_carriers.xml.gz");
        Path networkFile  = matsimDir.resolve(prefix + ".output_network.xml.gz");

        List<String> missing = new ArrayList<>();
        if (!Files.exists(eventsFile))   missing.add("events: " + eventsFile);
        if (!Files.exists(carriersFile)) missing.add("carriers: " + carriersFile);
        if (!Files.exists(networkFile))  missing.add("network: " + networkFile);
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Missing output files:\n  " + String.join("\n  ", missing));
        }

        // Network
        Network network = NetworkUtils.createNetwork();
        new MatsimNetworkReader(network).readFile(networkFile.toAbsolutePath().toString());
        log().info("Network: {} nodes, {} links", network.getNodes().size(), network.getLinks().size());

        // Events
        FreightEventHandler handler = new FreightEventHandler();
        EventsManager em = EventsUtils.createEventsManager();
        em.addHandler(handler);
        new MatsimEventsReader(em).readFile(eventsFile.toAbsolutePath().toString());
        log().info("Events: {} processed, {} vehicles", handler.getTotalEventsProcessed(),
                handler.getVehicleTours().size());

        // Carriers
        List<ParsedCarrier> carriers = CarrierXmlParser.parse(carriersFile);
        log().info("Carriers: {} total", carriers.size());

        // Vehicle types
        Path vtFile = matsimDir.resolve(prefix + ".output_carriersVehicleTypes.xml.gz");
        Map<String, Double> caps  = Files.exists(vtFile) ? CarrierXmlParser.parseVehicleTypes(vtFile) : Map.of();
        Map<String, Double> fixes = Files.exists(vtFile) ? CarrierXmlParser.parseVehicleTypeFixedCosts(vtFile) : Map.of();
        Map<String, Double> cpkm  = Files.exists(vtFile) ? CarrierXmlParser.parseVehicleTypeCostsPerKm(vtFile) : Map.of();

        // Generate
        String dashRunId = prefix + "_iter" + cfg.getMaxIterations() + "_jsprit" + cfg.getJspritIterations();
        Path outDir = matsimDir.resolve("analysis");
        DashboardGenerator gen = new DashboardGenerator(dashRunId, network, handler, carriers, caps, fixes, cpkm, outDir)
                .setLowUtilThreshold(0.05);
        Path html = gen.generate();

        logDuration("Dashboard '" + html.getFileName() + "'", t0);
    }

    // ====================================================================
    // Help / usage
    // ====================================================================

    public static boolean isHelpRequested(String[] args) {
        if (args.length == 0) return true;
        for (String a : args) {
            String s = a.trim().toLowerCase(Locale.ROOT);
            if (s.equals("help") || s.equals("--help") || s.equals("-h")) return true;
        }
        return false;
    }

    public static void printUsage() {
        log().info(usageText());
    }

    /**
     * The help text. Lists every key in {@link #KNOWN_KEYS} with the default
     * {@link #parseScenario} applies; a key added there must be added here as well.
     */
    static String usageText() {
        return """
            Usage:
              java hagrid.core.simulation.HAGRIDSimulationRunner <scenario> [<scenario> ...]

            Each <scenario> is comma-separated key=value:
              concept        (required) scenario concept name
              date           (required) yyyy-MM-dd
              tag            version tag appended to run ID (optional, e.g. V1; required for
                             drt_shareduse, and for drt_modular whenever openDepots is set)
              maxIter        MATSim iterations (default 150; the Lausitz standard is 250 and
                             must be set explicitly; 0 = routing only, LMD_BASELINE only)
              jspritIter     jsprit iterations (default 100)
              zoneCaching    true/false (default false)
              zoneThreshold  metres (default 1500 when zoneCaching=true, else 0)
              uTurnPenalty   score penalty per U-turn (default 1.0)
              studyArea      HANNOVER or LAUSITZ_HOYERSWERDA (default HANNOVER; Lausitz concepts
                             default to LAUSITZ_HOYERSWERDA)
              fleetSize      DRT fleet size in vehicles (default 50; only used for DRT concepts;
                             0 only with drtOff=true, where it is the default)
              seed           MATSim global random seed (default 1337; vary for error-band replicates)
              drtThreads     DRT optimiser thread count, DrtConfigGroup.numberOfThreads (default 12;
                             positive int; runtime setting, not part of the DRT inputs fingerprint)
              incomeDependentMoney true/false (default false) \u2014 DRT concepts: marginal utility
                             of money scaled by reference income / person income, with the native
                             reference (mean positive income of the unclipped plans file); aborts
                             if the passengers carry no income attribute; rejected (true) on
                             non-DRT concepts
              rideCongested  true/false (default false) — DRT concepts: ride routed on the
                             congested car travel time and with the car travel disutility (both
                             bindings together, as the native LausitzScenario); off = ride on
                             free flow with its own disutility; rejected (true) on non-DRT concepts
              accessEgressNative true/false (default false) — DRT concepts: network modes
                             (car, ride, ...) routed with walk access/egress legs to and from the
                             link (accessEgressModeToLink), as the native LausitzScenario; off =
                             none (no access/egress legs); rejected (true) on non-DRT concepts
              ptBus          true/false (default false) — DRT concepts: bus routes with a stop in
                             the DRT service area stay in the transit schedule (tram is dropped
                             either way) and DRT access/egress stays restricted to rail stops; off =
                             rail only. Changes the prepared transit artifacts: set it for
                             PrepareLausitzDrtInputs and the run alike; rejected (true) on non-DRT
                             concepts
              drtFare        pt, A or B (default pt) — DRT concepts: what a pure DRT trip pays.
                             pt = like pt (native PtAndDrtFareModule, VVO zone / Deutschlandtarif,
                             in the daily cap); A = 3.00 EUR + 0.40 EUR/km beyond 7.5 km beeline
                             between first and last drt stop, nominal, purpose "drt fare A",
                             outside the daily cap; B = pt fare (in the cap) plus
                             drtFareBSurchargeEur (purpose "drt surcharge B", outside the cap).
                             DRT+pt trips (rail feeder) pay the pt fare in all three; rejected
                             (A/B) on non-DRT concepts
              drtFareBSurchargeEur EUR >= 0 (default 1.00) — tariff B surcharge per pure DRT trip;
                             only with drtFare=B (rejected otherwise)
              drtAscOffset   utils (default 0.0) — DRT concepts: drt ASC = pt ASC + offset (the pt
                             ASC stays); sensitivity only, v2 runs keep 0; rejected (!= 0) on
                             non-DRT concepts
              parcelFareExempt true/false (default false) — drt_shareduse with parcel agents: persons
                             with the id prefix parcel_ pay no fare under any tariff; off = they pay
                             like passengers (drtStops=door only). Required (true) with
                             drtStops=virtual, where door-to-door parcels have no stop interaction
                             and cannot be fared; rejected (true) on every other concept and with
                             noParcels=true
              paxStopTimes   legacy or harmann (default legacy) — DRT concepts: passenger stop
                             times. legacy = one stop duration of 60 s (1c: every stop floored at
                             60 s); harmann = 28 s boarding / 18 s alighting in parallel (Harmann
                             et al. 2025); parcel stops keep their times and the one 60 s parcel
                             floor (1c, also the chi-gate's); rejected (harmann) on non-DRT concepts
              drtMaxDetourAlpha  number, 0 (default, off) or >= 1 — DRT concepts: a passenger's
                             in-vehicle time is at most alpha x the direct ride (v2: 2.0)
              drtMaxAbsoluteDetourS  seconds >= 0, 0 (default, off) — DRT concepts: ... and at most
                             the direct ride + this (v2: 900); either key on gives passengers their own
                             constraint set (default set + limit), parcel_ persons (1c) keep the
                             default set, also on retries; rejected (non-zero) on non-DRT concepts
              drtMaxPickupDelayS  seconds >= 0, absent (default) = off (+Infinity, native) — needs
                             drtMaxDetourAlpha > 0 or drtMaxAbsoluteDetourS > 0: maxAllowedPickupDelay
                             of the passenger set only.
                             Without it an accepted passenger can be stretched above the detour limit
                             by later insertions (by up to latest pickup - actual pickup, <= 1200 s);
                             with delta the overshoot is <= delta, but every booked pickup is also
                             frozen within delta, which changes pooling and rejections. Parcels
                             untouched; rejected on non-DRT concepts
              drtRequestOpen  seconds, 0 (default) — DRT concepts: first departure a DRT request
                             may have (fleet t_0); needs drtLastPickup (v2: 18000 = 05:00)
              drtLastPickup  seconds, 86400 (default, window off) — DRT concepts: last departure a
                             DRT request may have and latest pickup planned (v2: 82800 = 23:00); a
                             ride may finish later. On: fleet t_1 = last pickup + journey bound +
                             return reserve (computed by PrepareLausitzDrtInputs), drt not chosen
                             outside the window, departures outside it rejected (cause
                             outside_drt_service_window), idle vehicles home to their own depot
                             from the last pickup on. 1c/1d: the window must cover 07:30-21:00.
                             Rejected on non-DRT concepts
              drtStops       door (default) / virtual — DRT concepts: door = every DRT link end in
                             the service area is a stop, passengers and 1c parcels walk to the
                             nearest one (the state before the key); virtual = PrepareLausitzDrtInputs
                             writes drt-stops.xml (intersections, bus stops, fill to 150 m) and a
                             coverage report, passengers walk to the nearest virtual stop, 1c parcels
                             ride door to door from their depot link without any walk (yard-gate
                             stops shifted to a neighbour link <= 200 m), without a stop interaction,
                             so they cannot be fared: drt_shareduse needs parcelFareExempt=true
                             there (unless noParcels=true). Needs drtPaxMaxWalkM.
                             Rejected on non-DRT concepts
              drtPaxMaxWalkM metres, absent (default) — drtStops=virtual only (required there):
                             passenger router radius to the nearest virtual stop, replacing the
                             transit search radius (v2: largest distance in the coverage report +
                             50 m); a passenger trip beyond it gets the walk fallback, counted in
                             drt_stop_access_fallbacks.csv. Rejected with drtStops=door
              backgroundTraffic directory, absent (default) — DRT concepts: output directory of
                             tools/lausitz/background/extract_background.py (--mode run, bg-1).
                             On: time-variant network, the hourly residual flow capacities of
                             background_nce.xml.gz (absolute, needs flowCapacityFactor 1), and the
                             drtLastPickup bound/reserve per link from max(daily_max_tt, jsprit_link_tt,
                             free flow), and offline jsprit (drt_baseline with freight, drt_modular) on the
                             static congested times max(jsprit_link_tt, free flow) of the service-area
                             links. Absent: time-invariant network, jsprit on free flow (the state before
                             the key).
                             Rejected on non-DRT concepts
              drtOff         true/false (default false) — drt_baseline only: control run without DRT
                             (same scenario, no DRT): no DRT mode, no DRT feeder to the rail stops
                             (walk access stays), no fleet file (fleet 0), drt not in mode choice; pt
                             fares incl. the daily cap, scoring, population, backgroundTraffic, ptBus
                             and the LMD freight unchanged. Needs a tag; set it for
                             PrepareLausitzDrtInputs and the run alike. Rejected with fleetSize > 0
                             and with every DRT-only key (drtThreads, drtFare, drtFareBSurchargeEur,
                             drtAscOffset, parcelFareExempt, paxStopTimes, drtMaxDetourAlpha,
                             drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpen, drtLastPickup,
                             drtStops, drtPaxMaxWalkM)
              fixFreezeLinks true/false (default false) - DRT concepts: lengthen, at network load,
                             every car link on which the QSim kinematic-waves inflow accumulator
                             freezes (K m < 1: about one car per stuckTime), to the smallest
                             non-freezing length + 0.05 m (hagrid.lausitz.simulation.FreezeLinks).
                             Acts in PrepareLausitzDrtInputs (DRT network, list
                             freeze_links_patched.csv), in the offline jsprit planning and the 1d
                             tour conversion; the run checks that its network has no such link.
                             Set it for PrepareLausitzDrtInputs and the run alike.
                             Rejected on non-DRT concepts
              rebalancingDepotZones true/false (default false) - DRT concepts: the rebalancing zones
                             (2 km cells that intersect the service area) also get the cells that
                             hold a depot (fleet start) link, so the idle vehicles of a depot
                             outside the area (Spreetal) become rebalancable surplus (target 0,
                             no demand invented). Requests, stops, served activities, depot
                             location and homing unchanged. Run-time only (no preparation step).
                             Rejected on non-DRT concepts and with drtOff
              drtEnforceRideCap true/false (default false) - DRT concepts: an insertion is infeasible
                             when it pushes a passenger already in the schedule (picked up or not)
                             past that passenger's own maxRideDuration (planned dropoff minus
                             planned or actual pickup). drt 2025.0 checks the bound only for the
                             request being inserted. Parcels (1c) are not capped. 1d: a vehicle
                             with an unperformed freight task is no insertion candidate
                             (ModularEntryFactory lockout), so no insertion reaches a freight
                             tour; the cap acts on its passenger insertions. Run-time only.
                             Rejected on non-DRT concepts and with drtOff
              parcelSubmitOrder random (default) / sweep - drt_sharedUse with parcel agents: which
                             parcel sub-load gets which submit time in the submit window. random =
                             uniform draw per sub-load. sweep = per depot in the order of the angle
                             of the stop around the depot, evenly over the same window. Acts in the
                             preparation step (part of the inputs fingerprint). sweep is rejected
                             on other concepts and with noParcels=true
              freight        true/false (default true) \u2014 drt_baseline: run the LMD carriers next
                             to the DRT fleet; ignored by drt_shareduse and drt_modular
              kpiDashboard   true/false (default true) \u2014 build the Python KPI dashboard
                             (analysis/lausitz/kpi/build_kpis.py) after the run
              writeDashboard true/false (default false) \u2014 generate dashboard after sim
              overwrite      true/false (default false) \u2014 allow replacing a COMPLETED run
                             (one with run_metadata.json) in the output directory; a crashed
                             run restarts without it

            Integrated arms (drt_shareduse = 1c, drt_modular = 1d):
              openDepots     comma-separated depot site names, or all (default all)

            drt_shareduse (1c) only:
              chiThreshold   max added drive time per parcel insertion in seconds (default 600.0;
                             negative = gate closed, rejects every parcel)
              noParcels      true/false (default false) \u2014 reference run without parcel agents
              chiGateForm    legs (default) / marginal \u2014 which parcel time loss is held against
                             chiThreshold: legs = each leg minus the parcel's nominal own dwell,
                             clamped per leg (the state before the key); marginal = the whole
                             insertion's added time minus the ACTUAL change of the touched stops'
                             durations (v2); marginal also writes chi_form_divergence_over_60s
              depotLoading   parallel (default) / additive \u2014 depot loading of several parcel
                             segments at one stop: parallel = the longest segment (the state before
                             the key); additive = the segments one after the other, 30 s per parcel,
                             at most 600 s per segment (v2); passenger times unchanged

            drt_modular (1d) only:
              idleThreshold        idle share of the fleet above which freight may be dispatched,
                                   0.0..1.0 (default 0.5; 1.0 = never dispatch)
              maxTourDuration      jsprit tour-duration cap in seconds (default 12600); with
                                   tourFoldCeilingS the target instead of the cap
              tourFoldCeilingS     tour folding: hard cap in seconds of a depot's tours when one tour
                                   is given up and the others take its stops; has to be above
                                   maxTourDuration (default 0 = no folding, the cap is hard)
              tourFoldBudgetS      seconds over maxTourDuration that one saved tour is worth
                                   (default 3600; only with tourFoldCeilingS)
              maxJobsPerDistrict   job ceiling per delivery district before it is split
                                   (default 300)
              maxConcurrentFreight cap on vehicles committed to freight (default 0 = unlimited)
              freightWindows       dispatch windows HH:MM-HH:MM[,HH:MM-HH:MM...]
                                   (default: none = always open)
              budgetMode           off or selfref (default off)
              budgetSmoothing      iterations the passenger-load profile averages over (default 5)
              budgetHeadroom       reserve as a share of fleet size, 0.0..1.0 (default 0.15)
              budgetUrgencyLeadS   slack in seconds over which urgency ramps to the full reserve
                                   (default 3600.0)
              modularDispatch      legacy (default) / v2 — vehicle choice and expiry of a pending
                                   tour: legacy = the Euclidean-nearest idle vehicle only, expiry on
                                   the learned chain incl. approach (the state before the key); v2 =
                                   every idle vehicle in order of routed approach (fallback vehicle),
                                   budget on approach + chain core, profile learns the core also from
                                   routed refusals, expiry only on the chain from the depot

            Keys are case-sensitive; an unknown key or a key set twice aborts the launch.

            Note (DRT scenarios): the clipped network, clipped population, and fleet file must be
              pre-generated with hagrid.lausitz.drt.PrepareLausitzDrtInputs (same scenario specs
              as this runner) before running a DRT concept; validateInputFiles() will report them
              missing otherwise.

            Example (freight):
              concept=basecase,date=2025-05-13,tag=V1,maxIter=150,jspritIter=10000,writeDashboard=true
            Example (DRT):
              concept=drt_baseline,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,fleetSize=20,maxIter=250
            """;
    }

    // ====================================================================
    // Internal helpers
    // ====================================================================

    private static String require(Map<String, String> map, String key) {
        String v = map.get(key);
        if (v == null || v.isBlank()) throw new IllegalArgumentException("Missing required key: " + key);
        return v;
    }

    private static int positiveInt(String s, String name) {
        try {
            int v = Integer.parseInt(s.trim());
            if (v <= 0) throw new IllegalArgumentException(name + " must be positive: " + v);
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid integer for " + name + ": " + s, ex);
        }
    }

    private static int nonNegInt(String s, String name) {
        try {
            int v = Integer.parseInt(s.trim());
            if (v < 0) throw new IllegalArgumentException(name + " must be >= 0: " + v);
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid integer for " + name + ": " + s, ex);
        }
    }

    private static boolean bool(String s, String name) {
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1", "yes" -> true;
            case "false", "0", "no" -> false;
            default -> throw new IllegalArgumentException("Invalid boolean for " + name + ": " + s);
        };
    }

    /**
     * Parses {@code budgetMode} (plan 2026-09-04). Case-insensitive on the way in and mapped to
     * the enum constant, the same convention {@code studyArea} uses
     * ({@code StudyArea.valueOf(raw.trim().toUpperCase())}); the loud, allowed-set-naming failure
     * message is the {@link #bool(String, String)} convention. {@code valueOf} alone would name
     * the bad value but not what IS allowed, and a typo here silently switching the budget off
     * would produce a run that looks like it used the feature and did not.
     */
    private static hagrid.lausitz.modular.Modular.BudgetMode budgetMode(String s, String name) {
        String raw = s.trim();
        for (hagrid.lausitz.modular.Modular.BudgetMode m
                : hagrid.lausitz.modular.Modular.BudgetMode.values()) {
            if (m.name().equalsIgnoreCase(raw)) {
                return m;
            }
        }
        StringBuilder allowed = new StringBuilder();
        for (hagrid.lausitz.modular.Modular.BudgetMode m
                : hagrid.lausitz.modular.Modular.BudgetMode.values()) {
            if (allowed.length() > 0) allowed.append(", ");
            allowed.append(m.name().toLowerCase(Locale.ROOT));
        }
        throw new IllegalArgumentException("Invalid " + name + ": '" + s + "' - allowed values are "
                + allowed + " (case-insensitive)");
    }

    /**
     * Parses a strictly positive, finite double (e.g. {@code budgetUrgencyLeadS}).
     *
     * <p>Zero is rejected, not clamped: a zero urgency lead would divide by zero in the ramp and,
     * worse, would silently restore the binary override the ramp exists to replace - a run that
     * looks configured and is not.
     */
    private static double positiveDouble(String s, String name) {
        try {
            double v = Double.parseDouble(s.trim());
            if (!(v > 0.0) || Double.isInfinite(v)) {
                throw new IllegalArgumentException(
                        name + " must be positive and finite: " + v);
            }
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid number for " + name + ": " + s, ex);
        }
    }

    /** Parses a SHARE: a double that must lie in [0.0, 1.0] (e.g. {@code budgetHeadroom}). */
    private static double shareDouble(String s, String name) {
        try {
            double v = Double.parseDouble(s.trim());
            if (!(v >= 0.0 && v <= 1.0)) {
                throw new IllegalArgumentException(
                        name + " is a SHARE and must lie in [0.0, 1.0]: " + v);
            }
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid number for " + name + ": " + s, ex);
        }
    }

    public static boolean parseBool(String s) {
        if (s == null) return false;
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1", "yes" -> true;
            default -> false;
        };
    }

    /**
     * Extracts the {@code writeDashboard} flag from each raw scenario spec.
     *
     * @param args raw CLI arguments (one spec per element)
     * @return boolean array aligned with {@code args}
     */
    public static boolean[] extractDashboardFlags(String[] args) {
        boolean[] flags = new boolean[args.length];
        for (int i = 0; i < args.length; i++) {
            for (String token : args[i].split(",")) {
                String[] kv = token.split("=", 2);
                if (kv.length == 2 && kv[0].trim().equalsIgnoreCase("writeDashboard")) {
                    flags[i] = parseBool(kv[1]);
                    break;
                }
            }
        }
        return flags;
    }

    private static double nonNegDouble(String s, String name) {
        try {
            double v = Double.parseDouble(s.trim());
            if (v < 0) throw new IllegalArgumentException(name + " must be >= 0: " + v);
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid number for " + name + ": " + s, ex);
        }
    }

    /** Plain long parse (any value allowed — a seed is just a seed). */
    private static long anyLong(String s, String name) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid long for " + name + ": " + s, ex);
        }
    }

    /** Finite double {@code >= 0} (a money amount); rejects NaN and infinity, unlike nonNegDouble. */
    private static double finiteNonNegDouble(String s, String name) {
        double v = nonNegDouble(s, name);
        if (!Double.isFinite(v)) {
            throw new IllegalArgumentException(name + " must be finite: " + s);
        }
        return v;
    }

    /** Plain double parse (negatives allowed — e.g. chiThreshold&lt;0 = closed gate); rejects NaN. */
    private static double anyDouble(String s, String name) {
        try {
            double v = Double.parseDouble(s.trim());
            if (Double.isNaN(v)) throw new IllegalArgumentException(name + " must not be NaN: " + s);
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid number for " + name + ": " + s, ex);
        }
    }

    private static void logDuration(String label, Instant start) {
        logDuration(label, Duration.between(start, Instant.now()));
    }

    static void logDuration(String label, Duration d) {
        // log4j only knows {} - the former {:02d} placeholders were printed literally
        log().info("{} completed in {}", label, String.format("%02d:%02d:%02d",
                d.toHours(), d.toMinutesPart(), d.toSecondsPart()));
    }
}
