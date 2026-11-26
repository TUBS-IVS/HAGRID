package hagrid.lausitz.shareduse;

import hagrid.lausitz.drt.DrtConfigComposer;
import hagrid.lausitz.drt.DrtE2eFixtures;
import hagrid.lausitz.drt.DrtFleetGenerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contrib.drt.optimizer.insertion.DrtInsertionSearch;
import org.matsim.contrib.drt.optimizer.insertion.InsertionCostCalculator;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DetourTimeInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DropoffDetourInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.PickupDetourInfo;
import org.matsim.contrib.drt.optimizer.insertion.selective.SelectiveInsertionSearchParams;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.load.IntegersLoadType;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.run.prepare.PrepareNetwork;
import org.matsim.testcases.MatsimTestUtils;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Audit SU-02: the χ instrument records the EXACT insertion stage only.
 *
 * <p>MATSim's extensive insertion search calls the cost calculator twice per candidate — in the
 * pre-filter on admissible (optimistic, free-flow) detour estimates and in the exact stage on
 * routed detours. The native wiring hands both stages the same modal calculator, so
 * {@link ChiGateStats} used to mix lower-bound estimates into the per-segment minimum and count
 * every surviving candidate twice. {@link SharedUseModule} now gives the pre-filter a gate on
 * {@link ChiGateStats#NO_OP}.
 *
 * <p><b>How the exact stage is counted independently.</b> The spy below does not trust the wiring
 * under test: it is bound over the modal {@link InsertionCostCalculator} and counts a call only if
 * MATSim's {@code BestInsertionFinder} — the exact stage's caller — is on the stack. Under the
 * native wiring it would therefore see (and ignore) the pre-filter calls, while the stats record
 * both stages, and the equality fails.
 */
@DisplayName("ChiGateStats wiring: exact insertion stage only (SU-02)")
class ChiGateStatsWiringTest {

    private static final String EXACT_STAGE_CALLER =
            "org.matsim.contrib.drt.optimizer.insertion.BestInsertionFinder";
    private static final String NATIVE_SEARCH_CLASS =
            "org.matsim.contrib.drt.optimizer.insertion.extensive.ExtensiveInsertionSearch";

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    @Test
    @DisplayName("recordedEvaluations() equals the number of exact-stage parcel evaluations")
    void recordsExactStageOnly() throws Exception {
        SharedUseRun run = runSharedUse(600.0);

        assertThat(run.exactParcelEvaluations)
                .as("positive control: the parcel must reach the exact stage at all")
                .isPositive();
        assertThat(run.stats.recordedEvaluations())
                .as("the stats must record the exact-stage evaluations and nothing else"
                        + " (more = pre-filter estimates leak in)")
                .isEqualTo(run.exactParcelEvaluations);
        assertThat(run.searchClasses)
                .as("the replacement provider still builds MATSim's extensive search")
                .containsExactly(NATIVE_SEARCH_CLASS);
    }

    @Test
    @DisplayName("a segment whose candidates all die in the pre-filter still counts as chi-blocked")
    void prefilterChiBlockCountsAsBlockedSegment() throws Exception {
        // chi=0: every candidate of the one segment has a positive estimated drive detour (the
        // delivery link is not the depot link), so the pre-filter's gate drops them all and the
        // exact stage never sees the parcel. The simulation drops them BECAUSE of chi, so the
        // segment must still read as chi-blocked (wasBlocked feeds
        // segments_window_expired_chi_blocked in SharedUseKpiHandler).
        SharedUseRun run = runSharedUse(0.0);
        Id<Person> parcel = Id.createPersonId(SharedUse.PARCEL_PERSON_PREFIX + "test_1_B2C");

        assertThat(run.exactParcelEvaluations)
                .as("precondition: all candidates died in the pre-filter")
                .isZero();
        assertThat(run.stats.wasBlocked(parcel)).as("pre-filter chi drop is a chi block").isTrue();
        assertThat(run.stats.blockedSegmentCount()).isEqualTo(1);
        assertThat(run.stats.recordedEvaluations())
                .as("but its estimates are not recorded as evaluations")
                .isEqualTo(run.exactParcelEvaluations);
        assertThat(run.stats.blockedAttempts())
                .as("attempts are exact-stage only")
                .isZero();
        assertThat(run.stats.detourBySegment()).as("no detour row without an exact evaluation").isEmpty();
    }

    @Test
    @DisplayName("the bridge class is pinned to drt 2025.0")
    void drtVersionIsTheOneTheBridgeWasCheckedAgainst() throws Exception {
        // SplitStageExtensiveInsertionSearch re-implements a package-private MATSim provider lambda
        // (checked by javap against drt 2025.0). A MATSim bump must fail here so the bridge is
        // re-checked instead of silently diverging from the native provider.
        var props = new java.util.Properties();
        try (var in = SelectiveInsertionSearchParams.class.getClassLoader().getResourceAsStream(
                "META-INF/maven/org.matsim.contrib/drt/pom.properties")) {
            assertThat(in).as("drt pom.properties on the classpath").isNotNull();
            props.load(in);
        }
        assertThat(props.getProperty("version")).isEqualTo("2025.0");
    }

    private record SharedUseRun(ChiGateStats stats, long exactParcelEvaluations, List<String> searchClasses) {
    }

    private SharedUseRun runSharedUse(double chi) throws Exception {
        AtomicLong exactParcelEvaluations = new AtomicLong();
        List<String> searchClasses = new CopyOnWriteArrayList<>();

        Fixture fx = fixture(true);
        // A parcel that never gets in is dropped from the retry queue past its window WITHOUT a
        // rejection event and waits forever; without a hard end time the QSim would never stop.
        fx.scenario.getConfig().qsim().setEndTime(30 * 3600.0);
        fx.scenario.getConfig().qsim().setSimEndtimeInterpretation(
                org.matsim.core.config.groups.QSimConfigGroup.EndtimeInterpretation.onlyUseEndtime);
        Controler controler = new Controler(fx.scenario);
        DrtConfigComposer.installModules(controler);
        controler.addOverridingModule(new SharedUseModule(fx.drtCfg, chi));
        // Controler-level QSim overrides are applied AFTER the ones installed from modules
        // (QSimProvider), so this spy wraps the production gate whatever it is wired into.
        controler.addOverridingQSimModule(
                new ProbeModule(fx.drtCfg.getMode(), exactParcelEvaluations, searchClasses, null));

        controler.run();

        return new SharedUseRun(controler.getInjector().getInstance(ChiGateStats.class),
                exactParcelEvaluations.get(), searchClasses);
    }

    @Test
    @DisplayName("without SharedUseModule the native extensive search is untouched")
    void nativeRunKeepsNativeSearch() throws Exception {
        List<String> searchClasses = new CopyOnWriteArrayList<>();
        List<String> costCalculatorClasses = new CopyOnWriteArrayList<>();

        Fixture fx = fixture(false);
        Controler controler = new Controler(fx.scenario);
        DrtConfigComposer.installModules(controler);
        controler.addOverridingQSimModule(
                new ProbeModule(fx.drtCfg.getMode(), null, searchClasses, costCalculatorClasses));

        controler.run();

        // Not a check of our code (SharedUseModule is not installed here): it pins
        // NATIVE_SEARCH_CLASS to what MATSim itself builds, so the shared-use test above compares
        // against the real native class and not against a typo.
        assertThat(searchClasses).containsExactly(NATIVE_SEARCH_CLASS);
        assertThat(costCalculatorClasses).singleElement().asString()
                .doesNotContain(ChiGateInsertionCostCalculator.class.getSimpleName());
    }

    @Test
    @DisplayName("SharedUseModule refuses a non-extensive insertion search")
    void refusesNonExtensiveSearch() throws Exception {
        Fixture fx = fixture(true);
        // The replacement provider rebuilds ExtensiveInsertionSearch; on any other search type it
        // would silently swap the search algorithm, so the module must fail loudly instead.
        fx.drtCfg.removeParameterSet(fx.drtCfg.getDrtInsertionSearchParams());
        fx.drtCfg.setDrtInsertionSearchParams(new SelectiveInsertionSearchParams());
        Controler controler = new Controler(fx.scenario);
        DrtConfigComposer.installModules(controler);
        controler.addOverridingModule(new SharedUseModule(fx.drtCfg, 600.0));

        assertThatThrownBy(controler::run)
                .hasStackTraceContaining("SharedUseModule requires ExtensiveInsertionSearchParams");
    }

    @Test
    @DisplayName("NO_OP changes nothing but the record: same verdict, same cost")
    void noOpGateDecidesExactlyLikeTheRecordingGate() {
        DvrpLoadType loadType = new IntegersLoadType("passengers", "parcels");
        InsertionCostCalculator delegate = (req, ins, d) -> 17.0 + d.getTotalTimeLoss();
        DrtRequest parcel = DrtRequest.newBuilder().id(Id.create("r1", Request.class))
                .passengerIds(List.of(Id.createPersonId("parcel_x_1_B2C"))).mode("drt")
                .load(DvrpLoadType.fromArray(loadType, 0, 3)).build();
        DrtRequest pax = DrtRequest.newBuilder().id(Id.create("r2", Request.class))
                .passengerIds(List.of(Id.createPersonId("person_1"))).mode("drt")
                .load(DvrpLoadType.fromArray(loadType, 1, 0)).build();
        DetourTimeInfo[] detours = {detour(90, 360), detour(90, 2000), detour(0, 0), detour(800, 900)};

        for (double chi : new double[]{-1.0, 0.0, 600.0}) {
            ChiGateStats recording = new ChiGateStats();
            var real = new ChiGateInsertionCostCalculator(delegate, chi, loadType, 60.0, recording);
            var noOp = new ChiGateInsertionCostCalculator(delegate, chi, loadType, 60.0, ChiGateStats.NO_OP);
            for (DrtRequest req : List.of(parcel, pax)) {
                for (DetourTimeInfo d : detours) {
                    assertThat(noOp.calculate(req, null, d))
                            .as("chi=%s req=%s", chi, req.getId())
                            .isEqualTo(real.calculate(req, null, d));
                }
            }
            assertThat(recording.recordedEvaluations()).isEqualTo(detours.length);
        }
        assertThat(ChiGateStats.NO_OP.recordedEvaluations()).isZero();
        assertThat(ChiGateStats.NO_OP.blockedAttempts()).isZero();
        assertThat(ChiGateStats.NO_OP.blockedSegmentCount()).isZero();
    }

    @Test
    @DisplayName("prefilterRecorder: same verdict, marks blocked segments, records nothing else")
    void prefilterRecorderKeepsOnlyTheBlockedSegmentFact() {
        DvrpLoadType loadType = new IntegersLoadType("passengers", "parcels");
        InsertionCostCalculator delegate = (req, ins, d) -> 17.0 + d.getTotalTimeLoss();
        Id<Person> parcelId = Id.createPersonId("parcel_x_1_B2C");
        DrtRequest parcel = DrtRequest.newBuilder().id(Id.create("r1", Request.class))
                .passengerIds(List.of(parcelId)).mode("drt")
                .load(DvrpLoadType.fromArray(loadType, 0, 3)).build();
        ChiGateStats shared = new ChiGateStats();
        var exact = new ChiGateInsertionCostCalculator(delegate, 600.0, loadType, 60.0, new ChiGateStats());
        var prefilter = new ChiGateInsertionCostCalculator(delegate, 600.0, loadType, 60.0,
                shared.prefilterRecorder());

        for (DetourTimeInfo d : new DetourTimeInfo[]{detour(90, 360), detour(90, 2000)}) {
            assertThat(prefilter.calculate(parcel, null, d)).isEqualTo(exact.calculate(parcel, null, d));
        }
        assertThat(shared.wasBlocked(parcelId)).as("the 2000 s candidate was blocked").isTrue();
        assertThat(shared.blockedSegmentCount()).isEqualTo(1);
        assertThat(shared.blockedAttempts()).isZero();
        assertThat(shared.recordedEvaluations()).isZero();
        assertThat(shared.detourBySegment()).isEmpty();
        shared.reset();
        assertThat(shared.wasBlocked(parcelId)).as("reset clears pre-filter blocks too").isFalse();
    }

    // --- spy / probes ---

    /** Counts exact-stage parcel evaluations, identified by MATSim's call path, not by wiring. */
    private static final class ExactStageSpy implements InsertionCostCalculator {
        private final InsertionCostCalculator delegate;
        private final AtomicLong exactParcelEvaluations;

        ExactStageSpy(InsertionCostCalculator delegate, AtomicLong exactParcelEvaluations) {
            this.delegate = delegate;
            this.exactParcelEvaluations = exactParcelEvaluations;
        }

        @Override
        public double calculate(DrtRequest request, org.matsim.contrib.drt.optimizer.insertion
                .InsertionGenerator.Insertion insertion, DetourTimeInfo detourTimeInfo) {
            if (ChiGateInsertionCostCalculator.isParcel(request) && calledFromExactStage()) {
                exactParcelEvaluations.incrementAndGet();
            }
            return delegate.calculate(request, insertion, detourTimeInfo);
        }

        private static boolean calledFromExactStage() {
            return StackWalker.getInstance().walk(frames ->
                    frames.anyMatch(f -> f.getClassName().equals(EXACT_STAGE_CALLER)));
        }
    }

    private static final class Probe {
    }

    /**
     * Test-only QSim overrides. Controler-level QSim overrides are applied AFTER the ones installed
     * from modules ({@code QSimProvider}), so the spy wraps the production gate whatever stage it is
     * wired into. The probes record what the QSim injector actually built (the modal
     * {@link DrtInsertionSearch} is an eager singleton, so this is the instance the run uses).
     */
    private static final class ProbeModule extends AbstractDvrpModeQSimModule {
        private final AtomicLong exactParcelEvaluations; // null = no spy
        private final List<String> searchClasses;
        private final List<String> costCalculatorClasses; // null = no probe

        ProbeModule(String mode, AtomicLong exactParcelEvaluations, List<String> searchClasses,
                    List<String> costCalculatorClasses) {
            super(mode);
            this.exactParcelEvaluations = exactParcelEvaluations;
            this.searchClasses = searchClasses;
            this.costCalculatorClasses = costCalculatorClasses;
        }

        @Override
        protected void configureQSim() {
            if (exactParcelEvaluations != null) {
                bindModal(InsertionCostCalculator.class).toProvider(modalProvider(getter ->
                        new ExactStageSpy(getter.getModal(ChiGateInsertionCostCalculator.class),
                                exactParcelEvaluations)));
            }
            bindModal(Probe.class).toProvider(modalProvider(getter -> {
                searchClasses.add(getter.getModal(DrtInsertionSearch.class).getClass().getName());
                if (costCalculatorClasses != null) {
                    costCalculatorClasses.add(
                            getter.getModal(InsertionCostCalculator.class).getClass().getName());
                }
                return new Probe();
            })).asEagerSingleton();
        }
    }

    private static DetourTimeInfo detour(double pickupTimeLoss, double dropoffTimeLoss) {
        return new DetourTimeInfo(new PickupDetourInfo(0.0, pickupTimeLoss),
                new DropoffDetourInfo(0.0, dropoffTimeLoss));
    }

    // --- fixture (same shape as SharedUseDispatchTest) ---

    private record Fixture(Scenario scenario, DrtConfigGroup drtCfg) {
    }

    private Fixture fixture(boolean sharedUse) throws Exception {
        Path dir = Path.of(utils.getOutputDirectory());
        Network net = grid();
        Path serviceAreaShp = dir.resolve("service_area.shp");
        DrtE2eFixtures.writeSquareShapefile(serviceAreaShp, 2000);
        PrepareNetwork.prepareDrtNetwork(net, serviceAreaShp.toString());
        Path netFile = dir.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());

        Path fleet = dir.resolve("fleet.xml.gz");
        DrtFleetGenerator.write(net, 4, SharedUse.SEATS, 0.0, 86400.0, fleet);

        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.network().setInputFile(netFile.toString());
        config.controller().setOutputDirectory(dir.resolve("matsim").toString());
        config.controller().setLastIteration(0);
        config.controller().setOverwriteFileSetting(
                OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);

        DrtConfigComposer.composeConfig(config, "UNUSED_for_door2door.shp", fleet.toString(), 12);
        DrtConfigGroup drtCfg = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
        drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
        drtCfg.setDrtServiceAreaShapeFile(null);
        if (sharedUse) {
            DrtConfigComposer.composeSharedUse(config);
        }

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories()
                .setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        if (sharedUse) {
            addParcelPerson(scenario);
        }
        return new Fixture(scenario, drtCfg);
    }

    private static void addParcelPerson(Scenario scenario) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(SharedUse.PARCEL_PERSON_PREFIX + "test_1_B2C"));
        PopulationUtils.putSubpopulation(p, SharedUse.PARCEL_SUBPOPULATION);
        p.getAttributes().putAttribute(SharedUse.LOAD_ATTRIBUTE, 3);
        p.getAttributes().putAttribute(SharedUse.DWELL_ATTRIBUTE, SharedUse.segmentDwellSeconds(3));
        p.getAttributes().putAttribute(SharedUse.WINDOW_END_ATTRIBUTE, SharedUse.WINDOW_END_S);
        p.getAttributes().putAttribute(SharedUse.CHANNEL_ATTRIBUTE,
                DeliveryChannelResolver.Channel.DOOR.name());

        Plan plan = pf.createPlan();
        var depot = pf.createActivityFromLinkId(SharedUse.ACT_DEPOT, Id.createLinkId("l0"));
        depot.setEndTime(8 * 3600.0);
        plan.addActivity(depot);
        plan.addLeg(pf.createLeg("drt"));
        plan.addActivity(pf.createActivityFromLinkId(SharedUse.ACT_DELIVERY, Id.createLinkId("l2")));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }

    private static Network grid() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node[] nodes = new Node[4];
        double[][] xy = {{100, 100}, {1000, 100}, {1000, 1000}, {100, 1000}};
        for (int i = 0; i < 4; i++) {
            nodes[i] = f.createNode(Id.createNodeId("n" + i), new Coord(xy[i][0], xy[i][1]));
            n.addNode(nodes[i]);
        }
        for (int i = 0; i < 4; i++) {
            addLink(n, f, "l" + i, nodes[i], nodes[(i + 1) % 4]);
            addLink(n, f, "l" + i + "r", nodes[(i + 1) % 4], nodes[i]);
        }
        return n;
    }

    private static void addLink(Network n, NetworkFactory f, String id, Node a, Node b) {
        Link l = f.createLink(Id.createLinkId(id), a, b);
        l.setLength(1000);
        l.setFreespeed(13.9);
        l.setCapacity(1800);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of("car"));
        n.addLink(l);
    }
}
