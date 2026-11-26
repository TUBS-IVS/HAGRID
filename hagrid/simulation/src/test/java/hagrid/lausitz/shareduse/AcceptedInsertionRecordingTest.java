package hagrid.lausitz.shareduse;

import hagrid.lausitz.drt.DrtConfigComposer;
import hagrid.lausitz.drt.DrtE2eFixtures;
import hagrid.lausitz.drt.DrtFleetGenerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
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
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DetourTimeInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DropoffDetourInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.PickupDetourInfo;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.load.IntegersLoadType;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEventHandler;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.run.prepare.PrepareNetwork;
import org.matsim.testcases.MatsimTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The record of an accepted parcel insertion ({@link AcceptedInsertionLog}), end to end.
 *
 * <p>One vehicle, one passenger, one parcel segment on a four-link ring. The passenger orders a
 * ride l1 -> l3; while the vehicle is on its way to them, a segment of three parcels is handed in
 * at l1 for a door on l2 - on the passenger's way. Taking it along costs the vehicle next to no
 * driving but the passenger the loading and the door time.
 *
 * <p>The recorded passenger delay is checked against a measurement the record has no part in:
 * the same run WITHOUT the segment, and how much later the passenger gets out with it.
 */
@DisplayName("accepted parcel insertions: recorded delay equals the delay driven")
class AcceptedInsertionRecordingTest {

    private static final Id<Person> PASSENGER = Id.createPersonId("person_1");
    private static final Id<Person> SEGMENT = Id.createPersonId(SharedUse.PARCEL_PERSON_PREFIX + "test_1_B2C");
    private static final int PARCELS = 3;

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    @Test
    @DisplayName("one row for the segment; its passenger delay is the one the passenger really has")
    void recordedDelayIsTheDelayDriven() throws Exception {
        Run with = run("with", true);
        Run without = run("without", false);

        assertThat(without.acceptedCsv).as("no parcel, no file").doesNotExist();
        assertThat(with.acceptedCsv).as("the wiring writes the file").exists();
        List<String> lines = Files.readAllLines(with.acceptedCsv);
        assertThat(lines.get(0)).isEqualTo(AcceptedInsertionLog.HEADER);
        assertThat(lines).as("one accepted insertion").hasSize(2);
        Map<String, String> row = row(lines);

        assertThat(row.get("segment")).isEqualTo(SEGMENT.toString());
        assertThat(row.get("parcels")).isEqualTo(String.valueOf(PARCELS));
        assertThat(Integer.parseInt(row.get("stops_ahead")))
                .as("the passenger's two stops lay ahead when the segment came in").isEqualTo(2);
        assertThat(Double.parseDouble(row.get("time_s"))).isBetween(8 * 3600.0, 8 * 3600.0 + 120.0);

        int aboard = Integer.parseInt(row.get("pax_aboard"));
        int scheduled = Integer.parseInt(row.get("pax_scheduled"));
        assertThat(aboard + scheduled).as("exactly the one passenger is affected").isEqualTo(1);
        assertThat(scheduled).as("the vehicle had not reached them yet").isEqualTo(1);
        double recorded = Double.parseDouble(row.get("pax_aboard_delay_s"))
                + Double.parseDouble(row.get("pax_scheduled_delay_s"));

        double driven = with.droppedOffAt.get(PASSENGER) - without.droppedOffAt.get(PASSENGER);
        assertThat(driven).as("positive control: the segment really delays the passenger"
                + " (door time of three parcels)").isGreaterThan(300.0);
        assertThat(recorded).as("recorded at the insertion against driven in the mobsim")
                .isCloseTo(driven, within(3.0));

        double extra = Double.parseDouble(row.get("vehicle_extra_s"));
        double detour = Double.parseDouble(row.get("vehicle_detour_s"));
        double busyShift = Double.parseDouble(row.get("vehicle_busy_until_shift_s"));
        assertThat(extra).as("the vehicle's extra time contains the segment's own stop times")
                .isGreaterThanOrEqualTo(SharedUse.segmentDwellSeconds(PARCELS));
        assertThat(detour).as("an accepted insertion passed the gate").isBetween(0.0, 600.0);
        // The passenger's dropoff is the vehicle's last stop, with and without the segment: the
        // vehicle is busy longer by exactly what the passenger arrives later.
        assertThat(busyShift).as("read from the schedule, so it is the time driven")
                .isCloseTo(driven, within(3.0));
        assertThat(extra).as("the search's estimate is not below what the scheduler wrote")
                .isGreaterThanOrEqualTo(busyShift);
        assertThat(row.get("segments_other")).isEqualTo("0");
    }

