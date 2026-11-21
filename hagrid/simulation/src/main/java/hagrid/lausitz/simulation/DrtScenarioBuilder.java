package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.lausitz.drt.LausitzDrtConfigurator;
import java.nio.file.Paths;
import org.matsim.api.core.v01.Scenario;
import org.matsim.application.options.ShpOptions;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.core.config.Config;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.run.prepare.PrepareTransitSchedule;

/**
 * Builds a passenger-only DRT {@link Scenario} for use in {@link SimulationRunnerUtils#runSimulation}.
 *
 * <p>The freight pipeline ({@link HAGRIDScenarioBuilder}) is entirely bypassed. Instead
 * this class delegates to {@link LausitzDrtConfigurator#build} for config composition, then
 * follows the proven two-step load pattern:
 * <ol>
 *   <li>{@code ScenarioUtils.createScenario(config)} — allocates the scenario without reading files;</li>
 *   <li>register {@link DrtRoute}/{@link DrtRouteFactory} on the population route factories
 *       (required so MATSim can deserialise DRT legs from the plans XML); and</li>
 *   <li>{@code ScenarioUtils.loadScenario(scenario)} — reads network + plans files.</li>
 * </ol>
 *
 * <p>The public {@link #build(HAGRIDSimulationConfig)} overload maps a fully initialised
 * {@link HAGRIDSimulationConfig} to the seed-aware path-based overload. The path-based
 * overloads are public as well, so they can be driven directly by tests with temp-dir fixtures,
 * without needing a fully wired {@link HAGRIDSimulationConfig}.
 */
public final class DrtScenarioBuilder {

    private DrtScenarioBuilder() {}

    // ===================================================================
    // Public API — called from SimulationRunnerUtils
    // ===================================================================

    /**
     * Builds a passenger-only DRT scenario from a fully initialised simulation config.
     *
     * <p>Supplies the three rail getters ({@code getRailScheduleFiltered},
     * {@code getRailTransitVehiclesFiltered}, {@code getLausitzVehicleTypes}) added in Task 2
     * plus the MATSim random seed (review F3), delegating to the seed-aware 12-arg
     * path-based overload.</p>
     *
     * @param cfg a {@link HAGRIDSimulationConfig} for which {@link HAGRIDSimulationConfig#isDrtScenario()}
     *            returns {@code true}
     * @return the loaded MATSim scenario
     */
    public static Scenario build(HAGRIDSimulationConfig cfg) {
        String backgroundTraffic = cfg.getBackgroundTraffic();
        boolean drtOff = cfg.isDrtOff();
        return build(cfg, (base, net, plans, area, fleet, rail, railVeh, vehTypes, out, runId, lastIt, seed, threads) ->
                build(base, net, plans, area, fleet, rail, railVeh, vehTypes, out, runId, lastIt, seed, threads,
                        backgroundTraffic, drtOff));
    }

    /** The seed- and thread-aware path-based overload, as a seam for {@link #build(HAGRIDSimulationConfig, PathBuild)}. */
    @FunctionalInterface
    interface PathBuild {
        Scenario build(String baseConfigPath, String drtNetworkFile, String plansFile,
                       String serviceAreaShp, String fleetFile,
                       String railScheduleFile, String railTransitVehiclesFile, String vehicleTypesFile,
                       String outputDir, String runId, int lastIteration, long seed, int drtThreads);
    }

