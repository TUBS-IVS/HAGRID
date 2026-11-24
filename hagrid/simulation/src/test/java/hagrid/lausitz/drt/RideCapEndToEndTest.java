package hagrid.lausitz.drt;

import com.google.inject.Key;
import hagrid.lausitz.modular.ModularDispatchModule;
import hagrid.lausitz.modular.ModularPlanStats;
import hagrid.lausitz.shareduse.DeliveryChannelResolver;
import hagrid.lausitz.shareduse.SharedUse;
import hagrid.lausitz.shareduse.SharedUseModule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEventHandler;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleSpecification;
import org.matsim.contrib.dvrp.fleet.FleetWriter;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEventHandler;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.mobsim.framework.events.MobsimInitializedEvent;
import org.matsim.core.mobsim.framework.listeners.MobsimInitializedListener;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.testcases.MatsimTestUtils;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runner key {@code drtEnforceRideCap} (task DC) in a real QSim, wired as the runner wires the arms
 * ({@code DrtConfigComposer.installModules}, the passenger detour limit 2 / 900 s, {@code installRideCap}, then the
 * 1c / 1d module last).
 *
 * <p>One vehicle, a hub H with dead-end branches (E1 700 s, E3 400 s from H) and an access chain
 * {@code x_in -> xs (50 s) -> a_in -> H}. Passenger A rides to E1 and is accepted first. Passenger B (H to E3) asks
 * later; the operator's cheapest insertion drops B first, which stretches A's ride by about 2 x 400 s plus a stop,
 * above A's min(2 x direct, direct + 900 s) but inside the deadline the native check protects A with (latestStart +
 * maxRide). Every other insertion of B breaks B's own cap or wait bound, so with the key on B is rejected.
 * <ul>
 *   <li><b>scheduled</b>: the vehicle starts at {@code x_in}, A boards at H; B asks while the vehicle drives to A;</li>
 *   <li><b>on board</b>: A boards at {@code x_in} where the vehicle stands; B asks while A rides along {@code xs};</li>
 *   <li><b>at the stop</b>: the vehicle stands at H, B asks while A's pickup stop is under way.</li>
 * </ul>
 * The assertions are on the performed rides (dropoff minus pickup event) against the cap of the submission event.
 */
@DisplayName("drtEnforceRideCap: a later insertion may not stretch an accepted passenger past its cap (QSim)")
class RideCapEndToEndTest {

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    private static final double ALPHA = 2.0;
    private static final double ABS_S = 900.0;
    /** As in {@code DetourConstraintTest}: the QSim takes about a second more per link than the free-flow estimate. */
    private static final double FREE_FLOW_TOLERANCE_S = 5.0;

    private static final String PAX_A = "pax_a";
    private static final String PAX_B = "pax_b";
    private static final String PARCEL = SharedUse.PARCEL_PERSON_PREFIX + "ridecap_1_B2C";

    enum Concept { BASE, SHARED_USE, MODULAR }

    enum Case {
        /** vehicle at x_in, A boards at H (a_in) at 1000, B asks at 1010 while the vehicle drives to A */
        SCHEDULED("x_in", "a_in", 1010.0),
        /** vehicle and A at x_in at 1000, B asks at 1080 while A rides on xs */
        ON_BOARD("x_in", "x_in", 1080.0),
        /** vehicle and A at H (a_in) at 1000, B asks at 1010 during A's pickup stop */
        AT_STOP("a_in", "a_in", 1010.0);

        final String vehicleStart;
        final String firstFrom;
        final double secondDep;

        Case(String vehicleStart, String firstFrom, double secondDep) {
            this.vehicleStart = vehicleStart;
            this.firstFrom = firstFrom;
            this.secondDep = secondDep;
        }
    }

    // ---- positive control and the fix, per case (baseline arm) ---------------------------------------------------

    @ParameterizedTest
    @EnumSource(Case.class)
    @DisplayName("key off (native): the later insertion stretches the accepted passenger past its cap")
    void offStretchesTheAcceptedPassenger(Case c) throws Exception {
        Run run = run(new Setup(Concept.BASE, false, c, PAX_A, false));
        Trip a = run.tripOf(PAX_A);
        Trip b = run.tripOf(PAX_B);
        assertThat(b.served()).as("B served").isTrue();
        assertThat(b.dropoff).as("B dropped first").isLessThan(a.dropoff);
        assertThat(a.ride()).as("A: ride %s s, cap %s s", a.ride(), a.maxRide).isGreaterThan(a.maxRide);
        assertThat(a.maxRide).isEqualTo(limit(a.direct));
    }

