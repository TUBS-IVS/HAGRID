package hagrid.lausitz.drt;

import com.google.inject.Key;
import hagrid.lausitz.shareduse.ParcelFloorStopTimeCalculator;
import hagrid.lausitz.shareduse.SharedUse;
import hagrid.lausitz.shareduse.SharedUseModule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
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
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.drt.stops.DefaultStopTimeCalculator;
import org.matsim.contrib.drt.stops.ParallelStopTimeCalculator;
import org.matsim.contrib.drt.stops.StopTimeCalculator;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEventHandler;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.contrib.dvrp.vrpagent.TaskEndedEvent;
import org.matsim.contrib.dvrp.vrpagent.TaskEndedEventHandler;
import org.matsim.contrib.dvrp.vrpagent.TaskStartedEvent;
import org.matsim.contrib.dvrp.vrpagent.TaskStartedEventHandler;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.run.prepare.PrepareNetwork;
import org.matsim.testcases.MatsimTestUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runner key {@code paxStopTimes} (spec 2026-11-17 section 4.4): legacy = native 60 s per stop,
 * harmann = boarding 28 s / alighting 18 s, run in parallel. The run tests drive one passenger
 * through a real QSim and read the performed DRT stop durations off the events, so they check the
 * binding the mobsim actually used, not only what a factory returns.
 */
@DisplayName("paxStopTimes: PaxStopTimesModule and its wiring")
class PaxStopTimesModuleTest {

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    // ---- key ---------------------------------------------------------------------------

    @Test
    @DisplayName("key: legacy/harmann, case-insensitive, canonical lower case; garbage names the allowed values")
    void keyParsing() {
        assertThat(PaxStopTimes.fromKey("legacy")).isEqualTo(PaxStopTimes.LEGACY);
        assertThat(PaxStopTimes.fromKey(" Harmann ")).isEqualTo(PaxStopTimes.HARMANN);
        assertThat(PaxStopTimes.HARMANN.key()).isEqualTo("harmann");
        assertThatThrownBy(() -> PaxStopTimes.fromKey("fast"))
                .hasMessageContaining("paxStopTimes").hasMessageContaining("legacy, harmann");
        assertThat(PaxStopTimes.BOARDING_S).isEqualTo(28.0);
        assertThat(PaxStopTimes.ALIGHTING_S).isEqualTo(18.0);
    }

    // ---- the calculator the module binds ------------------------------------------------

    @Test
    @DisplayName("harmann calculator: pickup only 28 s, dropoff only 18 s, both at one stop 28 s")
    void harmannCalculator() {
        StopTimeCalculator calc = PaxStopTimesModule.stopTimeCalculator();
        org.matsim.contrib.drt.passenger.DrtRequest a = request("a");
        org.matsim.contrib.drt.passenger.DrtRequest b = request("b");
        assertThat(calc.initEndTimeForPickup(null, 100.0, a)).isEqualTo(128.0);
        assertThat(calc.initEndTimeForDropoff(null, 100.0, a)).isEqualTo(118.0);
        var stop = new org.matsim.contrib.drt.schedule.DefaultDrtStopTask(100.0, 128.0, null);
        assertThat(calc.updateEndTimeForDropoff(null, stop, 100.0, b)).as("pickup + dropoff").isEqualTo(128.0);
        var dropStop = new org.matsim.contrib.drt.schedule.DefaultDrtStopTask(100.0, 118.0, null);
        assertThat(calc.updateEndTimeForPickup(null, dropStop, 100.0, b)).as("dropoff + pickup").isEqualTo(128.0);
    }

    private static org.matsim.contrib.drt.passenger.DrtRequest request(String id) {
        return org.matsim.contrib.drt.passenger.DrtRequest.newBuilder()
                .id(Id.create(id, org.matsim.contrib.dvrp.optimizer.Request.class))
                .passengerIds(List.of(Id.createPersonId("p_" + id))).mode("drt").build();
    }

    // ---- DrtConfigComposer ---------------------------------------------------------------