    /**
     * Resolves every input from {@code cfg} and hands it to {@code pathBuild}, then applies the
     * model-fidelity switch DRT-04 ({@link AccessEgressNative}) to the composed config: before
     * {@code new Controler(scenario)}, which is where the routing config is read (loading network
     * and plans does not depend on it). Package-private so a test can capture what the production
     * path passes (a real run needs the whole input tree).
     */
    static Scenario build(HAGRIDSimulationConfig cfg, PathBuild pathBuild) {
        Scenario scenario = pathBuild.build(
                cfg.getLausitzBaseConfig(),
                cfg.getDrtNetworkClipped(),
                cfg.getPassengerPlansClipped(),
                cfg.getDrtServiceAreaShapefile(),
                cfg.isDrtOff() ? null : cfg.getDrtFleetFile(),   // drtOff: no fleet file
                cfg.getRailScheduleFiltered(),
                cfg.getRailTransitVehiclesFiltered(),
                cfg.getLausitzVehicleTypes(),
                cfg.getOutputDirectoryAsString(),
                cfg.getRunId(),
                cfg.getMaxIterations(),
                cfg.getSeed(),
                cfg.getDrtThreads());
        // backgroundTraffic: the production pathBuild loaded the change events (BackgroundTraffic.apply before
        // the scenario was created); record what was loaded for run_metadata.json. Off: nothing recorded.
        if (cfg.isBackgroundTrafficOn()) {
            BackgroundTraffic.Provenance bg = BackgroundTraffic.provenance(java.nio.file.Path.of(cfg.getBackgroundTraffic()));
            cfg.setBackgroundTrafficProvenance(bg.nceSha256(), bg.bgVersion());
        }
        if (cfg.isFixFreezeLinks()) {
            checkFreezeLinks(cfg, scenario);
        }
        AccessEgressNative.apply(scenario.getConfig(), cfg);
        // drtAscOffset: drt ASC = pt ASC + offset; 0 (default) leaves the config untouched
        hagrid.lausitz.drt.DrtConfigComposer.applyDrtAscOffset(scenario.getConfig(), cfg.getDrtAscOffset());
        // paxStopTimes: harmann sets the configured stop duration to the 28 s boarding time; legacy
        // (default) leaves the config untouched
        hagrid.lausitz.drt.DrtConfigComposer.applyPaxStopTimes(scenario.getConfig(),
                hagrid.lausitz.drt.PaxStopTimes.fromKey(cfg.getPaxStopTimes()));
        // drtStops / drtPaxMaxWalkM: virtual sets the stop file and the passenger radius (replacing the
        // transit search radius the configurator coupled maxWalkDistance to); door (default) leaves the
        // config untouched. Before the detour limit: its passenger set copies the default set.
        hagrid.lausitz.drt.DrtConfigComposer.applyDrtStops(scenario.getConfig(),
                hagrid.lausitz.drt.stops.DrtStops.fromKey(cfg.getDrtStops()), cfg.getDrtStopsFile(),
                cfg.getDrtPaxMaxWalkM());
        // drtMaxDetourAlpha / drtMaxAbsoluteDetourS: on adds the 'passenger' constraint set (a copy
        // of the default set, which is final by now, plus the detour limit); 0/0 (default) leaves
        // the config untouched. drtMaxPickupDelayS (default off) goes into that set only. The runner
        // binds the chooser (installPassengerDetourLimit).
        hagrid.lausitz.drt.DrtConfigComposer.applyPassengerDetourLimit(scenario.getConfig(),
                cfg.getDrtMaxDetourAlpha(), cfg.getDrtMaxAbsoluteDetourS(), cfg.getDrtMaxPickupDelayS());
        // ptBus: the coordinate-only intermodal tagging inside pathBuild tagged every stop in the
        // service area, bus stops included; DRT keeps feeding rail stops only.
        if (cfg.isPtBus()) {
            hagrid.lausitz.drt.RailScheduleFilter.untagNonRailStops(
                    scenario.getTransitSchedule(), hagrid.lausitz.drt.LausitzDrtConfigurator.DRT_ACCESS_ATTR);
        }
        return scenario;
    }

    /**
     * {@code fixFreezeLinks} (Teilplan C task C10b): PrepareLausitzDrtInputs lengthened the freeze links of the network
     * the QSim reads. Checks, under the run's own composed qsim config, that no car link of the loaded network still
     * meets the freeze condition (a network prepared without the switch, or under other qsim settings, fails here)
     * and records the rule and the number of lengthened links of the prepared list for run_metadata.json.
     */
    static void checkFreezeLinks(HAGRIDSimulationConfig cfg, Scenario scenario) {
        FreezeLinks.Rule rule = FreezeLinks.Rule.of(scenario.getConfig().qsim());
        if (!rule.applies()) {
            org.apache.logging.log4j.LogManager.getLogger(DrtScenarioBuilder.class).info(
                    "fixFreezeLinks: the run's qsim config does not use the kinematic-waves inflow accumulator ({})",
                    rule.whyNot());
        }
        java.util.List<org.matsim.api.core.v01.network.Link> left =
                FreezeLinks.frozenLinks(scenario.getNetwork(), rule);
        if (!left.isEmpty()) {
            throw new IllegalStateException("fixFreezeLinks=true, but " + left.size() + " links of the network "
                    + cfg.getDrtNetworkClipped() + " still meet the QSim freeze condition under the run's qsim config"
                    + " (e.g. " + left.get(0).getId() + ", " + left.get(0).getLength() + " m). Re-run"
                    + " PrepareLausitzDrtInputs with fixFreezeLinks=true for '" + cfg.getRunId() + "'.");
        }
        int patched = FreezeLinks.countRows(java.nio.file.Path.of(cfg.getFreezeLinksCsv()));
        cfg.setFreezeLinksProvenance(rule.key(), patched < 0 ? null : patched);
        org.apache.logging.log4j.LogManager.getLogger(DrtScenarioBuilder.class).info(
                "fixFreezeLinks: no freeze link left in the run network; {} links lengthened by the preparation ({})",
                patched < 0 ? "unknown (list missing)" : patched, cfg.getFreezeLinksCsv());
    }