    @ParameterizedTest
    @EnumSource(Case.class)
    @DisplayName("key on: that insertion is infeasible; A stays within its cap, B is rejected")
    void onKeepsTheAcceptedPassengerWithinItsCap(Case c) throws Exception {
        Run run = run(new Setup(Concept.BASE, true, c, PAX_A, false));
        assertCapKept(run);
    }

    // ---- per concept: the optimizer each concept really uses ----------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = Concept.class, names = {"SHARED_USE", "MODULAR"})
    @DisplayName("1c / 1d, key off: the same stretch happens (positive control per concept)")
    void conceptOff(Concept concept) throws Exception {
        Run run = run(new Setup(concept, false, Case.SCHEDULED, PAX_A, false));
        Trip a = run.tripOf(PAX_A);
        assertThat(run.tripOf(PAX_B).served()).isTrue();
        assertThat(a.ride()).as("%s A: ride %s s, cap %s s", concept, a.ride(), a.maxRide).isGreaterThan(a.maxRide);
        assertThat(run.strategy).as(concept + ": native strategy").isNotInstanceOf(RideCapCostCalculationStrategy.class);
    }

    @ParameterizedTest
    @EnumSource(value = Concept.class, names = {"SHARED_USE", "MODULAR"})
    @DisplayName("1c / 1d, key on: the check acts in the concept's own optimizer (A within cap, B rejected)")
    void conceptOn(Concept concept) throws Exception {
        Run run = run(new Setup(concept, true, Case.SCHEDULED, PAX_A, false));
        assertCapKept(run);
        assertThat(run.strategy).as(concept + ": the modal strategy").isInstanceOf(RideCapCostCalculationStrategy.class);
    }

    @Test
    @DisplayName("1c, key on: an accepted parcel is not capped (a later passenger still stretches it past its cap)")
    void parcelNotCapped() throws Exception {
        // the cap on the DEFAULT set, so the parcel carries one too (production parcels: +Inf)
        Run run = run(new Setup(Concept.SHARED_USE, true, Case.SCHEDULED, PARCEL, true));
        Trip parcel = run.tripOf(PARCEL);
        Trip b = run.tripOf(PAX_B);
        assertThat(parcel.maxRide).as("the parcel carries a finite cap").isEqualTo(limit(parcel.direct));
        assertThat(b.served()).as("B served").isTrue();
        assertThat(b.dropoff).as("B dropped first").isLessThan(parcel.dropoff);
        assertThat(parcel.ride()).as("parcel: ride %s s, cap %s s", parcel.ride(), parcel.maxRide)
                .isGreaterThan(parcel.maxRide);
        assertThat(b.ride()).isLessThanOrEqualTo(b.maxRide + FREE_FLOW_TOLERANCE_S);
    }

    private static void assertCapKept(Run run) {
        Trip a = run.tripOf(PAX_A);
        Trip b = run.tripOf(PAX_B);
        assertThat(a.served()).as("A served").isTrue();
        assertThat(a.ride()).as("A: ride %s s, cap %s s", a.ride(), a.maxRide)
                .isLessThanOrEqualTo(a.maxRide + FREE_FLOW_TOLERANCE_S);
        assertThat(b.served()).as("B has no feasible insertion left").isFalse();
        assertThat(b.rejected).as("B rejected").isTrue();
    }

    // ---- fixture ---------------------------------------------------------------------------------------------------

    private static double limit(double direct) {
        return Math.min(ALPHA * direct, direct + ABS_S);
    }

    /**
     * @param firstPerson     A's person id (a passenger, or a {@code parcel_} person)
     * @param capOnDefaultSet true: the 2 / 900 s cap goes on the default constraint set (everybody, parcels too);
     *                        false: the runner's passenger set ({@code applyPassengerDetourLimit})
     */
    private record Setup(Concept concept, boolean enforce, Case c, String firstPerson, boolean capOnDefaultSet) {
    }

    private static final class Trip {
        final String person;
        double direct = Double.NaN;
        double maxRide = Double.NaN;
        double pickup = Double.NaN;
        double dropoff = Double.NaN;
        boolean rejected;

        Trip(String person) {
            this.person = person;
        }

        boolean served() {
            return !Double.isNaN(pickup) && !Double.isNaN(dropoff);
        }

        double ride() {
            assertThat(served()).as("%s was served", person).isTrue();
            return dropoff - pickup;
        }
    }

    private record Run(Map<Id<Request>, Trip> trips, Object strategy) {
        Trip tripOf(String person) {
            List<Trip> hits = trips.values().stream().filter(t -> t.person.equals(person)).toList();
            assertThat(hits).as("exactly one request of %s (trips %s)", person, trips.keySet()).hasSize(1);
            return hits.get(0);
        }
    }