    @Test
    @DisplayName("applyPaxStopTimes: harmann sets the configured stop duration to 28 s, legacy leaves 60 s untouched")
    void applyPaxStopTimes() {
        Config legacy = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(legacy, "a.shp", "f.xml", 1);
        DrtConfigComposer.applyPaxStopTimes(legacy, PaxStopTimes.LEGACY);
        assertThat(drt(legacy).getStopDuration()).isEqualTo(60.0);

        Config harmann = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(harmann, "a.shp", "f.xml", 1);
        DrtConfigComposer.applyPaxStopTimes(harmann, PaxStopTimes.HARMANN);
        assertThat(drt(harmann).getStopDuration()).isEqualTo(28.0);

        // legacy never touches a config, even one without DRT (as build(cfg) tests hand it)
        DrtConfigComposer.applyPaxStopTimes(ConfigUtils.createConfig(), PaxStopTimes.LEGACY);
    }

    @Test
    @DisplayName("installPaxStopTimes: legacy adds no module (byte-identical), harmann adds PaxStopTimesModule")
    void installPaxStopTimes() {
        List<AbstractModule> legacy = new ArrayList<>();
        assertThat(DrtConfigComposer.installPaxStopTimes(legacy::add, PaxStopTimes.LEGACY)).isFalse();
        assertThat(legacy).isEmpty();
        List<AbstractModule> harmann = new ArrayList<>();
        assertThat(DrtConfigComposer.installPaxStopTimes(harmann::add, PaxStopTimes.HARMANN)).isTrue();
        assertThat(harmann).singleElement().isInstanceOf(PaxStopTimesModule.class);
    }

    private static DrtConfigGroup drt(Config config) {
        return MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
    }

    // ---- real runs: performed stop durations ----------------------------------------------

    @Test
    @DisplayName("baseline harmann: the passenger's pickup stop lasts 28 s, its dropoff stop 18 s")
    void baselineHarmannRun() throws Exception {
        Run run = run(false, PaxStopTimes.HARMANN);
        assertThat(run.calculator()).isExactlyInstanceOf(ParallelStopTimeCalculator.class);
        assertThat(run.pickupStopS()).isEqualTo(28.0);
        assertThat(run.dropoffStopS()).isEqualTo(18.0);
    }

    @Test
    @DisplayName("baseline legacy: native 60 s stops, DefaultStopTimeCalculator (state before the key)")
    void baselineLegacyRun() throws Exception {
        Run run = run(false, PaxStopTimes.LEGACY);
        assertThat(run.calculator()).isExactlyInstanceOf(DefaultStopTimeCalculator.class);
        assertThat(run.pickupStopS()).isEqualTo(60.0);
        assertThat(run.dropoffStopS()).isEqualTo(60.0);
    }

    @Test
    @DisplayName("1c harmann: a passenger stop gets 28/18 s - the 60 s floor is for parcel stops only")
    void sharedUseHarmannRun() throws Exception {
        Run run = run(true, PaxStopTimes.HARMANN);
        assertThat(run.calculator()).isExactlyInstanceOf(ParcelFloorStopTimeCalculator.class);
        assertThat(run.pickupStopS()).isEqualTo(28.0);
        assertThat(run.dropoffStopS()).isEqualTo(18.0);
    }

    @Test
    @DisplayName("1c legacy: every stop floored at 60 s (state before the key)")
    void sharedUseLegacyRun() throws Exception {
        Run run = run(true, PaxStopTimes.LEGACY);
        assertThat(run.calculator()).isExactlyInstanceOf(
                org.matsim.contrib.drt.stops.MinimumStopDurationAdapter.class);
        assertThat(run.pickupStopS()).isEqualTo(60.0);
        assertThat(run.dropoffStopS()).isEqualTo(60.0);
    }

    private record Run(StopTimeCalculator calculator, double pickupStopS, double dropoffStopS) {
    }