    @Test
    @DisplayName("gateSeconds is the value the gate decides on, without recording it")
    void gateSecondsIsTheGatedValue() {
        DvrpLoadType loadType = new IntegersLoadType("passengers", "parcels");
        ChiGateStats stats = new ChiGateStats();
        var gate = new ChiGateInsertionCostCalculator((req, ins, d) -> 1.0, 600.0, loadType, 60.0, stats);
        DrtRequest parcel = DrtRequest.newBuilder().id(Id.create("r1", Request.class))
                .passengerIds(List.of(SEGMENT)).mode("drt")
                .load(DvrpLoadType.fromArray(loadType, 0, PARCELS)).build();
        // pickup leg: 90 s own load + 40 s driving; dropoff leg: 360 s own door time + 25 s driving
        DetourTimeInfo info = new DetourTimeInfo(new PickupDetourInfo(0.0, 130.0),
                new DropoffDetourInfo(0.0, 385.0));

        assertThat(gate.gateSeconds(parcel, null, info)).isEqualTo(65.0);
        assertThat(gate.parcelCount(parcel)).isEqualTo(PARCELS);
        assertThat(stats.recordedEvaluations()).as("reading the value is no evaluation").isZero();
    }

    @Test
    @DisplayName("the log keeps the order of the insertions, is reset per iteration, writes no empty file")
    void logLifecycle(@TempDir Path dir) throws Exception {
        AcceptedInsertionLog log = new AcceptedInsertionLog();
        Path file = dir.resolve(AcceptedInsertionLog.FILE_NAME);
        log.write(file);
        assertThat(file).doesNotExist();

        var effect = new ScheduleSnapshot.Effect(1, 480.0, 2, 300.0, 120.0, 1, 60.0);
        log.record(new AcceptedInsertionLog.Row(30000.0, Id.createPersonId("parcel_b"),
                Id.create("drt_7", DvrpVehicle.class), 4, 3, 510.5, 30.25, 480.0, effect));
        log.record(new AcceptedInsertionLog.Row(30000.0, Id.createPersonId("parcel_a"),
                Id.create("drt_2", DvrpVehicle.class), 1, 0, 200.0, 0.0, 200.0,
                new ScheduleSnapshot.Effect(0, 0.0, 0, 0.0, 0.0, 0, 0.0)));
        log.write(file);

        assertThat(Files.readAllLines(file)).containsExactly(
                AcceptedInsertionLog.HEADER,
                "30000.0;parcel_b;drt_7;4;3;510.5;30.25;480.0;1;480.0;2;300.0;120.0;1;60.0",
                "30000.0;parcel_a;drt_2;1;0;200.0;0.0;200.0;0;0.0;0;0.0;0.0;0;0.0");

        log.reset();
        assertThat(log.rows()).isEmpty();
    }

    // --- run ---------------------------------------------------------------------------------

    private record Run(Path acceptedCsv, Map<Id<Person>, Double> droppedOffAt) {
    }

    private Run run(String name, boolean withSegment) throws Exception {
        Path dir = Path.of(utils.getOutputDirectory()).resolve(name);
        Files.createDirectories(dir);
        Network net = ring();
        Path serviceAreaShp = dir.resolve("service_area.shp");
        DrtE2eFixtures.writeSquareShapefile(serviceAreaShp, 2000);
        PrepareNetwork.prepareDrtNetwork(net, serviceAreaShp.toString());
        Path netFile = dir.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());