    // ===================================================================
    // Path-based overloads — used directly in tests (temp-dir fixtures)
    // ===================================================================

    /**
     * Legacy DRT-only overload (no rail) — preserved for existing callers and tests.
     *
     * <p>Delegates to the 11-arg overload with {@code null} rail params so that
     * {@link DrtBaselineEndToEndTest} and any other existing caller continue to work
     * unchanged without modification.</p>
     *
     * @param baseConfigPath  native Lausitz base config (scoring/mode-choice source)
     * @param drtNetworkFile  network clipped to the DRT service area with drt mode added
     * @param plansFile       passenger plans clipped to the service area
     * @param serviceAreaShp  DRT service-area shapefile
     * @param fleetFile       generated DVRP fleet vehicles file
     * @param outputDir       MATSim output directory
     * @param runId           run identifier
     * @param lastIteration   last MATSim iteration
     * @return the loaded MATSim scenario ready for a {@link org.matsim.core.controler.Controler}
     */
    public static Scenario build(String baseConfigPath, String drtNetworkFile, String plansFile,
                                 String serviceAreaShp, String fleetFile,
                                 String outputDir, String runId, int lastIteration, int drtThreads) {
        return build(baseConfigPath, drtNetworkFile, plansFile, serviceAreaShp, fleetFile,
                /*railScheduleFile*/ null, /*railTransitVehiclesFile*/ null, /*vehicleTypesFile*/ null,
                outputDir, runId, lastIteration, drtThreads);
    }

    /**
     * Builds a DRT scenario with optional rail PT intermodality from explicit file paths.
     *
     * <p>Public so it can be driven directly by tests with temp-dir fixtures, without needing
     * a fully wired {@link HAGRIDSimulationConfig}. When {@code railScheduleFile} is non-null
     * and non-blank, rail stops inside the DRT service area are tagged as intermodal DRT
     * access/egress stops after {@code ScenarioUtils.loadScenario}. The DRT service-area
     * shapefile is reused as the intermodal area (single source of truth — plan decision 1).</p>
     *
     * @param baseConfigPath          native Lausitz base config (scoring/mode-choice source)
     * @param drtNetworkFile          network clipped to the DRT service area with drt mode added
     * @param plansFile               passenger plans clipped to the service area
     * @param serviceAreaShp          DRT service-area shapefile (also used as intermodal area)
     * @param fleetFile               generated DVRP fleet vehicles file
     * @param railScheduleFile        rail-filtered transit schedule (null → DRT-only, no tagging)
     * @param railTransitVehiclesFile rail-filtered transit vehicles (null → DRT-only)
     * @param vehicleTypesFile        native vehicle-types file (null → defaultVehicle fallback)
     * @param outputDir               MATSim output directory
     * @param runId                   run identifier
     * @param lastIteration           last MATSim iteration
     * @param drtThreads              {@code DrtConfigGroup.numberOfThreads}
     * @return the loaded MATSim scenario ready for a {@link org.matsim.core.controler.Controler}
     */
    public static Scenario build(String baseConfigPath, String drtNetworkFile, String plansFile,
                                 String serviceAreaShp, String fleetFile,
                                 String railScheduleFile, String railTransitVehiclesFile, String vehicleTypesFile,
                                 String outputDir, String runId, int lastIteration, int drtThreads) {

        // 1. Compose the full-DVRP DRT config from the native Lausitz base config.
        Config config = LausitzDrtConfigurator.build(
                baseConfigPath, drtNetworkFile, plansFile, serviceAreaShp, fleetFile,
                railScheduleFile, railTransitVehiclesFile, vehicleTypesFile,
                outputDir, runId, lastIteration, drtThreads);

        return loadScenarioFromConfig(config, serviceAreaShp, railScheduleFile);
    }

    /**
     * Seed-aware variant of the 11-arg overload (review F3): additionally applies the MATSim
     * global random seed to the composed config, overriding the MATSim default (4711; the base
     * Lausitz config sets none). This is the overload the {@link HAGRIDSimulationConfig} path
     * delegates to, so a {@code seed=} runner key genuinely reaches
     * {@code config.global().setRandomSeed(...)} on the DRT simulation path —
     * {@code AbstractController} resets {@code MatsimRandom} from it every iteration.
     *
     * @param seed MATSim global random seed; vary for error-band replicate runs
     * @param drtThreads {@code DrtConfigGroup.numberOfThreads} (the {@code drtThreads} runner key)
     */
    public static Scenario build(String baseConfigPath, String drtNetworkFile, String plansFile,
                                 String serviceAreaShp, String fleetFile,
                                 String railScheduleFile, String railTransitVehiclesFile, String vehicleTypesFile,
                                 String outputDir, String runId, int lastIteration, long seed,
                                 int drtThreads) {
        return build(baseConfigPath, drtNetworkFile, plansFile, serviceAreaShp, fleetFile, railScheduleFile,
                railTransitVehiclesFile, vehicleTypesFile, outputDir, runId, lastIteration, seed, drtThreads, "");
    }