    /**
     * One passenger, one DRT trip, one iteration, wired as the runner wires the arm: Baseline via
     * {@code DrtConfigComposer.installPaxStopTimes}, 1c via {@code SharedUseModule(..., variant)}.
     */
    private Run run(boolean sharedUse, PaxStopTimes variant) throws Exception {
        Path dir = Path.of(utils.getOutputDirectory());
        Network net = grid();
        Path serviceAreaShp = dir.resolve("service_area.shp");
        DrtE2eFixtures.writeSquareShapefile(serviceAreaShp, 2000);
        PrepareNetwork.prepareDrtNetwork(net, serviceAreaShp.toString());
        Path netFile = dir.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());
        Path fleet = dir.resolve("fleet.xml.gz");
        DrtFleetGenerator.write(net, 1, SharedUse.SEATS, 0.0, 86400.0, fleet);

        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.network().setInputFile(netFile.toString());
        config.controller().setOutputDirectory(dir.resolve("matsim").toString());
        config.controller().setLastIteration(0);
        config.controller().setOverwriteFileSetting(
                OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        for (String act : List.of("home", "work")) {
            ScoringConfigGroup.ActivityParams p = new ScoringConfigGroup.ActivityParams(act);
            p.setTypicalDuration(8 * 3600);
            config.scoring().addActivityParams(p);
        }
        DrtConfigComposer.composeConfig(config, "UNUSED_for_door2door.shp", fleet.toString(), 1);
        DrtConfigGroup drtCfg = drt(config);
        drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
        drtCfg.setDrtServiceAreaShapeFile(null);
        DrtConfigComposer.applyPaxStopTimes(config, variant);
        if (sharedUse) {
            DrtConfigComposer.composeSharedUse(config);
        }

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories()
                .setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        addPassenger(scenario);

        StopRecorder stops = new StopRecorder();
        Controler controler = new Controler(scenario);
        DrtConfigComposer.installModules(controler);
        if (sharedUse) {
            controler.addOverridingModule(new SharedUseModule(drtCfg, 600.0, variant));
        } else {
            DrtConfigComposer.installPaxStopTimes(controler, variant);
        }
        controler.addOverridingModule(new AbstractModule() {
            @Override
            public void install() {
                addEventHandlerBinding().toInstance(stops);
            }
        });
        controler.run();

        StopTimeCalculator calc = controler.getInjector().getInstance(
                Key.get(StopTimeCalculator.class, DvrpModes.mode(TransportMode.drt)));
        return new Run(calc, stops.durationOfStopWith(stops.pickupTime),
                stops.durationOfStopWith(stops.dropoffTime));
    }

    /** STOP task durations of the one vehicle, plus when the passenger boarded and alighted. */
    private static final class StopRecorder implements TaskStartedEventHandler, TaskEndedEventHandler,
            PassengerPickedUpEventHandler, PassengerDroppedOffEventHandler {
        private final Map<Integer, Double> stopStart = new HashMap<>();
        private final Map<Integer, double[]> stops = new HashMap<>();
        private double pickupTime = Double.NaN;
        private double dropoffTime = Double.NaN;

        @Override
        public void handleEvent(TaskStartedEvent e) {
            if (e.getTaskType().name().equals("STOP")) {
                stopStart.put(e.getTaskIndex(), e.getTime());
            }
        }

        @Override
        public void handleEvent(TaskEndedEvent e) {
            if (e.getTaskType().name().equals("STOP")) {
                stops.put(e.getTaskIndex(), new double[]{stopStart.get(e.getTaskIndex()), e.getTime()});
            }
        }

        @Override
        public void handleEvent(PassengerPickedUpEvent e) {
            pickupTime = e.getTime();
        }

        @Override
        public void handleEvent(PassengerDroppedOffEvent e) {
            dropoffTime = e.getTime();
        }

        @Override
        public void reset(int iteration) {
            stopStart.clear();
            stops.clear();
            pickupTime = Double.NaN;
            dropoffTime = Double.NaN;
        }

        /** Duration of the (only) STOP task that was running at {@code t}. */
        double durationOfStopWith(double t) {
            assertThat(t).as("the passenger event happened").isNotNaN();
            List<double[]> hits = stops.values().stream().filter(s -> s[0] <= t && t <= s[1]).toList();
            assertThat(hits).as("exactly one stop around t=%s (stops %s)", t, stops.keySet()).hasSize(1);
            return hits.get(0)[1] - hits.get(0)[0];
        }
    }

    private static void addPassenger(Scenario scenario) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId("pax_1"));
        Plan plan = pf.createPlan();
        Activity home = pf.createActivityFromLinkId("home", Id.createLinkId("l1"));
        home.setEndTime(8 * 3600.0);
        plan.addActivity(home);
        plan.addLeg(pf.createLeg(TransportMode.drt));
        plan.addActivity(pf.createActivityFromLinkId("work", Id.createLinkId("l3")));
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