    private static final class Recorder implements DrtRequestSubmittedEventHandler, PassengerPickedUpEventHandler,
            PassengerDroppedOffEventHandler, PassengerRequestRejectedEventHandler {
        final Map<Id<Request>, Trip> trips = new LinkedHashMap<>();

        @Override
        public void handleEvent(DrtRequestSubmittedEvent e) {
            Trip t = new Trip(e.getPersonIds().get(0).toString());
            t.direct = e.getUnsharedRideTime();
            t.maxRide = e.getMaxRideDuration();
            trips.put(e.getRequestId(), t);
        }

        @Override
        public void handleEvent(PassengerPickedUpEvent e) {
            trips.get(e.getRequestId()).pickup = e.getTime();
        }

        @Override
        public void handleEvent(PassengerDroppedOffEvent e) {
            trips.get(e.getRequestId()).dropoff = e.getTime();
        }

        @Override
        public void handleEvent(PassengerRequestRejectedEvent e) {
            trips.get(e.getRequestId()).rejected = true;
        }

        @Override
        public void reset(int iteration) {
            trips.clear();
        }
    }

    /** Records the modal CostCalculationStrategy the QSim actually built (one per iteration). */
    private static final class StrategyProbe implements MobsimInitializedListener {
        Object strategy;

        @Override
        public void notifyMobsimInitialized(MobsimInitializedEvent e) {
            // QSim scope: the binding lives in the QSim's child injector
            strategy = ((org.matsim.core.mobsim.qsim.QSim) e.getQueueSimulation()).getChildInjector().getInstance(Key.get(
                    org.matsim.contrib.drt.optimizer.insertion.CostCalculationStrategy.class,
                    DvrpModes.mode(TransportMode.drt)));
        }
    }

    private Run run(Setup s) throws Exception {
        // One directory per setup, NOT utils.getOutputDirectory(): that one is per method and is deleted at the start
        // of every parameterized invocation, which fails on Windows while the previous invocation's freshly written
        // png is still locked (seen on the 1c runs).
        Path dir = java.nio.file.Files.createDirectories(Path.of("test", "output", "hagrid", "lausitz", "drt",
                "RideCapEndToEndTest", s.concept() + "_" + s.c() + "_" + (s.enforce() ? "on" : "off")
                        + (s.capOnDefaultSet() ? "_defaultSetCap" : "")));
        Network net = network();
        Path netFile = dir.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());
        Path fleet = dir.resolve("fleet.xml.gz");
        writeFleet(s.c().vehicleStart, fleet);

        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.network().setInputFile(netFile.toString());
        config.controller().setOutputDirectory(dir.resolve("matsim").toString());
        config.controller().setLastIteration(0);
        config.controller().setOverwriteFileSetting(
                OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        config.qsim().setEndTime(30 * 3600.0);
        for (String act : List.of("home", "work")) {
            ScoringConfigGroup.ActivityParams p = new ScoringConfigGroup.ActivityParams(act);
            p.setTypicalDuration(8 * 3600);
            config.scoring().addActivityParams(p);
        }
        DrtConfigComposer.composeConfig(config, "UNUSED_for_door2door.shp", fleet.toString(), 1);
        DrtConfigGroup drtCfg = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
        drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
        drtCfg.setDrtServiceAreaShapeFile(null);
        if (s.capOnDefaultSet()) {
            DrtOptimizationConstraintsSetImpl d = drtCfg.addOrGetDrtOptimizationConstraintsParams()
                    .addOrGetDefaultDrtOptimizationConstraintsSet();
            d.maxDetourAlpha = ALPHA;
            d.maxDetourBeta = 0.0;
            d.maxAbsoluteDetour = ABS_S;
        } else {
            DrtConfigComposer.applyPassengerDetourLimit(config, ALPHA, ABS_S);
        }
        if (s.concept() == Concept.SHARED_USE) {
            DrtConfigComposer.composeSharedUse(config);
        }

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories()
                .setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        if (SharedUse.isParcelPerson(s.firstPerson())) {
            addParcel(scenario, s.firstPerson(), 1000.0, s.c().firstFrom, "h1");
        } else {
            addPassenger(scenario, s.firstPerson(), 1000.0, s.c().firstFrom, "h1");
        }
        addPassenger(scenario, PAX_B, s.c().secondDep, "a_in", "h3");

        Recorder recorder = new Recorder();
        StrategyProbe probe = new StrategyProbe();
        Controler controler = new Controler(scenario);
        DrtConfigComposer.installModules(controler);
        if (!s.capOnDefaultSet()) {
            DrtConfigComposer.installPassengerDetourLimit(controler, ALPHA, ABS_S);
        }
        DrtConfigComposer.installRideCap(config, controler::addOverridingModule, s.enforce());
        if (s.concept() == Concept.SHARED_USE) {
            controler.addOverridingModule(new SharedUseModule(drtCfg, 7200.0));
        } else if (s.concept() == Concept.MODULAR) {
            // no tours, never dispatches: only the 1d optimizer, entry factory and timing updater are in effect
            controler.addOverridingModule(new ModularDispatchModule(drtCfg, List.of(), 1.0,
                    new ModularPlanStats(0, 0, 0, 0, Map.of(), Map.of())));
        }
        controler.addOverridingModule(new AbstractModule() {
            @Override
            public void install() {
                addEventHandlerBinding().toInstance(recorder);
                addMobsimListenerBinding().toInstance(probe);
            }
        });
        controler.run();
        return new Run(recorder.trips, probe.strategy);
    }