        Path fleet = dir.resolve("fleet.xml.gz");
        DrtFleetGenerator.write(net, 1, SharedUse.SEATS, 0.0, 86400.0, fleet);   // one vehicle: no choice

        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.network().setInputFile(netFile.toString());
        config.controller().setOutputDirectory(dir.resolve("matsim").toString());
        config.controller().setLastIteration(0);
        config.controller().setOverwriteFileSetting(
                OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        config.qsim().setEndTime(12 * 3600.0);
        config.qsim().setSimEndtimeInterpretation(
                org.matsim.core.config.groups.QSimConfigGroup.EndtimeInterpretation.onlyUseEndtime);

        DrtConfigComposer.composeConfig(config, "UNUSED_for_door2door.shp", fleet.toString(), 12);
        DrtConfigGroup drtCfg = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
        drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
        drtCfg.setDrtServiceAreaShapeFile(null);
        // the vehicle must stand where the fleet file puts it when the passenger calls
        drtCfg.getRebalancingParams().ifPresent(drtCfg::removeParameterSet);
        DrtConfigComposer.composeSharedUse(config);
        for (String type : List.of("home", "work")) {
            config.scoring().addActivityParams(
                    new ScoringConfigGroup.ActivityParams(type).setTypicalDuration(8 * 3600.0));
        }
        ReplanningConfigGroup.StrategySettings keep = new ReplanningConfigGroup.StrategySettings();
        keep.setStrategyName("ChangeExpBeta");
        keep.setWeight(1.0);
        config.replanning().addStrategySettings(keep);

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories()
                .setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        addPassenger(scenario);
        if (withSegment) {
            addSegment(scenario);
        }

        Map<Id<Person>, Double> droppedOffAt = new HashMap<>();
        Controler controler = new Controler(scenario);
        DrtConfigComposer.installModules(controler);
        controler.addOverridingModule(new SharedUseModule(drtCfg, 600.0));
        controler.addOverridingModule(new AbstractModule() {
            @Override
            public void install() {
                addEventHandlerBinding().toInstance((PassengerDroppedOffEventHandler)
                        (PassengerDroppedOffEvent e) -> droppedOffAt.put(e.getPersonId(), e.getTime()));
            }
        });
        controler.run();

        return new Run(Path.of(controler.getControlerIO().getOutputFilename(AcceptedInsertionLog.FILE_NAME)),
                droppedOffAt);
    }

    /** Calls a ride l1 -> l3 at 08:00:00. */
    private static void addPassenger(Scenario scenario) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(PASSENGER);
        Plan plan = pf.createPlan();
        var home = pf.createActivityFromLinkId("home", Id.createLinkId("l1"));
        home.setEndTime(8 * 3600.0);
        plan.addActivity(home);
        plan.addLeg(pf.createLeg("drt"));
        plan.addActivity(pf.createActivityFromLinkId("work", Id.createLinkId("l3")));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }

    /** Three parcels handed in at l1 at 08:00:20 for a door on l2 - on the passenger's way. */
    private static void addSegment(Scenario scenario) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(SEGMENT);
        PopulationUtils.putSubpopulation(p, SharedUse.PARCEL_SUBPOPULATION);
        p.getAttributes().putAttribute(SharedUse.LOAD_ATTRIBUTE, PARCELS);
        p.getAttributes().putAttribute(SharedUse.DWELL_ATTRIBUTE, SharedUse.segmentDwellSeconds(PARCELS));
        p.getAttributes().putAttribute(SharedUse.WINDOW_END_ATTRIBUTE, SharedUse.WINDOW_END_S);
        p.getAttributes().putAttribute(SharedUse.CHANNEL_ATTRIBUTE,
                DeliveryChannelResolver.Channel.DOOR.name());
        Plan plan = pf.createPlan();
        var depot = pf.createActivityFromLinkId(SharedUse.ACT_DEPOT, Id.createLinkId("l1"));
        depot.setEndTime(8 * 3600.0 + 20.0);
        plan.addActivity(depot);
        plan.addLeg(pf.createLeg("drt"));
        plan.addActivity(pf.createActivityFromLinkId(SharedUse.ACT_DELIVERY, Id.createLinkId("l2")));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }

    private static Map<String, String> row(List<String> lines) {
        String[] names = lines.get(0).split(";");
        String[] values = lines.get(1).split(";");
        Map<String, String> row = new HashMap<>();
        for (int i = 0; i < names.length; i++) {
            row.put(names[i], values[i]);
        }
        return row;
    }

    /** l0: n0->n1, l1: n1->n2, l2: n2->n3, l3: n3->n0, each 1 km, with reverse links. */
    private static Network ring() {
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
