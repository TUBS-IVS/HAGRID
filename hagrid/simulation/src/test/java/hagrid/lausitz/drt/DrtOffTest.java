package hagrid.lausitz.drt;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.simulation.SimulationRunnerUtils;
import hagrid.lausitz.drt.fare.DrtFareSettings;
import hagrid.lausitz.simulation.DrtScenarioBuilder;
import hagrid.lausitz.simulation.RunMetadataWriter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.events.ActivityStartEvent;
import org.matsim.api.core.v01.events.PersonDepartureEvent;
import org.matsim.api.core.v01.events.PersonMoneyEvent;
import org.matsim.api.core.v01.events.handler.ActivityStartEventHandler;
import org.matsim.api.core.v01.events.handler.PersonDepartureEventHandler;
import org.matsim.api.core.v01.events.handler.PersonMoneyEventHandler;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.Population;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.Controler;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.events.MatsimEventsReader;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.scoring.functions.ModeUtilityParameters;
import org.matsim.core.scoring.functions.ScoringParameters;
import org.matsim.core.scoring.functions.ScoringParametersForPerson;
import org.matsim.pt.transitSchedule.api.Departure;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitRouteStop;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitScheduleWriter;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.vehicles.MatsimVehicleWriter;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.Vehicles;
import org.matsim.vehicles.VehiclesFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Switch {@code drtOff} (spec 2026-11-17 section 4.11, Teilplan C task C9): the control arm "same scenario,
 * no DRT". On: no DRT mode in {@code MultiModeDrtConfigGroup}, no DRT feeder in the rail intermodality, no
 * fleet file, {@code drt} not in mode choice; pt fares (with the daily cap), scoring, population, residual
 * capacities (C3) and the Baseline freight unchanged. {@code drt_baseline} only.
 *
 * <p>The run-level tests share one mini scenario (the {@link RailScenarioFixture} network and service area,
 * an own two-direction rail line, pt and car agents) run twice, with DRT and with {@code drtOff}, under
 * SubtourModeChoice as the only strategy, so that drt is actually drawn in the DRT arm (positive control)
 * while the control arm must never see a drt leg - neither as a main mode nor as a rail feeder (review
 * focus 5: the rail stops stay tagged for DRT access).
 */