    /**
     * As the seed-aware overload, plus the switch {@code backgroundTraffic} (Teilplan C task C3): on, the
     * composed config gets the time-variant network and the C2 change-event file ({@link BackgroundTraffic#apply})
     * BEFORE the scenario is created, so the network has time-variant links and the change events are read with
     * it. Empty (off): the config is not touched - the seed-aware overload exactly.
     *
     * @param backgroundTraffic the C2 output directory, or empty for off
     */
    public static Scenario build(String baseConfigPath, String drtNetworkFile, String plansFile,
                                 String serviceAreaShp, String fleetFile,
                                 String railScheduleFile, String railTransitVehiclesFile, String vehicleTypesFile,
                                 String outputDir, String runId, int lastIteration, long seed,
                                 int drtThreads, String backgroundTraffic) {
        return build(baseConfigPath, drtNetworkFile, plansFile, serviceAreaShp, fleetFile, railScheduleFile,
                railTransitVehiclesFile, vehicleTypesFile, outputDir, runId, lastIteration, seed, drtThreads,
                backgroundTraffic, false);
    }

    /**
     * As the {@code backgroundTraffic} overload, plus the switch {@code drtOff} (spec 2026-11-17 section 4.11,
     * Teilplan C task C9): on, the config is composed without DRT ({@link LausitzDrtConfigurator#build} with
     * drtOff; {@code fleetFile} must be null) - network, plans, transit schedule (rail stops still tagged for DRT
     * access, which no mode reads then), seed and background traffic exactly as with DRT. Off: the
     * {@code backgroundTraffic} overload exactly.
     */
    public static Scenario build(String baseConfigPath, String drtNetworkFile, String plansFile,
                                 String serviceAreaShp, String fleetFile,
                                 String railScheduleFile, String railTransitVehiclesFile, String vehicleTypesFile,
                                 String outputDir, String runId, int lastIteration, long seed,
                                 int drtThreads, String backgroundTraffic, boolean drtOff) {

        Config config = LausitzDrtConfigurator.build(
                baseConfigPath, drtNetworkFile, plansFile, serviceAreaShp, fleetFile,
                railScheduleFile, railTransitVehiclesFile, vehicleTypesFile,
                outputDir, runId, lastIteration, drtThreads, drtOff);
        config.global().setRandomSeed(seed);
        BackgroundTraffic.apply(config, backgroundTraffic);

        return loadScenarioFromConfig(config, serviceAreaShp, railScheduleFile);
    }

    /** Shared steps 2-4: two-step scenario load + optional intermodal rail-stop tagging. */
    private static Scenario loadScenarioFromConfig(Config config, String serviceAreaShp,
                                                   String railScheduleFile) {
        // 2. Two-step load: create scenario first so we can register the DrtRouteFactory
        //    BEFORE the plans XML is read. ScenarioUtils.loadScenario(config) gives no
        //    hook for this and would fail to deserialise DRT legs.
        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories()
                .setRouteFactory(DrtRoute.class, new DrtRouteFactory());

        // 3. Load network + plans (+ transit schedule when rail is on).
        ScenarioUtils.loadScenario(scenario);

        // 4. Tag rail stops reachable by DRT as intermodal access/egress. The intermodal-area IS
        //    the DRT service-area shapefile (single source of truth — plan decision 1), so every
        //    rail stop inside the DRT zone becomes DRT-feedable, and expanding the service area
        //    later auto-expands intermodal coverage. The active service area
        //    (drt-service-area.shp) is Hoyerswerda WITHOUT the Ruhland corridor (METHODS-LOG 4.6),
        //    so Ruhland Bahnhof is not tagged; drt-service-area-with-ruhland.shp is not the
        //    configured file.
        if (railScheduleFile != null && !railScheduleFile.isBlank()) {
            String shp = Paths.get(serviceAreaShp).toAbsolutePath().normalize().toString();
            PrepareTransitSchedule.tagIntermodalStops(
                    scenario.getTransitSchedule(),
                    new ShpOptions(shp, null, null));
        }

        return scenario;
    }
}
