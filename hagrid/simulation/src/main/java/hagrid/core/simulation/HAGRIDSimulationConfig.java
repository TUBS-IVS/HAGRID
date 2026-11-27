package hagrid.core.simulation;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import hagrid.core.HagridConfig;
import hagrid.core.HagridPaths;
import hagrid.hannover.HannoverPaths;
import hagrid.lausitz.LausitzPaths;
import hagrid.lausitz.modular.Modular;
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
    private final LausitzPaths lausitzPaths;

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
     * of being threaded through the constructor chain. See {@link #validateInputFiles()}.
     */
    private boolean overwriteCompletedRun = false;

    /**
     * Geographic study area for this scenario.
     */
    private final StudyArea studyArea;

    /**
     * DRT fleet size (number of vehicles). Only meaningful for DRT scenarios.
     */
    private final int fleetSize;

    /**
     * Default for {@code drtThreads}: what a 12-core-capped JVM got before the key existed
     * (MATSim defaults {@code DrtConfigGroup.numberOfThreads} to the available processors).
     */
    public static final int DEFAULT_DRT_THREADS = 12;

    private final int drtThreads;

    /**
     * Model-fidelity switch DRT-02 (spec 2026-11-17, key {@code incomeDependentMoney}, default
     * false = state before the key): income-dependent marginal utility of money with the native
     * reference income, see {@code hagrid.lausitz.simulation.IncomeDependentMoney}.
     */
    private final boolean incomeDependentMoney;

    /**
     * The native reference income the run actually used, recorded by the DRT inputs fingerprint
     * check (validation) or else by {@code IncomeDependentMoney.install} at run start, and
     * reused by the latter; for {@code run_metadata.json} as well; null while
     * not computed or when the switch is off. A run result, not a scenario parameter, hence not in
     * the constructor chain (same reasoning as {@link #overwriteCompletedRun}).
     */
    private Double incomeReference = null;

    /**
     * Model-fidelity switch DRT-03 (spec 2026-11-17, key {@code rideCongested}, default false =
     * state before the key): {@code ride} routed on the congested car travel time and with the
     * car travel disutility, see {@code hagrid.lausitz.simulation.RideCongested}.
     */
    private final boolean rideCongested;

    /**
     * Model-fidelity switch DRT-04 (spec 2026-11-17, key {@code accessEgressNative}, default false =
     * state before the key): network modes routed with walk access/egress legs to and from the
     * link ({@code accessEgressModeToLink}), see {@code hagrid.lausitz.simulation.AccessEgressNative}.
     */
    private final boolean accessEgressNative;

    /**
     * Model-fidelity switch PT-01 (spec 2026-11-17 section 4.1, key {@code ptBus}, default false =
     * state before the key): bus routes with a stop in the DRT service area stay in the schedule,
     * DRT access/egress stays restricted to rail stops (see {@code RailScheduleFilter}). Changes
     * the prepared transit artifacts, hence part of the DRT inputs fingerprint.
     */
    private final boolean ptBus;

    /**
     * Lausitz v2 fares (spec 2026-11-17 section 4.2, KPI-04; see
     * {@code hagrid.lausitz.drt.fare.DrtFareSettings}). Key {@code drtFare} in {pt, A, B}
     * (canonical spelling), default pt = native PtAndDrtFareModule.
     */
    private final String drtFare;

    /** Key {@code drtFareBSurchargeEur}: tariff B surcharge per pure DRT trip, default 1.00 EUR. */
    private final double drtFareBSurchargeEur;

    /** Key {@code drtAscOffset}: drt ASC = pt ASC + offset (utils), default 0. */
    private final double drtAscOffset;

    /** Key {@code parcelFareExempt}: 1c parcel agents ({@code parcel_} ids) pay no fare, default false. */
    private final boolean parcelFareExempt;

    /**
     * Key {@code paxStopTimes} (spec 2026-11-17 section 4.4; see {@code hagrid.lausitz.drt.PaxStopTimes})
     * in {legacy, harmann} (canonical spelling), default legacy = 60 s per stop.
     */
    private final String paxStopTimes;

    /**
     * Keys {@code drtMaxDetourAlpha} / {@code drtMaxAbsoluteDetourS} (spec 2026-11-17 section 4.12;
     * see {@code hagrid.lausitz.drt.PersonTypeConstraintSetChooser}): passenger in-vehicle time at
     * most alpha x direct and at most direct + absolute; 0 = off (default, both).
     */
    private final double drtMaxDetourAlpha;
    private final double drtMaxAbsoluteDetourS;
    /** Key {@code drtMaxPickupDelayS}: maxAllowedPickupDelay of the passenger set; +Infinity = off (default). */
    private final double drtMaxPickupDelayS;

    /**
     * Keys {@code drtRequestOpen} / {@code drtLastPickup} (spec 2026-11-17 section 7.2; see
     * {@code hagrid.lausitz.drt.ServiceWindow}): the DRT operating window in seconds; 0 / 86400 = off
     * (default).
     */
    private final double drtRequestOpenS;
    private final double drtLastPickupS;

    /**
     * Keys {@code drtStops} / {@code drtPaxMaxWalkM} (spec 2026-11-17 sections 4.3, 4.7; see
     * {@code hagrid.lausitz.drt.stops.DrtStops}): {@code door} (default, the native service-area stops for
     * everybody) or {@code virtual} (virtual stops for passengers within {@code drtPaxMaxWalkM}, parcels door
     * to door); the radius is NaN (unset) with {@code door}.
     */
    private final String drtStops;
    private final double drtPaxMaxWalkM;

    /**
     * Keys {@code chiGateForm} / {@code depotLoading} (spec 2026-11-17 section 4.13 SU-01, SU-03; see
     * {@code hagrid.lausitz.shareduse.ChiGateForm} / {@code DepotLoading}), drt_shareduse only: {@code legs}
     * / {@code parallel} (default, the state before the keys) or {@code marginal} / {@code additive}
     * (canonical spelling).
     */
    private final String chiGateForm;
    private final String depotLoading;

    /**
     * Key {@code modularDispatch} (spec 2026-11-17 section 4.8/10, audit MOD-01; see
     * {@code hagrid.lausitz.modular.ModularDispatchMode}), drt_modular only: {@code legacy} (default,
     * the state before the key) or {@code v2} (canonical spelling).
     */
    private final String modularDispatch;

    /**
     * Key {@code backgroundTraffic} (spec 2026-11-17 section 4.10, Teilplan C task C3; see
     * {@code hagrid.lausitz.simulation.BackgroundTraffic}), DRT concepts only: the output directory of the C2
     * background extractor, or empty (default, off: time-invariant network, the state before the key).
     */
    private final String backgroundTraffic;

    /**
     * Key {@code drtOff} (spec 2026-11-17 section 4.11, Teilplan C task C9), {@code drt_baseline} only: the
     * control arm without DRT (no DRT mode, no DRT feeder, no fleet file, drt not in mode choice; pt fares,
     * scoring, population, background traffic and the Baseline freight unchanged). Default false = the state
     * before the key.
     */
    private final boolean drtOff;

    /**
     * Key {@code fixFreezeLinks} (Teilplan C task C10b, user decision D1 = A), DRT concepts only: lengthen, at
     * network load, every car link on which the QSim kinematic-waves inflow accumulator freezes
     * ({@code hagrid.lausitz.simulation.FreezeLinks}). Default false = the state before the key.
     */
    private final boolean fixFreezeLinks;

    /**
     * Key {@code rebalancingDepotZones} (task B8b, user decision 2026-11-24 option A), DRT concepts with a fleet only:
     * the rebalancing zones also hold the grid cells of the depot links ({@code hagrid.lausitz.drt.RebalancingDepotZones}).
     * Default false = the state before the key.
     */
    private final boolean rebalancingDepotZones;

    /**
     * Key {@code drtEnforceRideCap} (task DC, user decision 2026-11-24 option B), DRT concepts with a fleet only: an
     * insertion is infeasible when it pushes a passenger already in the schedule past that passenger's own
     * maxRideDuration ({@code hagrid.lausitz.drt.RideCapModule}). Default false = the state before the key.
     */
    private final boolean drtEnforceRideCap;

    /**
     * Keys {@code tourFoldCeilingS} / {@code tourFoldBudgetS} (user decision 2026-11-26), drt_modular only: with a
     * ceiling above {@code maxTourDurationSeconds} that cap is a target, and a depot's tours are folded up to the
     * ceiling when the other tours can take a tour's stops ({@code hagrid.lausitz.freight.TourFolding}); the budget
     * is the excess over the target one saved tour is worth. Ceiling 0 (default) = the state before the keys.
     */
    private final int tourFoldCeilingSeconds;
    private final int tourFoldBudgetSeconds;

    /** Run-time fact, not a key: see {@link #getDrtPathSearch()}. */
    private String drtPathSearch;

    /**
     * Key {@code parcelSubmitOrder} (user decision 2026-11-27), drt_sharedUse with parcel agents only: which parcel
     * sub-load gets which submit time inside the submit window
     * ({@code hagrid.lausitz.shareduse.ParcelAgentGenerator.SubmitOrder}). Acts in the preparation step, hence part
     * of the DRT inputs fingerprint. Default {@code random} = the state before the key.
     */
    private final String parcelSubmitOrder;

    /** Rule key and number of patched links the run verified ({@code fixFreezeLinks}); set by the runner. */
    private String freezeLinksRule = null;
    private Integer freezeLinksPatched = null;

    /** SHA-256 of the loaded change-event file and the C2 {@code bg_version}; set by the runner, null when off. */
    private String backgroundTrafficNceSha256 = null;
    private String backgroundTrafficBgVersion = null;

    /**
     * The preprocessed bound and reserve of the operating window this run uses (window on only), set by
     * the runner from the inputs fingerprint ({@code ServiceWindow.boundsForRun}) and read by
     * {@code RunMetadataWriter}; null when off or not resolved yet.
     */
    private hagrid.lausitz.drt.ServiceWindow.Bounds serviceWindowBounds = null;

    /**
     * Whether a DRT run also carries the offline-routed LMD carriers in the SAME Controler
     * (the "married" Baseline). Only meaningful when {@link #isDrtScenario()} is true.
     */
    private final boolean drtWithFreight;

    /**
     * Scenario option {@code kpiDashboard} (default true): whether to build the Python
     * KPI dashboard after the run completes.
     */
    private final boolean kpiDashboard;

    /**
     * χ-gate threshold (seconds): the maximum acceptable DRIVE-only added vehicle time for a
     * single parcel insertion — the gate subtracts the request's own depot-pickup dwell from the
     * PICKUP leg's time loss and its door dwell from the DROPOFF leg's, each clamped at 0, before
     * comparing (rev. 2026-07-27, per-leg since 2026-08-13). &lt; 0 = gate
     * closed (rejects all parcels; leakage-control probe). Only meaningful for
     * {@code DRT_SHAREDUSE}, where it is passed to {@code SharedUseModule}'s
     * {@code ChiGateInsertionCostCalculator}; harmless for every other concept.
     *
     * <p><b>Output-collision warning (I2/M5):</b> this value is NOT part of the runId
     * ({@code CONCEPT_date[_tag]}), and MATSim deletes an existing output directory at startup —
     * so the {@code tag} MUST encode the sweep point (e.g. {@code tag=chi600}) or two χ sweep
     * runs will silently overwrite each other. {@code SimulationRunnerUtils.parseScenario}
     * rejects a {@code DRT_SHAREDUSE} spec with a blank tag for exactly this reason, and
     * {@code RunMetadataWriter} persists the value as {@code chi_threshold} in
     * {@code run_metadata.json} so finished runs stay attributable.</p>
     */
    private final double chiThreshold;

    /**
     * Reference-run switch (default {@code false}): when {@code true}, a {@code DRT_SHAREDUSE}
     * run skips the parcel-subpopulation injection entirely, yielding an 8-seat DRT with the
     * Shared-Use module stack installed but inert (no parcel ever exists to gate, retry or
     * count). This is the leakage control for the χ→0 validation (Task 10 / D10 (e)): comparing
     * its pax KPIs against a χ=0 run (parcels present but never boarding) isolates exactly one
     * variable — the mere presence of parcel-agents in the QSim — with everything else held
     * identical. Ignored for every non-{@code DRT_SHAREDUSE} concept (they never inject parcels).
     */
    private final boolean noParcels;

    /**
     * MATSim global random seed; vary for error-band replicate runs. Applied to
     * {@code config.global().setRandomSeed(...)} on every simulation path (review F3);
     * default 1337. The jsprit seed is a separate system-property override and is NOT
     * affected. Persisted as {@code matsim_seed} in {@code run_metadata.json} so
     * sweep/error-band assembly can bind replicates to their seed.
     */
    private final long seed;

    /**
     * Passenger-first dispatch gate (design D6, spec §6.1): the DRT_MODULAR tour dispatcher only
     * commits a vehicle to a freight excursion while the idle-vehicle SHARE strictly exceeds this
     * threshold. {@code 0.0} dispatches whenever any vehicle is idle; {@code 1.0} is the
     * never-dispatch control arm. Only meaningful for {@code DRT_MODULAR}, harmless otherwise.
     */
    private final double idleThreshold;

    /**
     * Jsprit tour-duration cap in seconds (design D5): the maximum route duration a single
     * DRT_MODULAR freight excursion may plan for. Default {@link Modular#DEFAULT_MAX_TOUR_DURATION_S}
     * (3.5h); 25200 (7h) is the control arm. Only meaningful for {@code DRT_MODULAR}, harmless
     * otherwise.
     */
    private final int maxTourDurationSeconds;

    /**
     * District-based depot assignment (spec 2026-08-17): site names (see
     * {@code DrtDepotReader.readBySite}) that stay open for the INTEGRATED arms (1c/1d). Empty
     * list means every depot in the depot CSV stays open. Order follows the user's input
     * (determinism). Ignored by the Baseline, which keeps one depot per provider.
     */
    private final List<String> openDepots;

    /**
     * District-based depot assignment (spec 2026-08-17): job ceiling per district before a
     * catchment is split. Default 300. 1d-only concept ({@code DRT_MODULAR}) — 1c never splits a
     * district (spec D8), so this field is ignored there.
     */
    private final int maxJobsPerDistrict;
    /** DRT_MODULAR only: concurrency cap on vehicles committed to freight; 0 = unlimited. */
    private final int maxConcurrentFreight;
    /** DRT_MODULAR only: dispatch windows; empty = always open. */
    private final List<Modular.DispatchWindow> freightWindows;
    /** DRT_MODULAR only: self-referential capacity budget (plan 2026-09-04); OFF = default. */
    private final Modular.BudgetMode budgetMode;
    /** DRT_MODULAR only: {@code k}, the number of completed iterations the profile averages over. */
    private final int budgetSmoothing;
    /** DRT_MODULAR only: reserve as a SHARE of fleet size, in [0,1]. */
    private final double budgetHeadroom;
    /** DRT_MODULAR only: slack over which urgency ramps to the full reserve, in seconds. */
    private final double budgetUrgencyLeadS;

    /**
     * Creates a new scenario configuration, defaulting to {@link StudyArea#HANNOVER} and fleet size 50.
     *
     * @param concept          scenario concept name
     * @param date             simulation date
     * @param maxIterations    maximum number of MATSim iterations
     * @param jspritIterations maximum number of jsprit iterations
     * @param tag              optional version tag (null or empty to disable)
     * @throws NullPointerException     if concept or date is null
     * @throws IllegalArgumentException if maxIterations &lt; 0; if maxIterations == 0 and the concept is not
     *                                  {@code LMD_BASELINE}; or if jspritIterations is not positive (&gt;= 1)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag) {
        this(concept, date, maxIterations, jspritIterations,
                zoneBasedCachingEnabled, zoneBasedCachingThresholdMeters,
                uTurnPenaltyCost, tag, StudyArea.HANNOVER, 50);
    }

    /**
     * Creates a new scenario configuration with explicit study area and DRT fleet size.
     *
     * @param concept          scenario concept name
     * @param date             simulation date
     * @param maxIterations    maximum number of MATSim iterations
     * @param jspritIterations maximum number of jsprit iterations
     * @param tag              optional version tag (null or empty to disable)
     * @param studyArea        geographic study area
     * @param fleetSize        DRT fleet size (number of vehicles)
     * @throws NullPointerException     if concept, date, or studyArea is null
     * @throws IllegalArgumentException if maxIterations &lt; 0; if maxIterations == 0 and the concept is not
     *                                  {@code LMD_BASELINE}; or if jspritIterations is not positive (&gt;= 1)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize) {
        this(concept, date, maxIterations, jspritIterations,
                zoneBasedCachingEnabled, zoneBasedCachingThresholdMeters,
                uTurnPenaltyCost, tag, studyArea, fleetSize, /*drtWithFreight*/ true);
    }

    /**
     * Creates a new scenario configuration with explicit study area, DRT fleet size, and
     * married-freight flag, defaulting {@code kpiDashboard} to {@code true}.
     *
     * @param concept          scenario concept name
     * @param date             simulation date
     * @param maxIterations    maximum number of MATSim iterations
     * @param jspritIterations maximum number of jsprit iterations
     * @param tag              optional version tag (null or empty to disable)
     * @param studyArea        geographic study area
     * @param fleetSize        DRT fleet size (number of vehicles)
     * @param drtWithFreight   whether a DRT run also carries the offline-routed LMD carriers
     *                         (married Baseline); ignored for non-DRT concepts
     * @throws NullPointerException     if concept, date, or studyArea is null
     * @throws IllegalArgumentException if maxIterations &lt; 0; if maxIterations == 0 and the concept is not
     *                                  {@code LMD_BASELINE}; or if jspritIterations is not positive (&gt;= 1)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight) {
        this(concept, date, maxIterations, jspritIterations,
                zoneBasedCachingEnabled, zoneBasedCachingThresholdMeters,
                uTurnPenaltyCost, tag, studyArea, fleetSize, drtWithFreight, /*kpiDashboard*/ true);
    }

    /**
     * Creates a new scenario configuration with explicit study area, DRT fleet size,
     * married-freight flag, and KPI-dashboard trigger.
     *
     * @param concept          scenario concept name
     * @param date             simulation date
     * @param maxIterations    maximum number of MATSim iterations
     * @param jspritIterations maximum number of jsprit iterations
     * @param tag              optional version tag (null or empty to disable)
     * @param studyArea        geographic study area
     * @param fleetSize        DRT fleet size (number of vehicles)
     * @param drtWithFreight   whether a DRT run also carries the offline-routed LMD carriers
     *                         (married Baseline); ignored for non-DRT concepts
     * @param kpiDashboard     whether to build the Python KPI dashboard after the run completes
     * @throws NullPointerException     if concept, date, or studyArea is null
     * @throws IllegalArgumentException if maxIterations &lt; 0; if maxIterations == 0 and the concept is not
     *                                  {@code LMD_BASELINE}; or if jspritIterations is not positive (&gt;= 1)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard) {
        this(concept, date, maxIterations, jspritIterations,
                zoneBasedCachingEnabled, zoneBasedCachingThresholdMeters,
                uTurnPenaltyCost, tag, studyArea, fleetSize, drtWithFreight, kpiDashboard,
                /*chiThreshold*/ 600.0);
    }

    /**
     * Creates a new scenario configuration with explicit study area, DRT fleet size,
     * married-freight flag, KPI-dashboard trigger, and χ-gate threshold.
     *
     * @param concept          scenario concept name
     * @param date             simulation date
     * @param maxIterations    maximum number of MATSim iterations
     * @param jspritIterations maximum number of jsprit iterations
     * @param tag              optional version tag (null or empty to disable)
     * @param studyArea        geographic study area
     * @param fleetSize        DRT fleet size (number of vehicles)
     * @param drtWithFreight   whether a DRT run also carries the offline-routed LMD carriers
     *                         (married Baseline); ignored for non-DRT concepts
     * @param kpiDashboard     whether to build the Python KPI dashboard after the run completes
     * @param chiThreshold     χ-gate threshold (seconds, detour-only; &lt; 0 = gate closed,
     *                         rejects all parcels); only meaningful for {@code DRT_SHAREDUSE}
     * @throws NullPointerException     if concept, date, or studyArea is null
     * @throws IllegalArgumentException if maxIterations &lt; 0; if maxIterations == 0 and the concept is not
     *                                  {@code LMD_BASELINE}; or if jspritIterations is not positive (&gt;= 1)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, /*noParcels*/ false);
    }

    /**
     * Creates a new scenario configuration with the {@link #noParcels} reference-run switch,
     * defaulting the MATSim random {@code seed} to 1337.
     *
     * @param noParcels when {@code true}, a {@code DRT_SHAREDUSE} run skips parcel injection
     *                  (leakage control for the χ→0 validation, D10 (e)); ignored otherwise
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, /*seed*/ 1337L);
    }

    /**
     * Creates a new scenario configuration with the MATSim global random {@code seed} (review F3),
     * defaulting {@code idleThreshold} / {@code maxTourDurationSeconds} to
     * {@link Modular#DEFAULT_IDLE_THRESHOLD} / {@link Modular#DEFAULT_MAX_TOUR_DURATION_S}.
     *
     * @param seed MATSim global random seed; vary for error-band replicate runs
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed,
                Modular.DEFAULT_IDLE_THRESHOLD, Modular.DEFAULT_MAX_TOUR_DURATION_S);
    }

    /**
     * Creates a new scenario configuration with the DRT_MODULAR (1d) dispatch-gate/tour-cap keys,
     * {@code idleThreshold} and {@code maxTourDurationSeconds}, defaulting the INTEGRATED-arm
     * district-based depot assignment keys ({@code openDepots} to "every depot open",
     * {@code maxJobsPerDistrict} to 300).
     *
     * @param idleThreshold           passenger-first dispatch gate (design D6); must be in
     *                                {@code [0.0, 1.0]} ({@code 1.0} = never-dispatch control arm)
     * @param maxTourDurationSeconds  jsprit tour-duration cap in seconds (design D5); must be positive
     * @throws IllegalArgumentException if {@code idleThreshold} is outside {@code [0.0, 1.0]} or
     *                                  {@code maxTourDurationSeconds} is not positive
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, List.of(), 300,
                Modular.DEFAULT_MAX_CONCURRENT_FREIGHT, List.of());
    }

    /**
     * Fullest constructor: adds the INTEGRATED-arm (1c/1d) district-based depot assignment keys
     * (spec 2026-08-17), {@code openDepots} and {@code maxJobsPerDistrict}, on top of every other
     * parameter. All shorter constructors default {@code openDepots} to "every depot open" (empty
     * list) and {@code maxJobsPerDistrict} to 300.
     *
     * @param openDepots         site names (see {@code DrtDepotReader.readBySite}) that stay open;
     *                           {@code null}/empty opens every depot in the depot CSV. Order is
     *                           preserved (determinism). Ignored by the Baseline, which keeps one
     *                           depot per provider.
     * @param maxJobsPerDistrict job ceiling per district before a catchment is split; must be
     *                           positive. 1d-only concept ({@code DRT_MODULAR}) — 1c never splits
     *                           a district (spec D8).
     * @throws IllegalArgumentException if {@code idleThreshold} is outside {@code [0.0, 1.0]}, if
     *                                  {@code maxTourDurationSeconds} is not positive, or if
     *                                  {@code maxJobsPerDistrict} is not positive
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict,
                Modular.DEFAULT_MAX_CONCURRENT_FREIGHT, List.of());
    }

    /**
     * Adds the two-wave freight-dispatch keys (2026-08-30) on top of every other parameter. All
     * shorter constructors default {@code maxConcurrentFreight} to 0 (unlimited) and
     * {@code freightWindows} to empty (always open), i.e. to the behaviour before that date; this
     * one defaults the self-referential capacity-budget keys (plan 2026-09-04) to
     * {@link Modular#DEFAULT_BUDGET_MODE} (OFF) / {@link Modular#DEFAULT_BUDGET_SMOOTHING} /
     * {@link Modular#DEFAULT_BUDGET_HEADROOM}.
     *
     * @param maxConcurrentFreight max vehicles holding an unperformed freight task, 0 = unlimited
     * @param freightWindows       dispatch windows; empty = always open
     * @throws IllegalArgumentException if {@code maxConcurrentFreight} is negative
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict,
                maxConcurrentFreight, freightWindows,
                Modular.DEFAULT_BUDGET_MODE, Modular.DEFAULT_BUDGET_SMOOTHING,
                Modular.DEFAULT_BUDGET_HEADROOM);
    }

    /**
     * Fullest constructor: adds the self-referential capacity-budget keys (plan 2026-09-04) on top
     * of every other parameter. All shorter constructors default them to
     * {@link Modular#DEFAULT_BUDGET_MODE} (OFF), {@link Modular#DEFAULT_BUDGET_SMOOTHING} (5) and
     * {@link Modular#DEFAULT_BUDGET_HEADROOM} (0.15), i.e. to the behaviour before that date -
     * with the budget OFF the last two are inert.
     *
     * <p>Validated HERE rather than in the dispatcher, so a bad value fails at wiring time instead
     * of on the first tick of a 16 h mobsim.</p>
     *
     * @param budgetMode      {@code OFF} (default) or {@code SELFREF}; {@code null} means OFF
     * @param budgetSmoothing {@code k}, the number of completed iterations the passenger-load
     *                        profile averages over; must be &gt;= 1
     * @param budgetHeadroom  reserve as a SHARE of fleet size, must lie in {@code [0,1]}
     * @param budgetUrgencyLeadS seconds of remaining slack over which a pending tour's urgency
     *                        ramps from 0 to the full reserve (plan 2026-09-05); must be positive
     * @throws IllegalArgumentException if {@code budgetSmoothing} is &lt; 1,
     *                                  {@code budgetHeadroom} is outside {@code [0,1]} or
     *                                  {@code budgetUrgencyLeadS} is not positive
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom,
                Modular.DEFAULT_BUDGET_URGENCY_LEAD_S);
    }

    /**
     * Adds the urgency ramp's lead time (plan 2026-09-05). The overload above keeps
     * every pre-2026-09-05 caller compiling against the default lead, so a test or tool that does
     * not care about the ramp does not have to name it. Uses {@link #DEFAULT_DRT_THREADS}.
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                DEFAULT_DRT_THREADS);
    }

    /**
     * Adds the DRT thread count (Lausitz v2, spec section 4.6). Runtime setting, not part of the
     * DRT inputs fingerprint. Model-fidelity switches off.
     *
     * @param drtThreads {@code DrtConfigGroup.numberOfThreads}; must be &gt;= 1
     * @throws IllegalArgumentException if {@code drtThreads} is &lt; 1
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, false);
    }

    /**
     * Adds the model-fidelity switch DRT-02 (Lausitz v2, spec 2026-11-17); DRT-03 off.
     *
     * @param incomeDependentMoney income-dependent marginal utility of money with the native
     *                             reference income ({@code incomeDependentMoney} key)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, false);
    }

    /**
     * Adds the model-fidelity switch DRT-03 (Lausitz v2, spec 2026-11-17); DRT-04 off.
     *
     * @param rideCongested {@code ride} routed on the congested car travel time and with the car
     *                      travel disutility ({@code rideCongested} key)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, false);
    }

    /**
     * Adds the model-fidelity switch DRT-04 (Lausitz v2, spec 2026-11-17); PT-01 off.
     *
     * @param accessEgressNative network modes with walk access/egress legs
     *                           ({@code accessEgressNative} key)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, false);
    }

    /**
     * Adds the model-fidelity switch PT-01 (Lausitz v2, spec 2026-11-17); fares native.
     *
     * @param ptBus bus routes in the service area, DRT feeder to rail stops only
     *              ({@code ptBus} key)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                "pt", hagrid.lausitz.drt.fare.DrtFareSettings.DEFAULT_SURCHARGE_B_EUR, 0.0, false);
    }

    /**
     * Adds the Lausitz v2 fare keys (spec 2026-11-17 section 4.2, KPI-04); passenger stop times legacy.
     *
     * @param drtFare              {@code drtFare}: pt, A or B (case-insensitive, stored canonical)
     * @param drtFareBSurchargeEur {@code drtFareBSurchargeEur}: finite, >= 0
     * @param drtAscOffset         {@code drtAscOffset}: finite
     * @param parcelFareExempt     {@code parcelFareExempt}
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt,
                hagrid.lausitz.drt.PaxStopTimes.LEGACY.key());
    }

    /**
     * Adds the Lausitz v2 passenger stop times (spec 2026-11-17 section 4.4); detour limit off.
     *
     * @param paxStopTimes {@code paxStopTimes}: legacy or harmann (case-insensitive, stored canonical)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes, 0.0, 0.0);
    }

    /**
     * Adds the Lausitz v2 passenger detour limit (spec 2026-11-17 section 4.12); pickup delay off.
     *
     * @param drtMaxDetourAlpha     {@code drtMaxDetourAlpha}: 0 (off) or finite and >= 1
     * @param drtMaxAbsoluteDetourS {@code drtMaxAbsoluteDetourS}: finite, >= 0 (0 = off)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, hagrid.lausitz.drt.DrtConfigComposer.PICKUP_DELAY_OFF);
    }

    /**
     * Adds the passenger pickup-delay bound {@code drtMaxPickupDelayS} (spec 2026-11-17 section 4.12,
     * B5 fix round); DRT operating window off.
     *
     * @param drtMaxPickupDelayS {@code drtMaxPickupDelayS}: +Infinity (off) or finite and >= 0;
     *                           finite needs {@code drtMaxDetourAlpha > 0}
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS,
                hagrid.lausitz.drt.ServiceWindow.OFF.requestOpen(), hagrid.lausitz.drt.ServiceWindow.OFF.lastPickup());
    }

    /**
     * Adds the DRT operating window {@code drtRequestOpen} / {@code drtLastPickup} (spec 2026-11-17
     * section 7.2, Teilplan B task B6); {@code drtStops=door}.
     *
     * @param drtRequestOpenS {@code drtRequestOpen}: first admissible departure, s (0 = default)
     * @param drtLastPickupS  {@code drtLastPickup}: last admissible departure and latest planned pickup, s
     *                        (86400 = default, window off)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                hagrid.lausitz.drt.stops.DrtStops.DOOR.key(), hagrid.lausitz.drt.stops.DrtStops.PAX_MAX_WALK_UNSET);
    }

    /**
     * Adds the stop keys {@code drtStops} / {@code drtPaxMaxWalkM} (spec 2026-11-17 sections 4.3, 4.7,
     * Teilplan B task B7); {@code chiGateForm=legs}, {@code depotLoading=parallel}.
     *
     * @param drtStops       {@code drtStops}: {@code door} (default) or {@code virtual}
     * @param drtPaxMaxWalkM {@code drtPaxMaxWalkM}: passenger router radius in m, required with
     *                       {@code virtual}, NaN (unset) with {@code door}
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                drtStops, drtPaxMaxWalkM,
                hagrid.lausitz.shareduse.ChiGateForm.LEGS.key(), hagrid.lausitz.shareduse.DepotLoading.PARALLEL.key());
    }

    /**
     * Adds the 1c keys {@code chiGateForm} / {@code depotLoading} (spec 2026-11-17 section 4.13 SU-01,
     * SU-03, Teilplan B task B9); {@code modularDispatch=legacy}.
     *
     * @param chiGateForm  {@code chiGateForm}: {@code legs} (default) or {@code marginal}
     * @param depotLoading {@code depotLoading}: {@code parallel} (default) or {@code additive}
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM,
                          String chiGateForm, String depotLoading) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                drtStops, drtPaxMaxWalkM, chiGateForm, depotLoading,
                hagrid.lausitz.modular.ModularDispatchMode.LEGACY.key());
    }

    /**
     * Adds the 1d key {@code modularDispatch} (spec 2026-11-17 section 4.8/10, audit MOD-01, Teilplan B task
     * B10); {@code backgroundTraffic} off.
     *
     * @param modularDispatch {@code modularDispatch}: {@code legacy} (default) or {@code v2}
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM,
                          String chiGateForm, String depotLoading, String modularDispatch) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                drtStops, drtPaxMaxWalkM, chiGateForm, depotLoading, modularDispatch, "");
    }

    /**
     * Adds the key {@code backgroundTraffic} (spec 2026-11-17 section 4.10, Teilplan C task C3); {@code drtOff}
     * off.
     *
     * @param backgroundTraffic {@code backgroundTraffic}: output directory of the C2 extractor, or empty /
     *                          null (default, off)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM,
                          String chiGateForm, String depotLoading, String modularDispatch,
                          String backgroundTraffic) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                drtStops, drtPaxMaxWalkM, chiGateForm, depotLoading, modularDispatch, backgroundTraffic, false);
    }

    /**
     * Adds the key {@code drtOff} (spec 2026-11-17 section 4.11, Teilplan C task C9); {@code fixFreezeLinks} off.
     *
     * @param drtOff {@code drtOff}: true = control arm without DRT ({@code drt_baseline}, fleet 0, every DRT-only
     *               value at its default); false (default) = the state before the key
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM,
                          String chiGateForm, String depotLoading, String modularDispatch,
                          String backgroundTraffic, boolean drtOff) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                drtStops, drtPaxMaxWalkM, chiGateForm, depotLoading, modularDispatch, backgroundTraffic, drtOff,
                false);
    }

    /**
     * Adds the key {@code fixFreezeLinks} (Teilplan C task C10b); {@code rebalancingDepotZones} off.
     *
     * @param fixFreezeLinks {@code fixFreezeLinks}: true = lengthen the QSim freeze links at network load (DRT
     *                       concepts only); false (default) = the state before the key
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM,
                          String chiGateForm, String depotLoading, String modularDispatch,
                          String backgroundTraffic, boolean drtOff, boolean fixFreezeLinks) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                drtStops, drtPaxMaxWalkM, chiGateForm, depotLoading, modularDispatch, backgroundTraffic, drtOff,
                fixFreezeLinks, false);
    }

    /**
     * Adds the key {@code rebalancingDepotZones} (task B8b); {@code drtEnforceRideCap} off.
     *
     * @param rebalancingDepotZones {@code rebalancingDepotZones}: true = the rebalancing zones also hold the
     *                              cells of the depot links ({@code hagrid.lausitz.drt.RebalancingDepotZones}; DRT
     *                              concepts with a fleet only); false (default) = the state before the key
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM,
                          String chiGateForm, String depotLoading, String modularDispatch,
                          String backgroundTraffic, boolean drtOff, boolean fixFreezeLinks,
                          boolean rebalancingDepotZones) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                drtStops, drtPaxMaxWalkM, chiGateForm, depotLoading, modularDispatch, backgroundTraffic, drtOff,
                fixFreezeLinks, rebalancingDepotZones, false);
    }

    /**
     * Adds the key {@code drtEnforceRideCap} (task DC); no tour folding.
     *
     * @param drtEnforceRideCap {@code drtEnforceRideCap}: true = an insertion may not push a passenger already in
     *                          the schedule past that passenger's own maxRideDuration
     *                          ({@code hagrid.lausitz.drt.RideCapModule}; DRT concepts with a fleet only);
     *                          false (default) = the state before the key
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM,
                          String chiGateForm, String depotLoading, String modularDispatch,
                          String backgroundTraffic, boolean drtOff, boolean fixFreezeLinks,
                          boolean rebalancingDepotZones, boolean drtEnforceRideCap) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                drtStops, drtPaxMaxWalkM, chiGateForm, depotLoading, modularDispatch, backgroundTraffic, drtOff,
                fixFreezeLinks, rebalancingDepotZones, drtEnforceRideCap, 0, Modular.DEFAULT_TOUR_FOLD_BUDGET_S);
    }

    /**
     * Adds the keys {@code tourFoldCeilingS} / {@code tourFoldBudgetS} (user decision 2026-11-26);
     * {@code parcelSubmitOrder=random}.
     *
     * @param tourFoldCeilingSeconds {@code tourFoldCeilingS}: 0 (default) = the tour duration cap is hard, the
     *                               state before the key; above {@code maxTourDurationSeconds} = that cap is a
     *                               target and a depot's tours are folded up to this hard ceiling
     *                               ({@code hagrid.lausitz.freight.TourFolding}; drt_modular only)
     * @param tourFoldBudgetSeconds  {@code tourFoldBudgetS}: seconds over the target one saved tour is worth;
     *                               read only when folding
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM,
                          String chiGateForm, String depotLoading, String modularDispatch,
                          String backgroundTraffic, boolean drtOff, boolean fixFreezeLinks,
                          boolean rebalancingDepotZones, boolean drtEnforceRideCap,
                          int tourFoldCeilingSeconds, int tourFoldBudgetSeconds) {
        this(concept, date, maxIterations, jspritIterations, zoneBasedCachingEnabled,
                zoneBasedCachingThresholdMeters, uTurnPenaltyCost, tag, studyArea, fleetSize,
                drtWithFreight, kpiDashboard, chiThreshold, noParcels, seed, idleThreshold,
                maxTourDurationSeconds, openDepots, maxJobsPerDistrict, maxConcurrentFreight,
                freightWindows, budgetMode, budgetSmoothing, budgetHeadroom, budgetUrgencyLeadS,
                drtThreads, incomeDependentMoney, rideCongested, accessEgressNative, ptBus,
                drtFare, drtFareBSurchargeEur, drtAscOffset, parcelFareExempt, paxStopTimes,
                drtMaxDetourAlpha, drtMaxAbsoluteDetourS, drtMaxPickupDelayS, drtRequestOpenS, drtLastPickupS,
                drtStops, drtPaxMaxWalkM, chiGateForm, depotLoading, modularDispatch, backgroundTraffic, drtOff,
                fixFreezeLinks, rebalancingDepotZones, drtEnforceRideCap, tourFoldCeilingSeconds,
                tourFoldBudgetSeconds, hagrid.lausitz.shareduse.ParcelAgentGenerator.SubmitOrder.RANDOM.key());
    }

    /**
     * Fullest form: adds the key {@code parcelSubmitOrder} (user decision 2026-11-27).
     *
     * @param parcelSubmitOrder {@code parcelSubmitOrder}: {@code random} (default) = the state before the key;
     *                          {@code sweep} = per depot the parcel sub-loads are submitted in the order of
     *                          the angle of their stop around the depot, evenly over the unchanged submit
     *                          window (drt_sharedUse with parcel agents only)
     */
    public HAGRIDSimulationConfig(String concept, LocalDate date, int maxIterations, int jspritIterations,
                          boolean zoneBasedCachingEnabled, double zoneBasedCachingThresholdMeters,
                          double uTurnPenaltyCost, String tag, StudyArea studyArea, int fleetSize,
                          boolean drtWithFreight, boolean kpiDashboard, double chiThreshold,
                          boolean noParcels, long seed, double idleThreshold, int maxTourDurationSeconds,
                          List<String> openDepots, int maxJobsPerDistrict,
                          int maxConcurrentFreight, List<Modular.DispatchWindow> freightWindows,
                          Modular.BudgetMode budgetMode, int budgetSmoothing, double budgetHeadroom,
                          double budgetUrgencyLeadS, int drtThreads, boolean incomeDependentMoney,
                          boolean rideCongested, boolean accessEgressNative, boolean ptBus,
                          String drtFare, double drtFareBSurchargeEur, double drtAscOffset,
                          boolean parcelFareExempt, String paxStopTimes,
                          double drtMaxDetourAlpha, double drtMaxAbsoluteDetourS, double drtMaxPickupDelayS,
                          double drtRequestOpenS, double drtLastPickupS,
                          String drtStops, double drtPaxMaxWalkM,
                          String chiGateForm, String depotLoading, String modularDispatch,
                          String backgroundTraffic, boolean drtOff, boolean fixFreezeLinks,
                          boolean rebalancingDepotZones, boolean drtEnforceRideCap,
                          int tourFoldCeilingSeconds, int tourFoldBudgetSeconds, String parcelSubmitOrder) {
        hagrid.lausitz.shareduse.ParcelAgentGenerator.SubmitOrder submitOrder =
                hagrid.lausitz.shareduse.ParcelAgentGenerator.SubmitOrder.fromKey(parcelSubmitOrder);
        if (submitOrder != hagrid.lausitz.shareduse.ParcelAgentGenerator.SubmitOrder.RANDOM) {
            // The parser rejects the key elsewhere; this guards a programmatic config.
            boolean sharedUse = HagridConfig.Scenario.tryParse(concept)
                    .map(s -> s == HagridConfig.Scenario.DRT_SHAREDUSE).orElse(false);
            if (!sharedUse || noParcels) {
                throw new IllegalArgumentException("parcelSubmitOrder=" + submitOrder.key() + " acts on the parcel"
                        + " agents of drt_sharedUse only, not on concept '" + concept + "'"
                        + (sharedUse ? " with noParcels=true" : ""));
            }
        }
        this.parcelSubmitOrder = submitOrder.key();
        if (tourFoldCeilingSeconds < 0) {
            throw new IllegalArgumentException("tourFoldCeilingS must be >= 0: " + tourFoldCeilingSeconds);
        }
        if (tourFoldCeilingSeconds > 0) {
            // The parser rejects these elsewhere; this guards a programmatic config.
            boolean modular = HagridConfig.Scenario.tryParse(concept)
                    .map(s -> s == HagridConfig.Scenario.DRT_MODULAR).orElse(false);
            if (!modular) {
                throw new IllegalArgumentException("tourFoldCeilingS=" + tourFoldCeilingSeconds + " acts on the"
                        + " jsprit tour plan of drt_modular only, not on concept '" + concept + "'");
            }
            if (tourFoldCeilingSeconds <= maxTourDurationSeconds) {
                throw new IllegalArgumentException("tourFoldCeilingS=" + tourFoldCeilingSeconds + " must be above"
                        + " maxTourDuration=" + maxTourDurationSeconds + ", the target of the folded tours");
            }
            if (tourFoldBudgetSeconds <= 0) {
                throw new IllegalArgumentException("tourFoldBudgetS must be positive: " + tourFoldBudgetSeconds);
            }
        }
        this.tourFoldCeilingSeconds = tourFoldCeilingSeconds;
        this.tourFoldBudgetSeconds = tourFoldBudgetSeconds;
        if (drtEnforceRideCap) {
            // The parser rejects the key elsewhere; this guards a programmatic config.
            boolean drt = HagridConfig.Scenario.tryParse(concept).map(HagridConfig.Scenario::isDrt).orElse(false);
            if (!drt || drtOff) {
                throw new IllegalArgumentException("drtEnforceRideCap=true acts on the insertion of the Lausitz"
                        + " DRT fleet only, not on concept '" + concept + "'" + (drtOff ? " with drtOff=true" : ""));
            }
        }
        this.drtEnforceRideCap = drtEnforceRideCap;
        if (rebalancingDepotZones) {
            // The parser rejects the key elsewhere; this guards a programmatic config.
            boolean drt = HagridConfig.Scenario.tryParse(concept).map(HagridConfig.Scenario::isDrt).orElse(false);
            if (!drt || drtOff) {
                throw new IllegalArgumentException("rebalancingDepotZones=true acts on the rebalancing of the Lausitz"
                        + " DRT fleet only, not on concept '" + concept + "'" + (drtOff ? " with drtOff=true" : ""));
            }
        }
        this.rebalancingDepotZones = rebalancingDepotZones;
        if (fixFreezeLinks) {
            // The parser rejects the key elsewhere; this guards a programmatic config.
            boolean drt = HagridConfig.Scenario.tryParse(concept).map(HagridConfig.Scenario::isDrt).orElse(false);
            if (!drt) {
                throw new IllegalArgumentException("fixFreezeLinks=true acts on the network of the Lausitz DRT"
                        + " concepts only, not on concept '" + concept + "'");
            }
        }
        this.fixFreezeLinks = fixFreezeLinks;
        if (drtOff) {
            // The parser rejects the keys themselves (SimulationRunnerUtils.parseScenario); this guards a
            // programmatic config: every DRT-only value must be its default, or it would be recorded without
            // effect (or hit a DRT group that does not exist).
            boolean baseline = HagridConfig.Scenario.tryParse(concept)
                    .map(s -> s == HagridConfig.Scenario.DRT_BASELINE).orElse(false);
            List<String> bad = new ArrayList<>();
            if (!baseline) bad.add("concept=" + concept + " (drt_baseline only)");
            if (fleetSize != 0) bad.add("fleetSize=" + fleetSize + " (must be 0)");
            if (!"pt".equals(drtFare)) bad.add("drtFare=" + drtFare);
            if (drtAscOffset != 0.0) bad.add("drtAscOffset=" + drtAscOffset);
            if (parcelFareExempt) bad.add("parcelFareExempt=true");
            if (!"legacy".equals(paxStopTimes)) bad.add("paxStopTimes=" + paxStopTimes);
            if (drtMaxDetourAlpha != 0.0) bad.add("drtMaxDetourAlpha=" + drtMaxDetourAlpha);
            if (drtMaxAbsoluteDetourS != 0.0) bad.add("drtMaxAbsoluteDetourS=" + drtMaxAbsoluteDetourS);
            if (drtMaxPickupDelayS != hagrid.lausitz.drt.DrtConfigComposer.PICKUP_DELAY_OFF) {
                bad.add("drtMaxPickupDelayS=" + drtMaxPickupDelayS);
            }
            if (hagrid.lausitz.drt.ServiceWindow.isOn(drtLastPickupS) || drtRequestOpenS != 0.0) {
                bad.add("drtRequestOpen/drtLastPickup=" + drtRequestOpenS + "/" + drtLastPickupS);
            }
            if (!"door".equals(drtStops)) bad.add("drtStops=" + drtStops);
            if (!bad.isEmpty()) {
                throw new IllegalArgumentException("drtOff=true (control run without DRT) does not go with "
                        + String.join(", ", bad));
            }
        }
        this.drtOff = drtOff;
        this.backgroundTraffic = absoluteBackgroundTraffic(backgroundTraffic);
        this.modularDispatch = hagrid.lausitz.modular.ModularDispatchMode.fromKey(modularDispatch).key();
        this.chiGateForm = hagrid.lausitz.shareduse.ChiGateForm.fromKey(chiGateForm).key();
        this.depotLoading = hagrid.lausitz.shareduse.DepotLoading.fromKey(depotLoading).key();
        hagrid.lausitz.drt.stops.DrtStops.checkKeys(drtStops, drtPaxMaxWalkM);
        this.drtStops = hagrid.lausitz.drt.stops.DrtStops.fromKey(drtStops).key();
        this.drtPaxMaxWalkM = drtPaxMaxWalkM;
        hagrid.lausitz.drt.ServiceWindow.checkKeys(concept, drtRequestOpenS, drtLastPickupS);
        this.drtRequestOpenS = drtRequestOpenS;
        this.drtLastPickupS = drtLastPickupS;
        this.paxStopTimes = hagrid.lausitz.drt.PaxStopTimes.fromKey(paxStopTimes).key();
        hagrid.lausitz.drt.DrtConfigComposer.checkPassengerDetourLimit(drtMaxDetourAlpha, drtMaxAbsoluteDetourS);
        hagrid.lausitz.drt.DrtConfigComposer.checkPassengerPickupDelay(drtMaxDetourAlpha, drtMaxAbsoluteDetourS,
                drtMaxPickupDelayS);
        this.drtMaxDetourAlpha = drtMaxDetourAlpha;
        this.drtMaxAbsoluteDetourS = drtMaxAbsoluteDetourS;
        this.drtMaxPickupDelayS = drtMaxPickupDelayS;
        if (drtThreads < 1) {
            throw new IllegalArgumentException("drtThreads must be >= 1: " + drtThreads);
        }
        this.drtThreads = drtThreads;
        this.incomeDependentMoney = incomeDependentMoney;
        this.rideCongested = rideCongested;
        this.accessEgressNative = accessEgressNative;
        this.ptBus = ptBus;
        this.drtFare = hagrid.lausitz.drt.fare.DrtFareSettings.Tariff.fromKey(drtFare).key();
        if (!Double.isFinite(drtFareBSurchargeEur) || drtFareBSurchargeEur < 0) {
            throw new IllegalArgumentException("drtFareBSurchargeEur must be finite and >= 0: "
                    + drtFareBSurchargeEur);
        }
        this.drtFareBSurchargeEur = drtFareBSurchargeEur;
        if (!Double.isFinite(drtAscOffset)) {
            throw new IllegalArgumentException("drtAscOffset must be finite: " + drtAscOffset);
        }
        this.drtAscOffset = drtAscOffset;
        this.parcelFareExempt = parcelFareExempt;
        this.concept = Objects.requireNonNull(concept, "concept must not be null");
        this.date = Objects.requireNonNull(date, "date must not be null");
        if (maxIterations < 0) {
            throw new IllegalArgumentException("maxIterations must be >= 0");
        }
        if (maxIterations == 0) {
            boolean lmdBaseline = HagridConfig.Scenario.tryParse(concept)
                    .map(s -> s == HagridConfig.Scenario.LMD_BASELINE).orElse(false);
            if (!lmdBaseline) {
                throw new IllegalArgumentException(
                        "maxIterations=0 is only valid for LMD_BASELINE; concept '"
                                + concept + "' requires maxIterations > 0");
            }
        }
        if (jspritIterations <= 0) {
            throw new IllegalArgumentException("jspritIterations must be positive");
        }
        if (zoneBasedCachingThresholdMeters < 0) {
            throw new IllegalArgumentException("zoneBasedCachingThresholdMeters must be >= 0");
        }
        // Written as "not inside" so NaN is rejected too: NaN fails every comparison, so the
        // "< 0 || > 1" form let it through, and a NaN theta never opens the gate (audit
        // 2026-11-17 §7.3 - the parser had already been closed, this constructor had not).
        if (!(idleThreshold >= 0.0 && idleThreshold <= 1.0)) {
            throw new IllegalArgumentException(
                    "idleThreshold must be in [0.0, 1.0] (1.0 = never-dispatch control arm): " + idleThreshold);
        }
        if (maxTourDurationSeconds <= 0) {
            throw new IllegalArgumentException("maxTourDurationSeconds must be positive: " + maxTourDurationSeconds);
        }
        if (maxJobsPerDistrict <= 0) {
            throw new IllegalArgumentException("maxJobsPerDistrict must be positive: " + maxJobsPerDistrict);
        }
        this.maxIterations = maxIterations;
        this.jspritIterations = jspritIterations;
        this.zoneBasedCachingEnabled = zoneBasedCachingEnabled;
        this.zoneBasedCachingThresholdMeters = zoneBasedCachingThresholdMeters;
        this.uTurnPenaltyCost = Math.max(0.0, uTurnPenaltyCost);
        this.tag = tag != null ? tag.trim() : "";
        this.studyArea = Objects.requireNonNull(studyArea, "studyArea must not be null");
        this.fleetSize = fleetSize;
        this.drtWithFreight = drtWithFreight;
        this.kpiDashboard = kpiDashboard;
        this.chiThreshold = chiThreshold;
        this.noParcels = noParcels;
        this.seed = seed;
        this.idleThreshold = idleThreshold;
        this.maxTourDurationSeconds = maxTourDurationSeconds;
        this.openDepots = openDepots == null ? List.of() : List.copyOf(openDepots);
        this.maxJobsPerDistrict = maxJobsPerDistrict;
        if (maxConcurrentFreight < 0) {
            throw new IllegalArgumentException(
                    "maxConcurrentFreight must be >= 0 (0 = unlimited): " + maxConcurrentFreight);
        }
        this.maxConcurrentFreight = maxConcurrentFreight;
        this.freightWindows = freightWindows == null ? List.of() : List.copyOf(freightWindows);
        // Self-referential capacity budget (plan 2026-09-04). Validated here so a bad value fails
        // at wiring time, not on the first tick of a 16 h mobsim. budgetSmoothing/budgetHeadroom
        // are validated REGARDLESS of budgetMode: a run whose spec says budgetSmoothing=0 has a
        // typo whether or not the budget is on, and silently accepting it in OFF runs would make
        // the same spec valid or invalid depending on an unrelated key.
        if (budgetSmoothing < 1) {
            throw new IllegalArgumentException(
                    "budgetSmoothing is the number of completed iterations the passenger-load"
                            + " profile averages over and must be >= 1: " + budgetSmoothing);
        }
        if (!(budgetHeadroom >= 0.0 && budgetHeadroom <= 1.0)) {
            throw new IllegalArgumentException(
                    "budgetHeadroom is a SHARE of fleet size and must lie in [0.0, 1.0]: "
                            + budgetHeadroom);
        }
        // Positive and finite, for the same reason budgetSmoothing is checked regardless of
        // budgetMode: zero would divide by zero in the ramp AND silently restore the binary
        // override the ramp exists to replace, which is a run that looks configured and is not.
        if (!(budgetUrgencyLeadS > 0.0) || Double.isInfinite(budgetUrgencyLeadS)) {
            throw new IllegalArgumentException(
                    "budgetUrgencyLeadS is the slack over which urgency ramps to the full reserve"
                            + " and must be positive and finite: " + budgetUrgencyLeadS);
        }
        this.budgetMode = budgetMode == null ? Modular.DEFAULT_BUDGET_MODE : budgetMode;
        this.budgetSmoothing = budgetSmoothing;
        this.budgetHeadroom = budgetHeadroom;
        this.budgetUrgencyLeadS = budgetUrgencyLeadS;
        String baseRunId = concept.toUpperCase() + "_" + date.format(RUN_ID_DATE_FMT);
        this.runId = this.tag.isEmpty() ? baseRunId : baseRunId + "_" + this.tag;
        this.paths = new HagridPaths(studyArea);
        this.paths.initializeRun(runId);
        this.hannoverPaths = new HannoverPaths(this.paths);
        this.lausitzPaths = new LausitzPaths(this.paths);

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

    // === DRT / STUDY AREA GETTERS ===

    /**
     * Returns the geographic study area for this scenario.
     *
     * @return study area
     */
    public StudyArea getStudyArea() {
        return studyArea;
    }

    /**
     * Returns the DRT fleet size (number of vehicles).
     * Only meaningful for DRT scenarios.
     *
     * @return fleet size
     */
    public int getFleetSize() {
        return fleetSize;
    }

    /** Model-fidelity switch DRT-02 ({@code incomeDependentMoney} key, default false). */
    public boolean isIncomeDependentMoney() {
        return incomeDependentMoney;
    }

    /** Model-fidelity switch DRT-03 ({@code rideCongested} key, default false). */
    public boolean isRideCongested() {
        return rideCongested;
    }

    /** Model-fidelity switch DRT-04 ({@code accessEgressNative} key, default false). */
    public boolean isAccessEgressNative() {
        return accessEgressNative;
    }

    /** Model-fidelity switch PT-01 ({@code ptBus} key, default false). */
    public boolean isPtBus() {
        return ptBus;
    }

    /** Fare key {@code drtFare}: "pt" (default), "A" or "B". */
    public String getDrtFare() {
        return drtFare;
    }

    /** Fare key {@code drtFareBSurchargeEur} (default 1.00; read by tariff B only). */
    public double getDrtFareBSurchargeEur() {
        return drtFareBSurchargeEur;
    }

    /** Key {@code drtAscOffset}: drt ASC = pt ASC + this (default 0). */
    public double getDrtAscOffset() {
        return drtAscOffset;
    }

    /** Fare key {@code parcelFareExempt} (default false). */
    public boolean isParcelFareExempt() {
        return parcelFareExempt;
    }

    /** Key {@code paxStopTimes}: "legacy" (default) or "harmann". */
    public String getPaxStopTimes() {
        return paxStopTimes;
    }

    /** Key {@code drtMaxDetourAlpha}: 0 (default, off) or the passenger ride/direct ratio bound. */
    public double getDrtMaxDetourAlpha() {
        return drtMaxDetourAlpha;
    }

    /** Key {@code drtMaxAbsoluteDetourS}: 0 (default, off) or the passenger detour bound in seconds. */
    public double getDrtMaxAbsoluteDetourS() {
        return drtMaxAbsoluteDetourS;
    }

    /** Key {@code drtMaxPickupDelayS}: +Infinity (default, off) or the passenger pickup-delay bound in seconds. */
    public double getDrtMaxPickupDelayS() {
        return drtMaxPickupDelayS;
    }

    /** Key {@code drtRequestOpen}: first admissible DRT departure in seconds; 0 = default. */
    public double getDrtRequestOpenS() {
        return drtRequestOpenS;
    }

    /** Key {@code drtLastPickup}: last admissible DRT departure / latest planned pickup; 86400 = default (off). */
    public double getDrtLastPickupS() {
        return drtLastPickupS;
    }

    /** Key {@code chiGateForm}: {@code legs} (default) or {@code marginal} (canonical spelling). */
    public String getChiGateForm() {
        return chiGateForm;
    }

    /** Key {@code depotLoading}: {@code parallel} (default) or {@code additive} (canonical spelling). */
    public String getDepotLoading() {
        return depotLoading;
    }

    /** Key {@code modularDispatch}: {@code legacy} (default) or {@code v2} (canonical spelling). */
    public String getModularDispatch() {
        return modularDispatch;
    }

    /** Key {@code drtOff}: true = control run without DRT ({@code drt_baseline} only); false (default). */
    public boolean isDrtOff() {
        return drtOff;
    }

    /** Key {@code rebalancingDepotZones}: true = depot cells join the rebalancing zones; false (default). */
    public boolean isRebalancingDepotZones() {
        return rebalancingDepotZones;
    }

    /**
     * Key {@code drtEnforceRideCap}: true = no insertion may push a scheduled passenger past its own
     * maxRideDuration; false (default).
     */
    public boolean isDrtEnforceRideCap() {
        return drtEnforceRideCap;
    }

    /** Key {@code tourFoldCeilingS}: hard cap of a folded tour plan in seconds; 0 (default) = no folding. */
    public int getTourFoldCeilingSeconds() {
        return tourFoldCeilingSeconds;
    }

    /** Key {@code tourFoldBudgetS}: seconds over the target one saved tour is worth; read only when folding. */
    public int getTourFoldBudgetSeconds() {
        return tourFoldBudgetSeconds;
    }

    /** Key {@code parcelSubmitOrder}: {@code random} (default) or {@code sweep} (canonical spelling). */
    public String getParcelSubmitOrder() {
        return parcelSubmitOrder;
    }

    /** Key {@code fixFreezeLinks}: true = lengthen the QSim freeze links at network load; false (default). */
    public boolean isFixFreezeLinks() {
        return fixFreezeLinks;
    }

    /**
     * The list of links the preparation lengthened ({@code fixFreezeLinks}), next to the prepared DRT network:
     * {@code hagrid-output/{RUN_ID}/freeze_links_patched.csv}.
     */
    public String getFreezeLinksCsv() {
        return Path.of(getDrtNetworkClipped()).resolveSibling(hagrid.lausitz.simulation.FreezeLinks.CSV_FILE)
                .toString();
    }

    /** Rule key the run verified its network against ({@code fixFreezeLinks}); null when off or not run yet. */
    public String getFreezeLinksRule() {
        return freezeLinksRule;
    }

    /** Number of links the preparation lengthened ({@code fixFreezeLinks}); null when off or not run yet. */
    public Integer getFreezeLinksPatched() {
        return freezeLinksPatched;
    }

    /** Records what the runner verified for {@code fixFreezeLinks} (read by {@code RunMetadataWriter}). */
    public void setFreezeLinksProvenance(String rule, Integer patched) {
        this.freezeLinksRule = rule;
        this.freezeLinksPatched = patched;
    }

    /**
     * Final review C3: the {@code backgroundTraffic} value resolved once, at parse, to an absolute normalised path
     * (as {@code RunMetadataWriter} already records it), so every later reader - validation, jsprit profile, DRT
     * fingerprint, B6 bounds, scenario build, log lines - names one explicit directory. Resolution is against the
     * JVM working directory, exactly what {@code Path.of(value)} did at each use before, so no input changes; a
     * relative value therefore still depends on the directory the JVM was started in (prepare and run should get
     * the same absolute value, as every committed run script passes). Neither the jsprit cache key nor the DRT
     * fingerprint contains the path string (both hash the files' content and the manifest version), so neither
     * changes. Absent or blank = "".
     */
    public static String absoluteBackgroundTraffic(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return Path.of(value.trim()).toAbsolutePath().normalize().toString();
    }

    /**
     * Key {@code backgroundTraffic}: the C2 output directory as an absolute normalised path
     * ({@link #absoluteBackgroundTraffic}), or empty (default, off).
     */
    public String getBackgroundTraffic() {
        return backgroundTraffic;
    }

    /** Whether {@code backgroundTraffic} is set (time-variant network with residual capacities). */
    public boolean isBackgroundTrafficOn() {
        return !backgroundTraffic.isEmpty();
    }

    /** SHA-256 of the change-event file this run loaded; null when off or not resolved yet. */
    public String getBackgroundTrafficNceSha256() {
        return backgroundTrafficNceSha256;
    }

    /** The C2 {@code bg_version} of the loaded output; null when off or not resolved yet. */
    public String getBackgroundTrafficBgVersion() {
        return backgroundTrafficBgVersion;
    }

    /** Records what the runner loaded for {@code backgroundTraffic} (read by {@code RunMetadataWriter}). */
    public void setBackgroundTrafficProvenance(String nceSha256, String bgVersion) {
        this.backgroundTrafficNceSha256 = nceSha256;
        this.backgroundTrafficBgVersion = bgVersion;
    }

    /** Key {@code drtStops}: {@code door} (default) or {@code virtual} (canonical spelling). */
    public String getDrtStops() {
        return drtStops;
    }

    /** Whether {@code drtStops=virtual}. */
    public boolean isVirtualStops() {
        return hagrid.lausitz.drt.stops.DrtStops.fromKey(drtStops) == hagrid.lausitz.drt.stops.DrtStops.VIRTUAL;
    }

    /** Key {@code drtPaxMaxWalkM}: passenger router radius under {@code virtual}; NaN with {@code door}. */
    public double getDrtPaxMaxWalkM() {
        return drtPaxMaxWalkM;
    }

    /** Whether the DRT operating window is on ({@code drtLastPickup} below 86400). */
    public boolean isServiceWindowOn() {
        return hagrid.lausitz.drt.ServiceWindow.isOn(drtLastPickupS);
    }

    /** @return the preprocessed bound and reserve this run uses; null when the window is off or not resolved */
    public hagrid.lausitz.drt.ServiceWindow.Bounds getServiceWindowBounds() {
        return serviceWindowBounds;
    }

    /** Records the bound and reserve the runner resolved from the inputs fingerprint (window on only). */
    public void setServiceWindowBounds(hagrid.lausitz.drt.ServiceWindow.Bounds bounds) {
        this.serviceWindowBounds = bounds;
    }

    /**
     * @return {@code sparse} or {@code native}: the detour path search of the DRT insertion search this run
     *         installed ({@code SimulationRunnerUtils.installPathSearch}); null before the run installs its DRT
     *         modules and on runs without a DRT fleet. Not a key: both searches yield the same results.
     */
    public String getDrtPathSearch() {
        return drtPathSearch;
    }

    /** Records which detour path search the runner installed ({@code sparse} / {@code native}). */
    public void setDrtPathSearch(String drtPathSearch) {
        this.drtPathSearch = drtPathSearch;
    }

    /**
     * @return the native reference income this run used: computed once by the DRT inputs
     *         fingerprint check during validation and reused by {@code IncomeDependentMoney.install};
     *         null if not (yet) computed or off
     */
    public Double getIncomeReference() {
        return incomeReference;
    }

    /** Records the native reference income the run uses (set by {@code IncomeDependentMoney}). */
    public void setIncomeReference(double reference) {
        this.incomeReference = reference;
    }

    /** DRT thread count ({@code drtThreads} key, default {@link #DEFAULT_DRT_THREADS}). */
    public int getDrtThreads() {
        return drtThreads;
    }

    /**
     * Returns {@code true} when the concept maps to a DRT scenario
     * ({@link HagridConfig.Scenario#isDrt()} returns true).
     * Returns {@code false} for unknown concept strings.
     *
     * @return true if this is a DRT scenario
     */
    public boolean isDrtScenario() {
        return HagridConfig.Scenario.tryParse(concept).map(HagridConfig.Scenario::isDrt).orElse(false);
    }

    /** True iff the concept maps to the dedicated Lausitz LMD baseline. */
    public boolean isLmdBaseline() {
        return HagridConfig.Scenario.tryParse(concept)
                .map(s -> s == HagridConfig.Scenario.LMD_BASELINE).orElse(false);
    }

    /** True iff this is a DRT scenario that also carries the LMD carriers (married Baseline). */
    public boolean isDrtWithFreight() {
        return isDrtScenario() && drtWithFreight;
    }

    /** Scenario option {@code kpiDashboard} (default true): build the Python KPI dashboard after the run. */
    public boolean isKpiDashboardEnabled() {
        return kpiDashboard;
    }

    /**
     * Returns the χ-gate threshold (seconds): the maximum acceptable DRIVE-only added vehicle
     * time for a single parcel insertion (the gate subtracts each leg's own stop duration from
     * that leg).
     * &lt; 0 = gate closed (rejects all parcels; leakage-control probe). Only meaningful for
     * {@code DRT_SHAREDUSE} (default 600.0).
     *
     * @return chi threshold in seconds
     */
    public double getChiThreshold() {
        return chiThreshold;
    }

    /**
     * Returns the {@link #noParcels} reference-run switch. When {@code true}, a
     * {@code DRT_SHAREDUSE} run injects no parcels (8-seat DRT, inert Shared-Use stack) — the
     * leakage control for the χ→0 validation. Default {@code false}.
     *
     * @return {@code true} to skip parcel injection for this Shared-Use run
     */
    public boolean isNoParcels() {
        return noParcels;
    }

    /**
     * Returns the MATSim global random seed; vary for error-band replicate runs (review F3).
     * Default 1337. Applied to {@code config.global().setRandomSeed(...)} on every simulation
     * path; the jsprit seed is a separate system-property override and is NOT affected.
     *
     * @return MATSim global random seed
     */
    public long getSeed() {
        return seed;
    }

    /**
     * Returns the passenger-first dispatch gate (design D6): the DRT_MODULAR tour dispatcher
     * only commits a vehicle to a freight excursion while the idle-vehicle SHARE strictly
     * exceeds this threshold. Always in {@code [0.0, 1.0]}; {@code 1.0} is the never-dispatch
     * control arm. Default {@link Modular#DEFAULT_IDLE_THRESHOLD}. Only meaningful for
     * {@code DRT_MODULAR}.
     *
     * @return idle-share dispatch gate threshold
     */
    public double getIdleThreshold() {
        return idleThreshold;
    }

    /**
     * Returns the jsprit tour-duration cap in seconds (design D5): the maximum route duration a
     * single DRT_MODULAR freight excursion may plan for. Default
     * {@link Modular#DEFAULT_MAX_TOUR_DURATION_S} (3.5h); 25200 (7h) is the control arm. Only
     * meaningful for {@code DRT_MODULAR}.
     *
     * @return maximum tour duration in seconds
     */
    public int getMaxTourDurationSeconds() {
        return maxTourDurationSeconds;
    }

    /**
     * Returns the DRT_MODULAR concurrency cap: the maximum number of vehicles that may hold an
     * unperformed freight task at the same time. {@code 0} = unlimited, which reproduces the
     * behaviour before 2026-08-30. Sized from the PASSENGER-side budget (the baseline's free
     * capacity per hour), which the idle-share gate cannot express because it measures the
     * modular fleet's own slack. Only meaningful for {@code DRT_MODULAR}.
     *
     * @return concurrency cap, 0 = unlimited
     */
    public int getMaxConcurrentFreight() {
        return maxConcurrentFreight;
    }

    /**
     * Returns the DRT_MODULAR dispatch windows; empty = always open. A window later than ~16:38
     * does not defer work, it expires it - see {@link Modular#parseWindows}. Only meaningful for
     * {@code DRT_MODULAR}.
     *
     * @return dispatch windows, empty = always open
     */
    public List<Modular.DispatchWindow> getFreightWindows() {
        return freightWindows;
    }

    /**
     * Returns the self-referential capacity-budget mode (plan 2026-09-04). {@code OFF} is the
     * default and reproduces the pre-2026-09-04 gate exactly - no {@code PassengerLoadProfile} is
     * constructed at all, so an OFF run does not pay for the per-tick passenger-busy scan.
     * {@code SELFREF} derives the per-bin budget from the run's OWN previous iterations, never
     * from the Baseline arm. Only meaningful for {@code DRT_MODULAR}.
     *
     * @return budget mode, never {@code null}
     */
    public Modular.BudgetMode getBudgetMode() {
        return budgetMode;
    }

    /**
     * Returns {@code k}, the number of completed iterations the passenger-load profile averages
     * over. Default {@link Modular#DEFAULT_BUDGET_SMOOTHING} (5); {@code k=1} is the most
     * responsive and the most likely to oscillate, since the dispatcher becomes part of its own
     * fixed point. Inert while {@link #getBudgetMode()} is {@code OFF}.
     *
     * @return smoothing window in completed iterations, always &gt;= 1
     */
    public int getBudgetSmoothing() {
        return budgetSmoothing;
    }

    /**
     * Returns the budget headroom: the reserve held back in every spanned bin, as a SHARE of fleet
     * size - NOT a vehicle count. Always in {@code [0.0, 1.0]}. Inert while
     * {@link #getBudgetMode()} is {@code OFF}.
     *
     * <p><b>The default {@link Modular#DEFAULT_BUDGET_HEADROOM} (0.15) is theta, and that is
     * deliberate: it makes the first budget arm a one-factor experiment</b> (user decision
     * 2026-09-04). For the CURRENT bin, {@code budget(bin) = fleet - passengerBusy - h*fleet}
     * with {@code h = theta} is algebraically the same condition as the theta gate
     * {@code idle/fleet > theta}. So {@code h = 0.15} reproduces the calibrated gate in the
     * current bin and changes ONLY the refusal of commitments that would collide in a LATER bin -
     * the one mechanism this feature adds. {@code h = 0} would have changed the gate's sharpness
     * and added look-ahead simultaneously, leaving the two inseparable. The sensitivity sweep
     * (plan Task 8) is what measures the reserve, not a guess made up front.</p>
     *
     * @return headroom share of fleet size, in {@code [0.0, 1.0]}
     */
    public double getBudgetHeadroom() {
        return budgetHeadroom;
    }

    /**
     * Returns the urgency ramp's lead time in seconds (plan 2026-09-05): the remaining slack over
     * which a pending tour's urgency grows from 0 to the full headroom reserve.
     *
     * <p>Replaces the binary "last dispatch opportunity" override, which fired at the last instant
     * the (optimistic) envelope allowed and was refused by the splicer in the same second - the
     * mechanism that expired 31 of 46 tours in {@code d1d_f130_bud}. Inert while
     * {@code budgetMode=off}, since the ramp only offsets a budget that is then absent.</p>
     *
     * @return lead time in seconds, strictly positive
     */
    public double getBudgetUrgencyLeadS() {
        return budgetUrgencyLeadS;
    }

    /**
     * Returns the district-based depot assignment's open-depot selection (spec 2026-08-17): site
     * names (see {@code DrtDepotReader.readBySite}) that stay open. An empty list means every
     * depot in the depot CSV stays open. Order follows the user's input (determinism). Ignored by
     * the Baseline, which keeps one depot per provider.
     *
     * @return open-depot site names, or an empty list if every depot is open
     */
    public List<String> getOpenDepots() {
        return openDepots;
    }

    /**
     * Returns the district-based depot assignment's job ceiling per district (spec 2026-08-17):
     * the maximum number of delivery jobs a single district may hold before its catchment is
     * split. Default 300. 1d-only concept ({@code DRT_MODULAR}) — 1c never splits a district
     * (spec D8), so this value is ignored there.
     *
     * @return maximum jobs per district
     */
    public int getMaxJobsPerDistrict() {
        return maxJobsPerDistrict;
    }

    /**
     * Returns the path to the DRT service-area shapefile.
     *
     * @return DRT service area shapefile path
     */
    public String getDrtServiceAreaShapefile() {
        return lausitzPaths.drtServiceAreaShapefile();
    }

    /**
     * Returns the path to the native Lausitz base config
     * (scoring/activity-param source for DRT runs).
     *
     * @return Lausitz base config path
     */
    public String getLausitzBaseConfig() {
        return lausitzPaths.lausitzBaseConfig();
    }

    /**
     * Returns the path to the raw Lausitz network file.
     *
     * @return raw Lausitz network path
     */
    public String getLausitzNetworkRaw() {
        return lausitzPaths.lausitzNetworkRaw();
    }

    /**
     * Returns the path to the raw passenger plans file.
     *
     * @return raw passenger plans path
     */
    public String getPassengerPlansRaw() {
        return lausitzPaths.passengerPlansRaw();
    }

    /**
     * Returns the path to the clipped DRT network file.
     *
     * @return clipped DRT network path
     */
    public String getDrtNetworkClipped() {
        return lausitzPaths.drtNetworkClipped();
    }

    /**
     * Returns the path to the clipped passenger plans file.
     *
     * @return clipped passenger plans path
     */
    public String getPassengerPlansClipped() {
        return lausitzPaths.passengerPlansClipped();
    }

    /**
     * Returns the path to the DRT fleet file.
     *
     * @return DRT fleet file path
     */
    public String getDrtFleetFile() {
        return lausitzPaths.drtFleetFile();
    }

    /** Virtual DRT stops ({@code drtStops=virtual}), written by the preprocessing. */
    public String getDrtStopsFile() {
        return lausitzPaths.drtStopsFile();
    }

    /** Coverage report of the virtual stops ({@code drtStops=virtual}), written by the preprocessing. */
    public String getDrtStopCoverageReport() {
        return lausitzPaths.drtStopCoverageReport();
    }

    /** Staged native transit schedule (full) before rail-filtering. */
    public String getLausitzTransitScheduleRaw() {
        return lausitzPaths.lausitzTransitScheduleRaw();
    }

    /** Staged native transit vehicles (full) before rail-filtering. */
    public String getLausitzTransitVehiclesRaw() {
        return lausitzPaths.lausitzTransitVehiclesRaw();
    }

    /** Staged native passenger vehicle-types (enables modeVehicleTypesFromVehiclesData). */
    public String getLausitzVehicleTypes() {
        return lausitzPaths.lausitzVehicleTypes();
    }

    /** Rail-only transit schedule for this run. */
    public String getRailScheduleFiltered() {
        return lausitzPaths.railScheduleFiltered();
    }

    /** Transit vehicles referenced by the rail-only schedule. */
    public String getRailTransitVehiclesFiltered() {
        return lausitzPaths.railTransitVehiclesFiltered();
    }

    /**
     * This run's preprocessing directory {@code hagrid-output/<runId>} (DRT fleet, carriers,
     * parcel-demand provenance). It does NOT move with {@code HAGRID_OUTPUT_ROOT}, which is why
     * {@code RunMetadataWriter} records it: the KPI layer cannot derive it from the MATSim run dir.
     */
    public Path getPreprocessingRunDir() {
        return paths.runDir();
    }

    /** The input root {@code <pipelineRoot>/input} this run reads its study-area inputs from. */
    public Path getInputRoot() {
        return paths.inputRoot();
    }

    /** Fingerprint of the prepared DRT inputs (written by {@code LausitzDrtPreprocessor}). */
    public String getDrtInputsFingerprint() {
        return lausitzPaths.drtInputsFingerprint();
    }

    /** Provider-tagged synthetic LMD depot CSV (one row per LSP). */
    public String getLmdDepotCsv() {
        return lausitzPaths.lmdDepotCsv();
    }

    /** PANDA parcel-demand shapefile staged for the LMD baseline (date-named as exported). */
    public String getLmdDemandShapefile() {
        return lausitzPaths.lmdDemandShapefile();
    }

    /** Lausitz freight van vehicle-types: ct_cep_size_s / _m / _l, all three offered to jsprit. */
    public String getLmdVehicleTypes() {
        return lausitzPaths.lmdVehicleTypes();
    }

    /** Routed LMD carrier plans for this run (jsprit output). */
    public String getLmdCarriersRouted() {
        return lausitzPaths.lmdCarriersRouted();
    }

    /** Machine-local jsprit result cache: hagrid-output/shared/jsprit-cache/. */
    public Path getJspritCacheDir() {
        return lausitzPaths.jspritCacheDir();
    }

    // === VALIDATION ===

    /**
     * Validates that all required input files exist for this scenario and reports
     * the state of the output directory. Throws an exception if required inputs
     * are missing.
     */
    public void validateInputFiles() {
        List<String> missing = new ArrayList<>();

        if (!isDrtScenario() && !isLmdBaseline()) {
            checkFile(getConfigPath(), "Simulation config", missing);
            checkFile(getVehicleTypePath(), "Vehicle types", missing);
            checkFile(getCarNetworkPath(), "Car network", missing);
            checkFile(getBikeNetworkPath(), "Bike network", missing);
            checkFile(getNetworkChangeEventPath(), "Network change events", missing);
            checkFile(getFreightZonePath(), "Freight zone shapefile", missing);
            checkFile(getDeliveryCarrierPath(), "Delivery carriers", missing);
            checkFile(getSupplyCarrierPath(), "Supply carriers", missing);
        }

        if (isLmdBaseline()) {
            checkFile(Path.of(getLmdDemandShapefile()), "LMD demand shapefile", missing);
            checkFile(Path.of(getLmdDepotCsv()), "LMD depot CSV", missing);
            checkFile(Path.of(getLmdVehicleTypes()), "LMD vehicle types", missing);
            checkFile(Path.of(getLausitzNetworkRaw()), "Lausitz network", missing);
        }

        if (isDrtScenario()) {
            checkFile(Path.of(getDrtNetworkClipped()), "DRT network (clipped)", missing);
            checkFile(Path.of(getPassengerPlansClipped()), "Passenger plans (clipped)", missing);
            if (!drtOff) {   // drtOff: no fleet, PrepareLausitzDrtInputs writes no fleet file
                checkFile(Path.of(getDrtFleetFile()), "DRT fleet file", missing);
            }
            if (isVirtualStops()) {
                checkFile(Path.of(getDrtStopsFile()), "virtual DRT stops (drtStops=virtual)", missing);
            }
            if (isBackgroundTrafficOn()) {
                int before = missing.size();
                for (String f : new String[]{hagrid.lausitz.simulation.BackgroundTraffic.NCE_FILE,
                        hagrid.lausitz.simulation.BackgroundTraffic.DAILY_MAX_FILE,
                        hagrid.lausitz.simulation.BackgroundTraffic.JSPRIT_TT_FILE,
                        hagrid.lausitz.simulation.BackgroundTraffic.MANIFEST_FILE}) {
                    checkFile(Path.of(backgroundTraffic).resolve(f), "background traffic (backgroundTraffic) " + f,
                            missing);
                }
                if (missing.size() == before) {
                    missing.addAll(backgroundTrafficContentProblems());
                }
            }
            checkFile(Path.of(getDrtServiceAreaShapefile()), "DRT service area", missing);
            checkFile(Path.of(getLausitzBaseConfig()), "Lausitz base config", missing);
            checkFile(Path.of(getLmdDepotCsv()), "LMD depot CSV", missing);
            // Rail PT is the standard layer for every Lausitz DRT scenario (run(cfg) always supplies
            // the rail/vehicle-types getters), so these raw inputs are required for a real run. The
            // null-rail DRT-only path is exercised only by unit tests, which bypass validateInputFiles().
            checkFile(Path.of(getLausitzTransitScheduleRaw()), "Lausitz transit schedule (raw)", missing);
            checkFile(Path.of(getLausitzTransitVehiclesRaw()), "Lausitz transit vehicles (raw)", missing);
            checkFile(Path.of(getLausitzVehicleTypes()), "Lausitz vehicle-types", missing);
            // DOC-02: LausitzDrtConfigurator.build composes the PT/DRT fares for every DRT
            // scenario, and the VVO zone fare reads this shapefile relative to the base config.
            // Without this check a missing shapefile surfaced only when the fare module loaded it.
            checkFile(hagrid.lausitz.drt.LausitzDrtConfigurator.fareZoneShapefile(
                    Path.of(getLausitzBaseConfig())), "PT tariff zone shapefile (VVO Tarifzone 20)", missing);

            // DRT_MODULAR always needs the LMD preprocessing inputs regardless of the freight flag
            // (it always runs the offline jsprit preprocessing - runsCarrierModules() is what
            // gates whether the CarrierModule ALSO runs, not whether jsprit does); the married
            // baseline needs them only when drtWithFreight is set. Scenario.parse cannot throw
            // here: isDrtScenario() being true already proved it parses.
            boolean modular = HagridConfig.Scenario.parse(concept) == HagridConfig.Scenario.DRT_MODULAR;
            if (isDrtWithFreight() || modular) {
                checkFile(Path.of(getLmdDemandShapefile()), "LMD demand shapefile", missing);
                checkFile(Path.of(getLmdDepotCsv()), "LMD depot CSV", missing);
                checkFile(Path.of(getLmdVehicleTypes()), "LMD vehicle types", missing);
                checkFile(Path.of(getLausitzNetworkRaw()), "Lausitz network (raw, jsprit routing)", missing);
            }

            // Existence is not enough: the prepared artifacts above are keyed only by
            // CONCEPT_date[_tag], so inputs prepared for a different fleetSize / seat count /
            // noParcels setting live at exactly the same paths. Only run this once the files
            // are actually there — otherwise a first-time user gets a confusing drift report
            // on top of the plain "missing file" list.
            if (missing.isEmpty()) {
                missing.addAll(hagrid.lausitz.drt.DrtInputsFingerprint.mismatches(
                        this, Path.of(getDrtInputsFingerprint())));
            }
        }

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
     * Final review C3 (fail early): the checks the run would otherwise make only after the offline jsprit routing
     * (up to an hour on a cache miss) - the manifest contract ({@code BackgroundTraffic.checkOutput}, which
     * {@code DrtScenarioBuilder} repeats at scenario build) and, with the service window on, the two travel-time
     * tables the B6 bounds read ({@code BackgroundTraffic.checkProfileTables}). Pure reads: a valid output passes
     * unchanged, an invalid one fails with the same message, only earlier. Without the window the daily-max table
     * is never read by the run, so it is not parsed here either.
     *
     * @return the problems found, empty when none
     */
    private List<String> backgroundTrafficContentProblems() {
        Path dir = Path.of(backgroundTraffic);
        try {
            hagrid.lausitz.simulation.BackgroundTraffic.checkOutput(dir);
            if (isServiceWindowOn()) {
                // not profileMaxLinkTimes: that creates the tables' link ids before the network is loaded,
                // which changes the run from iteration 1 on at the same seed (METHODS-LOG 2.111)
                hagrid.lausitz.simulation.BackgroundTraffic.checkProfileTables(dir);
            }
            return List.of();
        } catch (RuntimeException e) {
            return List.of("Invalid background traffic (backgroundTraffic) " + dir + ": " + e.getMessage());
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