@DisplayName("drtOff: control run without DRT (Teilplan C task C9)")
class DrtOffTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3,tag=nodrt";
    private static final String OFF = BASE + ",drtOff=true";
    private static final int LAST_ITERATION = 3;
    private static final String PT_AGENT = "pt_0";
    /** Run ids the KPI layer's config_diff normalises (CONCEPT_date_tag). */
    private static final String RUN_ON = "DRT_BASELINE_13052025_on";
    private static final String RUN_OFF = "DRT_BASELINE_13052025_off";
    /** Regenerates the committed config-diff fixtures instead of comparing against them. */
    private static final String REGENERATE = "hagrid.drtOff.regenerateFixtures";

    // =====================================================================================
    // parser
    // =====================================================================================

    @Test
    @DisplayName("drtOff: default false (fleet 50 default unchanged); true defaults the fleet to 0")
    void drtOffParses() {
        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE);
        assertThat(on.isDrtOff()).isFalse();
        assertThat(on.getFleetSize()).isEqualTo(50);
        HAGRIDSimulationConfig explicitFalse = SimulationRunnerUtils.parseScenario(BASE + ",drtOff=false,fleetSize=120");
        assertThat(explicitFalse.isDrtOff()).isFalse();
        assertThat(explicitFalse.getFleetSize()).isEqualTo(120);

        HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(OFF);
        assertThat(off.isDrtOff()).isTrue();
        assertThat(off.getFleetSize()).isZero();
        assertThat(SimulationRunnerUtils.parseScenario(OFF + ",fleetSize=0").getFleetSize()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"drt_sharedUse", "drt_modular", "lmd_baseline", "basecase"})
    @DisplayName("drtOff=true on any concept but drt_baseline is rejected at parse time")
    void drtOffOnlyWithDrtBaseline(String concept) {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=" + concept + ",date=2025-05-13,maxIter=3,tag=nodrt,drtOff=true"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("drtOff").hasMessageContaining("drt_baseline");
    }

    @Test
    @DisplayName("drtOff=true needs a tag (the run id would be the DRT Baseline's)")
    void drtOffNeedsTag() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=drt_baseline,date=2025-05-13,maxIter=3,drtOff=true"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("drtOff").hasMessageContaining("tag");
    }

    @ParameterizedTest
    @ValueSource(strings = {"fleetSize=120", "drtThreads=12", "drtFare=pt", "drtFare=A",
            "drtFareBSurchargeEur=1.0", "drtAscOffset=0", "parcelFareExempt=false", "paxStopTimes=harmann",
            "drtMaxDetourAlpha=2", "drtMaxAbsoluteDetourS=900", "drtMaxPickupDelayS=60",
            "drtRequestOpen=18000", "drtLastPickup=82800", "drtStops=virtual", "drtPaxMaxWalkM=300"})
    @DisplayName("drtOff=true with a DRT-only key (or a fleet > 0) is rejected, not silently ignored")
    void drtOffRejectsDrtOnlyKeys(String keyValue) {
        String key = keyValue.substring(0, keyValue.indexOf('='));
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(OFF + "," + keyValue))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("drtOff").hasMessageContaining(key);
    }

    @Test
    @DisplayName("drtOff=true keeps ptBus, backgroundTraffic, freight and the passenger switches")
    void drtOffKeepsNonDrtKeys() {
        HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(OFF
                + ",ptBus=true,backgroundTraffic=C:/vspbg/work/bg,freight=true,incomeDependentMoney=true"
                + ",rideCongested=true,accessEgressNative=true");
        assertThat(off.isDrtOff()).isTrue();
        assertThat(off.isPtBus()).isTrue();
        assertThat(off.isBackgroundTrafficOn()).isTrue();
        assertThat(off.isDrtWithFreight()).isTrue();
    }

    @Test
    @DisplayName("fleetSize=0 without drtOff is rejected and names drtOff")
    void fleetZeroOnlyWithDrtOff() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",fleetSize=0"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fleetSize").hasMessageContaining("drtOff");
    }

    @Test
    @DisplayName("run_metadata.json: drt_off true/false on DRT, null elsewhere; DRT-only keys null under drtOff")
    void metadata(@TempDir Path dir) throws Exception {
        String on = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(BASE),
                Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"drt_off\"\\s*:\\s*false");
        assertThat(on).containsPattern("\"drt_fare\"\\s*:\\s*\"pt\"");
        String off = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(OFF),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"drt_off\"\\s*:\\s*true");
        assertThat(off).containsPattern("\"fleet_size\"\\s*:\\s*0");
        for (String key : List.of("drt_threads", "drt_fare", "drt_asc_offset", "pax_stop_times",
                "drt_max_detour_alpha", "drt_max_absolute_detour_s", "drt_stops", "parcel_fare_exempt")) {
            assertThat(off).as(key).containsPattern("\"" + key + "\"\\s*:\\s*null");
        }
        String lmd = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                "concept=lmd_baseline,date=2025-05-13,maxIter=3"), Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"drt_off\"\\s*:\\s*null");
    }

    @Test
    @DisplayName("fingerprint: drtOff recorded only when on (DRT fingerprint unchanged); drift either way aborts")
    void detectsDrtOffDrift(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            // same run id (tag) on purpose: a DRT preparation must not serve the control run and vice versa
            HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",fleetSize=120");
            HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(OFF);
            Path fp = Path.of(on.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());

            DrtInputsFingerprint.write(on, fp);
            assertThat(Files.readString(fp)).doesNotContain("drtOff");
            assertThat(DrtInputsFingerprint.mismatches(on, fp)).isEmpty();
            assertThat(DrtInputsFingerprint.mismatches(off, fp))
                    .anyMatch(m -> m.contains("drtOff") && m.contains("prepared=null") && m.contains("run wants=true"))
                    .anyMatch(m -> m.contains("fleetSize") && m.contains("run wants=0"));

            DrtInputsFingerprint.write(off, fp);
            assertThat(DrtInputsFingerprint.mismatches(off, fp)).isEmpty();
            assertThat(DrtInputsFingerprint.mismatches(on, fp))
                    .anyMatch(m -> m.contains("drtOff") && m.contains("prepared=true"));
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("validateInputFiles: drtOff does not ask for a fleet file")
    void validationNeedsNoFleetFile(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE).validateInputFiles())
                    .hasMessageContaining("DRT fleet file");
            assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(OFF).validateInputFiles())
                    .hasMessageNotContaining("DRT fleet file")
                    .hasMessageContaining("DRT network (clipped)");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("preprocessor: drtOff writes network and plans as with DRT, but no fleet file")
    void preprocessorWritesNoFleet(@TempDir Path dir) throws Exception {
        RailScenarioFixture.stage(dir.resolve("fx"));   // only for its raw inputs below
        Path rawNet = dir.resolve("fx").resolve("raw_network.xml.gz");
        Path rawPlans = dir.resolve("fx").resolve("raw_plans.xml.gz");
        Path shp = dir.resolve("fx").resolve("service-area.shp");
        Path depots = dir.resolve("fx").resolve("depots.csv");
        LausitzDrtPreprocessor.run(rawNet.toString(), rawPlans.toString(), shp.toString(), depots.toString(),
                dir.resolve("on_net.xml.gz").toString(), dir.resolve("on_plans.xml.gz").toString(),
                dir.resolve("on_fleet.xml.gz").toString(), 4, 8, 0.0, 86400.0);
        LausitzDrtPreprocessor.run(rawNet.toString(), rawPlans.toString(), shp.toString(), depots.toString(),
                dir.resolve("off_net.xml.gz").toString(), dir.resolve("off_plans.xml.gz").toString(),
                /*fleetOut: drtOff*/ null, 0, 8, 0.0, 86400.0);
        assertThat(dir.resolve("on_fleet.xml.gz")).exists();
        assertThat(dir.resolve("off_net.xml.gz")).hasSameBinaryContentAs(dir.resolve("on_net.xml.gz"));
        assertThat(dir.resolve("off_plans.xml.gz")).hasSameBinaryContentAs(dir.resolve("on_plans.xml.gz"));
        try (var files = Files.list(dir)) {
            assertThat(files.map(p -> p.getFileName().toString())).noneMatch(n -> n.startsWith("off_fleet"));
        }
        // a fleet of 0 vehicles is never written: only drtOff (no fleet file at all) gets there
        assertThatThrownBy(() -> LausitzDrtPreprocessor.run(rawNet.toString(), rawPlans.toString(), shp.toString(),
                depots.toString(), dir.resolve("x_net.xml.gz").toString(), dir.resolve("x_plans.xml.gz").toString(),
                dir.resolve("x_fleet.xml.gz").toString(), 0, 8, 0.0, 86400.0))
                .hasMessageContaining("fleetSize").hasMessageContaining("drtOff");
    }

    // =====================================================================================
    // config composition
    // =====================================================================================

    private static Config compose(RailScenarioFixture fx, Path dir, boolean drtOff) {
        return LausitzDrtConfigurator.build(fx.baseConfigUrl.toString(), fx.drtNetwork, fx.clippedPlans,
                fx.serviceAreaShp, drtOff ? null : fx.fleet, fx.railSchedule, fx.railVehicles, null,
                dir.resolve(drtOff ? "off" : "on").toString(), drtOff ? RUN_OFF : RUN_ON, 0,
                HAGRIDSimulationConfig.DEFAULT_DRT_THREADS, drtOff);
    }

    @Test
    @DisplayName("drtOffComposesNoDrt: no DRT mode, no dvrp, no DRT feeder (walk stays), drt not offered;"
            + " fares, scoring and qsim as with DRT")
    void drtOffComposesNoDrt(@TempDir Path dir) throws Exception {
        RailScenarioFixture fx = RailScenarioFixture.stage(dir.resolve("fx"));
        Config on = compose(fx, dir, false);
        Config off = compose(fx, dir, true);

        // positive control: the DRT arm has all of it
        assertThat(MultiModeDrtConfigGroup.get(on).getModalElements()).hasSize(1);
        assertThat(on.subtourModeChoice().getModes()).contains(TransportMode.drt);
        assertThat(intermodalModes(on)).containsExactlyInAnyOrder(TransportMode.walk, TransportMode.drt);

        assertThat(off.getModules()).doesNotContainKeys(MultiModeDrtConfigGroup.GROUP_NAME,
                org.matsim.contrib.dvrp.run.DvrpConfigGroup.GROUP_NAME);
        // the DRT arm's choice set minus drt, in the same order
        assertThat(off.subtourModeChoice().getModes()).containsExactly(java.util.Arrays.stream(
                on.subtourModeChoice().getModes()).filter(m -> !m.equals(TransportMode.drt)).toArray(String[]::new));
        assertThat(intermodalModes(off)).containsExactly(TransportMode.walk);
        // what is not DRT stays: transit, fares, scoring (drt params included, inert without a drt leg), qsim
        assertThat(off.transit().isUseTransit()).isTrue();
        assertThat(off.getModules().get(org.matsim.contrib.vsp.pt.fare.PtFareConfigGroup.MODULE_NAME).toString())
                .isEqualTo(on.getModules().get(org.matsim.contrib.vsp.pt.fare.PtFareConfigGroup.MODULE_NAME).toString());
        assertThat(paramsOf(off.scoring())).isEqualTo(paramsOf(on.scoring()));
        assertThat(paramsOf(off.qsim())).isEqualTo(paramsOf(on.qsim()));
        assertThat(paramsOf(off.routing())).isEqualTo(paramsOf(on.routing()));

        assertThatThrownBy(() -> LausitzDrtConfigurator.build(fx.baseConfigUrl.toString(), fx.drtNetwork,
                fx.clippedPlans, fx.serviceAreaShp, fx.fleet, fx.railSchedule, fx.railVehicles, null,
                dir.resolve("x").toString(), "X", 0, HAGRIDSimulationConfig.DEFAULT_DRT_THREADS, true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("drtOff");
    }

    private static List<String> intermodalModes(Config config) {
        return ConfigUtils.addOrGetModule(config, ch.sbb.matsim.config.SwissRailRaptorConfigGroup.class)
                .getIntermodalAccessEgressParameterSets().stream()
                .map(ch.sbb.matsim.config.SwissRailRaptorConfigGroup.IntermodalAccessEgressParameterSet::getMode)
                .toList();
    }

    /** Every param of a group and its parameter sets, recursively, by path (order kept). */
    private static Map<String, List<String>> paramsOf(org.matsim.core.config.ConfigGroup group) {
        Map<String, List<String>> out = new TreeMap<>();
        collect(group, group.getName(), out);
        return out;
    }

    private static void collect(org.matsim.core.config.ConfigGroup group, String path, Map<String, List<String>> out) {
        group.getParams().forEach((k, v) -> out.computeIfAbsent(path + "/" + k, x -> new ArrayList<>()).add(v));
        group.getParameterSets().forEach((type, sets) -> sets.forEach(s -> collect(s, path + "/" + type, out)));
    }

    @Test
    @DisplayName("installFaresWithoutDrt: exactly the fare modules of the DRT path; refuses a config with DRT")
    void faresInstalledAsWithDrt(@TempDir Path dir) throws Exception {
        RailScenarioFixture fx = RailScenarioFixture.stage(dir.resolve("fx"));
        Config on = compose(fx, dir, false);
        Config off = compose(fx, dir, true);
        for (DrtFareSettings fares : List.of(DrtFareSettings.NATIVE,
                new DrtFareSettings(DrtFareSettings.Tariff.A, 1.0, false))) {
            List<org.matsim.core.controler.AbstractModule> withDrt = new ArrayList<>();
            DrtConfigComposer.installFares(on, withDrt::add, fares);
            List<org.matsim.core.controler.AbstractModule> withoutDrt = new ArrayList<>();
            DrtConfigComposer.installFaresWithoutDrt(off, withoutDrt::add, fares);
            assertThat(withoutDrt).isNotEmpty();
            assertThat(withoutDrt.stream().map(m -> m.getClass().getName()).toList())
                    .isEqualTo(withDrt.stream().map(m -> m.getClass().getName()).toList());
        }
        assertThatThrownBy(() -> DrtConfigComposer.installFaresWithoutDrt(on, m -> { }, DrtFareSettings.NATIVE))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("drtOff");
    }

    // =====================================================================================
    // the two runs (shared)
    // =====================================================================================

    /** What one arm's run left behind. */
    private record Arm(Path outDir, String runId, Map<Integer, Long> drtDepartures,
                       Map<Integer, Long> drtInteractions, long drtLegsInOutputPlans,
                       List<String> ptAgentMoney, List<String> ptAgentLegModesIt0, ScoringParameters ptAgentScoring,
                       Path outputConfig) {
    }

    private static Arm ON;
    private static Arm OFF_ARM;
    private static Path FIXTURE_ROOT;

    @BeforeAll
    static void runBothArms() throws Exception {
        // not a @TempDir: MATSim keeps its log files open, which JUnit cannot delete on Windows
        Path shared = Path.of("target", "DrtOffTest").toAbsolutePath();
        if (Files.exists(shared)) {
            try (var walk = Files.walk(shared)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        Files.createDirectories(shared);
        FIXTURE_ROOT = shared;
        RailScenarioFixture fx = RailScenarioFixture.stage(shared.resolve("fx"));
        Path schedule = shared.resolve("schedule.xml.gz");
        Path transitVehicles = shared.resolve("transit_vehicles.xml.gz");
        writeTwoDirectionRail(schedule, transitVehicles);
        Path plans = shared.resolve("plans.xml.gz");
        PopulationUtils.writePopulation(demand(), plans.toString());
        ON = runArm(fx, shared, schedule, transitVehicles, plans, false);
        OFF_ARM = runArm(fx, shared, schedule, transitVehicles, plans, true);
    }

    private static Arm runArm(RailScenarioFixture fx, Path shared, Path schedule, Path transitVehicles, Path plans,
                              boolean drtOff) throws Exception {
        String runId = drtOff ? RUN_OFF : RUN_ON;
        Path out = shared.resolve(drtOff ? "off" : "on");
        Scenario scenario = DrtScenarioBuilder.build(fx.baseConfigUrl.toString(), fx.drtNetwork, plans.toString(),
                fx.serviceAreaShp, drtOff ? null : fx.fleet, schedule.toString(), transitVehicles.toString(),
                /*vehicleTypes*/ null, out.toString(), runId, LAST_ITERATION, 1337L,
                HAGRIDSimulationConfig.DEFAULT_DRT_THREADS, /*backgroundTraffic*/ "", drtOff);
        // the rail stops stay tagged for DRT access in both arms (review focus 5: tags without DRT)
        assertThat(scenario.getTransitSchedule().getFacilities().values())
                .allMatch(s -> "true".equals(s.getAttributes().getAttribute(LausitzDrtConfigurator.DRT_ACCESS_ATTR)));
        testScenarioSettings(scenario);

        Controler controler = new Controler(scenario);
        if (drtOff) {
            DrtConfigComposer.installFaresWithoutDrt(controler, DrtFareSettings.NATIVE);
        } else {
            DrtConfigComposer.installModules(controler, DrtFareSettings.NATIVE);
        }
        controler.run();

        Map<Integer, Long> departures = new LinkedHashMap<>();
        Map<Integer, Long> interactions = new LinkedHashMap<>();
        List<String> money = new ArrayList<>();
        List<String> ptLegs = new ArrayList<>();
        for (int it = 0; it <= LAST_ITERATION; it++) {
            Path events = out.resolve("ITERS").resolve("it." + it).resolve(runId + "." + it + ".events.xml.gz");
            assertThat(events).exists();
            long[] counts = new long[2];
            int iteration = it;
            EventsManager em = EventsUtils.createEventsManager();
            em.addHandler((PersonDepartureEventHandler) e -> {
                if (TransportMode.drt.equals(e.getLegMode())) counts[0]++;
                if (iteration == 0 && e.getPersonId().toString().equals(PT_AGENT)) ptLegs.add(e.getLegMode());
            });
            em.addHandler((ActivityStartEventHandler) e -> {
                if (e.getActType().startsWith(TransportMode.drt)) counts[1]++;
            });
            em.addHandler((PersonMoneyEventHandler) e -> {
                if (iteration == 0 && e.getPersonId().toString().equals(PT_AGENT)) {
                    money.add(String.format(java.util.Locale.ROOT, "%.6f|%s|%s|%s", e.getAmount(), e.getPurpose(),
                            e.getTransactionPartner(), e.getReference()));
                }
            });
            new MatsimEventsReader(em).readFile(events.toString());
            departures.put(it, counts[0]);
            interactions.put(it, counts[1]);
        }
        Population outPlans = PopulationUtils.readPopulation(out.resolve(runId + ".output_plans.xml.gz").toString());
        long drtLegs = outPlans.getPersons().values().stream().flatMap(p -> p.getPlans().stream())
                .flatMap(p -> p.getPlanElements().stream())
                .filter(pe -> pe instanceof Leg l && l.getMode().equals(TransportMode.drt)).count();
        Person ptAgent = scenario.getPopulation().getPersons().get(Id.createPersonId(PT_AGENT));
        ScoringParameters scoring = controler.getInjector().getInstance(ScoringParametersForPerson.class)
                .getScoringParameters(ptAgent);
        return new Arm(out, runId, departures, interactions, drtLegs, money, ptLegs, scoring,
                out.resolve(runId + ".output_config.xml"));
    }

    /**
     * Test-scenario settings, the same in both arms: ride and bike allowed on the car links,
     * SubtourModeChoice as the only strategy (so the DRT arm
     * draws drt within a few iterations), walk with a travel disutility (the fixture's 0 would make the
     * router indifferent between walking and the train) and a costly drt (so the router does not feed the
     * pt agent's train with drt in the DRT arm: the fare comparison needs one pure pt trip in both arms), and
     * the qsim end time of the real base config (36 h; the native PtAndDrtFareUpperBoundHandler reads it
     * unguarded and the fixture config sets none).
     */
    private static void testScenarioSettings(Scenario scenario) {
        // the fixture links carry car (+ drt) only; SubtourModeChoice also draws the network modes ride and bike
        for (Link link : scenario.getNetwork().getLinks().values()) {
            java.util.Set<String> modes = new java.util.HashSet<>(link.getAllowedModes());
            if (modes.contains(TransportMode.car)) {
                modes.add(TransportMode.ride);
                modes.add(TransportMode.bike);
                link.setAllowedModes(modes);
            }
        }
        Config config = scenario.getConfig();
        config.controller().setWriteEventsInterval(1);   // every iteration is inspected
        config.qsim().setEndTime(36 * 3600.0);
        config.replanning().clearStrategySettings();
        ReplanningConfigGroup.StrategySettings smc = new ReplanningConfigGroup.StrategySettings();
        smc.setStrategyName("SubtourModeChoice");
        smc.setSubpopulation("person");
        smc.setWeight(1.0);
        config.replanning().addStrategySettings(smc);
        config.scoring().getModes().get(TransportMode.walk).setMarginalUtilityOfTraveling(-12.0);
        config.scoring().getModes().get(TransportMode.drt).setMarginalUtilityOfTraveling(-60.0);
    }

    /** A rail line in both directions on the fixture square, every 10 min 06-10 h and 15-19 h, 120 s ride. */
    private static void writeTwoDirectionRail(Path scheduleFile, Path vehiclesFile) {
        Config c = ConfigUtils.createConfig();
        c.global().setCoordinateSystem("EPSG:25832");
        Scenario s = ScenarioUtils.createScenario(c);
        TransitSchedule schedule = s.getTransitSchedule();
        TransitScheduleFactory f = schedule.getFactory();
        Vehicles vehicles = s.getTransitVehicles();
        VehiclesFactory vf = vehicles.getFactory();
        VehicleType type = vf.createVehicleType(Id.create("rail_type", VehicleType.class));
        type.setNetworkMode("rail");
        type.getCapacity().setSeats(100);
        type.getCapacity().setStandingRoom(0);
        vehicles.addVehicleType(type);

        TransitStopFacility a = stop(f, schedule, "A", 900, 100, "l0");
        TransitStopFacility b = stop(f, schedule, "B", 1000, 900, "l1");
        TransitStopFacility br = stop(f, schedule, "B_r", 1000, 890, "l1r");
        TransitStopFacility ar = stop(f, schedule, "A_r", 890, 100, "l0r");
        TransitLine line = f.createTransitLine(Id.create("rail_AB", TransitLine.class));
        line.addRoute(route(f, vehicles, vf, type, "fwd", a, b, "l0", "l1", 6, 10));
        line.addRoute(route(f, vehicles, vf, type, "back", br, ar, "l1r", "l0r", 15, 19));
        schedule.addTransitLine(line);
        new TransitScheduleWriter(schedule).writeFile(scheduleFile.toString());
        new MatsimVehicleWriter(vehicles).writeFile(vehiclesFile.toString());
    }

    private static TransitStopFacility stop(TransitScheduleFactory f, TransitSchedule schedule, String id,
                                            double x, double y, String link) {
        TransitStopFacility stop = f.createTransitStopFacility(Id.create(id, TransitStopFacility.class),
                new Coord(x, y), false);
        stop.setLinkId(Id.createLinkId(link));
        schedule.addStopFacility(stop);
        return stop;
    }

    private static TransitRoute route(TransitScheduleFactory f, Vehicles vehicles, VehiclesFactory vf,
                                      VehicleType type, String id, TransitStopFacility from, TransitStopFacility to,
                                      String fromLink, String toLink, int firstHour, int lastHour) {
        NetworkRoute netRoute = RouteUtils.createLinkNetworkRouteImpl(Id.create(fromLink, Link.class), List.of(),
                Id.create(toLink, Link.class));
        List<TransitRouteStop> stops = List.of(f.createTransitRouteStop(from, 0.0, 0.0),
                f.createTransitRouteStop(to, 120.0, 120.0));
        TransitRoute route = f.createTransitRoute(Id.create(id, TransitRoute.class), netRoute, stops, "rail");
        int n = 0;
        for (int t = firstHour * 3600; t <= lastHour * 3600; t += 600) {
            Id<Vehicle> vehicleId = Id.createVehicleId(id + "_" + n);
            vehicles.addVehicle(vf.createVehicle(vehicleId, type));
            Departure dep = f.createDeparture(Id.create(id + "_" + n, Departure.class), t);
            dep.setVehicleId(vehicleId);
            route.addDeparture(dep);
            n++;
        }
        return route;
    }

    /** One pt agent (home at stop A, work at stop B, two train trips) and eight car agents. */
    private static Population demand() {
        Population pop = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        PopulationFactory pf = pop.getFactory();
        pop.addPerson(tour(pf, PT_AGENT, TransportMode.pt, new Coord(900, 140), new Coord(960, 900), 7 * 3600));
        for (int i = 0; i < 8; i++) {
            pop.addPerson(tour(pf, "car_" + i, TransportMode.car, new Coord(150 + 90 * i, 150),
                    new Coord(950, 200 + 90 * i), 7 * 3600 + 300 * i));
        }
        return pop;
    }

    private static Person tour(PopulationFactory pf, String id, String mode, Coord home, Coord work, double leave) {
        Person p = pf.createPerson(Id.createPersonId(id));
        PopulationUtils.putSubpopulation(p, "person");
        Plan plan = pf.createPlan();
        Activity h1 = pf.createActivityFromCoord("home_57600", home);
        h1.setEndTime(leave);
        plan.addActivity(h1);
        plan.addLeg(pf.createLeg(mode));
        Activity w = pf.createActivityFromCoord("work_28800", work);
        w.setEndTime(16 * 3600);
        plan.addActivity(w);
        plan.addLeg(pf.createLeg(mode));
        plan.addActivity(pf.createActivityFromCoord("home_57600", home));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        return p;
    }

    @Test
    @DisplayName("noAgentGetsDrtLeg: the DRT arm draws drt (control); without DRT no agent ever gets a drt leg,"
            + " neither as main mode nor as rail feeder, in any iteration")
    void noAgentGetsDrtLeg() {
        assertThat(ON.drtDepartures().values().stream().mapToLong(Long::longValue).sum())
                .as("positive control: SubtourModeChoice draws drt in the DRT arm").isPositive();
        assertThat(OFF_ARM.drtDepartures()).as("drt departures per iteration").hasSize(LAST_ITERATION + 1)
                .allSatisfy((it, n) -> assertThat(n).as("iteration " + it).isZero());
        assertThat(OFF_ARM.drtInteractions()).allSatisfy((it, n) -> assertThat(n).as("iteration " + it).isZero());
        assertThat(OFF_ARM.drtLegsInOutputPlans()).isZero();
    }

    @Test
    @DisplayName("ptFaresUnchangedWithoutDrt: a pure pt agent with two train trips pays the same, cap refund"
            + " included, and has the same effective scoring parameters as with DRT")
    void ptFaresUnchangedWithoutDrt() {
        // the premise: one pure pt trip there and back in both arms (walk access/egress, no drt feeder)
        assertThat(ON.ptAgentLegModesIt0()).as("DRT arm, iteration 0").contains(TransportMode.pt)
                .doesNotContain(TransportMode.drt);
        assertThat(OFF_ARM.ptAgentLegModesIt0()).isEqualTo(ON.ptAgentLegModesIt0());
        assertThat(ON.ptAgentLegModesIt0()).filteredOn(TransportMode.pt::equals).hasSize(2);

        assertThat(ON.ptAgentMoney()).as("two fares + the daily-cap refund").hasSize(3)
                .anyMatch(m -> m.contains("pt fare refund"));
        assertThat(OFF_ARM.ptAgentMoney()).isEqualTo(ON.ptAgentMoney());

        ScoringParameters on = ON.ptAgentScoring();
        ScoringParameters off = OFF_ARM.ptAgentScoring();
        assertThat(off.marginalUtilityOfMoney).isEqualTo(on.marginalUtilityOfMoney);
        assertThat(off.modeParams.keySet()).isEqualTo(on.modeParams.keySet()).contains(TransportMode.pt);
        on.modeParams.forEach((mode, p) -> assertThat(describe(off.modeParams.get(mode))).as(mode)
                .isEqualTo(describe(p)));
    }

    private static String describe(ModeUtilityParameters p) {
        return p.marginalUtilityOfTraveling_s + "|" + p.marginalUtilityOfDistance_m + "|" + p.monetaryDistanceCostRate
                + "|" + p.constant + "|" + p.dailyMoneyConstant + "|" + p.dailyUtilityConstant;
    }

    @Test
    @DisplayName("configDiffOnlyDrtSections: the two output configs equal the committed config_diff fixtures"
            + " (analysis/lausitz/kpi/tests/test_config_diff.py checks the diff stays in the DRT sections)")
    void configDiffOnlyDrtSections() throws Exception {
        Path fixtures = repoRoot().resolve("analysis/lausitz/kpi/tests/fixtures/drt_off");
        // gzip: the scoring module alone (the SnzActivities activity types) is 1.8 MB of plain XML
        Map<String, String> fresh = Map.of(
                "drt_on.output_config.xml.gz", normalised(ON.outputConfig()),
                "drt_off.output_config.xml.gz", normalised(OFF_ARM.outputConfig()));
        if (Boolean.getBoolean(REGENERATE)) {
            Files.createDirectories(fixtures);
            for (var e : fresh.entrySet()) {
                // GZIPOutputStream writes mtime 0: the same content gives the same bytes
                try (var out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(fixtures.resolve(e.getKey())))) {
                    out.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                }
            }
        }
        for (var e : fresh.entrySet()) {
            Path committed = fixtures.resolve(e.getKey());
            assertThat(committed).as("fixture missing - run this test once with -D" + REGENERATE + "=true").exists();
            String stored;
            try (var in = new java.util.zip.GZIPInputStream(Files.newInputStream(committed))) {
                stored = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            }
            assertThat(stored).as(e.getKey() + " drifted from the composition; regenerate with -D" + REGENERATE
                    + "=true and re-run test_config_diff.py").isEqualTo(e.getValue());
        }
    }

    /** The output config with the machine-local temp root replaced, LF line ends. */
    private static String normalised(Path outputConfig) throws Exception {
        String text = Files.readString(outputConfig, StandardCharsets.UTF_8).replace("\r\n", "\n");
        String root = FIXTURE_ROOT.toString();
        return text.replace(root, "FIXTURE").replace(root.replace('\\', '/'), "FIXTURE").replace('\\', '/');
    }

    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("analysis/lausitz/kpi"))) {
            p = p.getParent();
        }
        assertThat(p).as("repository root (with analysis/lausitz/kpi) above " + Path.of("").toAbsolutePath())
                .isNotNull();
        return p;
    }
}