    private static void writeFleet(String startLink, Path out) {
        DvrpVehicleSpecification v = ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create("drt_0", DvrpVehicle.class))
                .startLinkId(Id.createLinkId(startLink))
                .capacity(SharedUse.SEATS)
                .serviceBeginTime(0.0)
                .serviceEndTime(86400.0)
                .build();
        new FleetWriter(Stream.of(v), new IntegerLoadType("passengers")).write(out.toString());
    }

    private static void addPassenger(Scenario scenario, String id, double dep, String fromLink, String toLink) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(id));
        Plan plan = pf.createPlan();
        Activity home = pf.createActivityFromLinkId("home", Id.createLinkId(fromLink));
        home.setEndTime(dep);
        plan.addActivity(home);
        plan.addLeg(pf.createLeg(TransportMode.drt));
        plan.addActivity(pf.createActivityFromLinkId("work", Id.createLinkId(toLink)));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }

    /** A parcel person with the full attribute set ParcelAgentGenerator writes (ParcelAttributes is strict). */
    private static void addParcel(Scenario scenario, String id, double dep, String fromLink, String toLink) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(id));
        PopulationUtils.putSubpopulation(p, SharedUse.PARCEL_SUBPOPULATION);
        p.getAttributes().putAttribute(SharedUse.LOAD_ATTRIBUTE, 1);
        p.getAttributes().putAttribute(SharedUse.DWELL_ATTRIBUTE, SharedUse.segmentDwellSeconds(1));
        p.getAttributes().putAttribute(SharedUse.WINDOW_END_ATTRIBUTE, SharedUse.WINDOW_END_S);
        p.getAttributes().putAttribute(SharedUse.CHANNEL_ATTRIBUTE, DeliveryChannelResolver.Channel.DOOR.name());
        Plan plan = pf.createPlan();
        Activity depot = pf.createActivityFromLinkId(SharedUse.ACT_DEPOT, Id.createLinkId(fromLink));
        depot.setEndTime(dep);
        plan.addActivity(depot);
        plan.addLeg(pf.createLeg(TransportMode.drt));
        plan.addActivity(pf.createActivityFromLinkId(SharedUse.ACT_DELIVERY, Id.createLinkId(toLink)));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }

    /**
     * Access chain Y -x_in-> X -xs-> S -a_in-> H (100 m, 500 m, 100 m) with the way back, and the dead-end branches
     * H -> E1 7000 m ({@code h1}, 700 s) and H -> E3 4000 m ({@code h3}, 400 s), each with its way back; 10 m/s.
     */
    private static Network network() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node y = node(n, f, "Y", -700, 0);
        Node x = node(n, f, "X", -600, 0);
        Node s = node(n, f, "S", -100, 0);
        Node h = node(n, f, "H", 0, 0);
        Node e1 = node(n, f, "E1", 0, 7000);
        Node e3 = node(n, f, "E3", 0, -4000);
        link(n, f, "x_in", y, x, 100);
        link(n, f, "x_out", x, y, 100);
        link(n, f, "xs", x, s, 500);
        link(n, f, "sx", s, x, 500);
        link(n, f, "a_in", s, h, 100);
        link(n, f, "b_out", h, s, 100);
        link(n, f, "h1", h, e1, 7000);
        link(n, f, "h1r", e1, h, 7000);
        link(n, f, "h3", h, e3, 4000);
        link(n, f, "h3r", e3, h, 4000);
        return n;
    }

    private static Node node(Network n, NetworkFactory f, String id, double x, double y) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, y));
        n.addNode(node);
        return node;
    }

    private static void link(Network n, NetworkFactory f, String id, Node a, Node b, double length) {
        Link l = f.createLink(Id.createLinkId(id), a, b);
        l.setLength(length);
        l.setFreespeed(10.0);
        l.setCapacity(1800);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car, TransportMode.drt));
        n.addLink(l);
    }
}
