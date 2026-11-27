package org.matsim.contrib.drt.optimizer.insertion.extensive;

import com.google.inject.Key;
import hagrid.lausitz.drt.DrtConfigComposer;
import hagrid.lausitz.modular.ModularDispatchModule;
import hagrid.lausitz.modular.ModularPlanStats;
import hagrid.lausitz.shareduse.DeliveryChannelResolver;
import hagrid.lausitz.shareduse.SharedUse;
import hagrid.lausitz.shareduse.SharedUseModule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.IdMap;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.events.Event;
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
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleSpecification;
import org.matsim.contrib.dvrp.fleet.FleetWriter;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.events.handler.BasicEventHandler;
import org.matsim.core.mobsim.framework.events.MobsimInitializedEvent;
import org.matsim.core.mobsim.framework.listeners.MobsimInitializedListener;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.scenario.ScenarioUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The sparse-reset detour path search in the QSim (user decision 2026-11-27), per arm: with the module the modal
 * {@link MultiInsertionDetourPathCalculator} is the sparse one, without it the native one, and both runs write the
 * same events - every request, schedule, pickup, drop-off, vehicle movement. HAGRID test in MATSim's package
 * (the calculator type is package-private).
 */
@DisplayName("sparse-reset detour path search: bound in every arm, same events as the native search")
class SparseDetourPathSearchEndToEndTest {

    enum Arm { BASELINE, SHARED_USE, MODULAR }

    @ParameterizedTest
    @EnumSource(Arm.class)
    @DisplayName("same events with and without the module; the QSim holds the calculator the switch asks for")
    void sameEventsAsNative(Arm arm) throws Exception {
        Run sparse = run(arm, false);
        Run nativeRun = run(arm, true);

        assertThat(SparseDetourPathSearchQSimModule.isSparse(sparse.calculator)).as("module installed").isTrue();
        assertThat(SparseDetourPathSearchQSimModule.isSparse(nativeRun.calculator)).as("native switch").isFalse();
        assertThat(nativeRun.calculator).isInstanceOf(MultiInsertionDetourPathCalculator.class);
        // controls: the scenario pools and inserts, or equal events would prove little
        long pickups = sparse.events.stream().filter(e -> e.contains("type=\"passenger picked up\"")).count();
        long scheduled = sparse.events.stream().filter(e -> e.contains("PassengerRequest scheduled")).count();
        assertThat(pickups).as("requests served").isGreaterThan(30);
        assertThat(scheduled).isGreaterThanOrEqualTo(pickups);
        assertThat(sparse.events).hasSameSizeAs(nativeRun.events);
        for (int i = 0; i < sparse.events.size(); i++) {
            assertThat(sparse.events.get(i)).as("event %d", i).isEqualTo(nativeRun.events.get(i));
        }
    }

    @Test
    @DisplayName("distinctByIdIndex: the links and the order of the native IdMap.putIfAbsent + values()")
    void detourLinksAsTheNativeIdMap() {
        Network net = grid();
        List<Link> all = new ArrayList<>(net.getLinks().values());
        Random rnd = new Random(5L);
        for (int round = 0; round < 200; round++) {
            List<Link> picked = new ArrayList<>();
            int n = rnd.nextInt(25);
            for (int k = 0; k < n; k++) {
                picked.add(all.get(rnd.nextInt(all.size())));   // with repeats
            }
            IdMap<Link, Link> nativeMap = new IdMap<>(Link.class);
            picked.forEach(link -> nativeMap.putIfAbsent(link.getId(), link));
            assertThat(SparseDetourPathCalculator.distinctByIdIndex(picked.stream()))
                    .as("round %d", round).containsExactlyElementsOf(nativeMap.values());
        }
    }

    private record Run(List<String> events, Object calculator) {
    }

    private static final class EventLog implements BasicEventHandler {
        final List<String> events = new ArrayList<>();

        @Override
        public synchronized void handleEvent(Event event) {
            events.add(event.toString());
        }

        @Override
        public void reset(int iteration) {
            events.clear();
        }
    }

    private static final class CalculatorProbe implements MobsimInitializedListener {
        Object calculator;

        @Override
        public void notifyMobsimInitialized(MobsimInitializedEvent e) {
            calculator = ((org.matsim.core.mobsim.qsim.QSim) e.getQueueSimulation()).getChildInjector().getInstance(
                    Key.get(MultiInsertionDetourPathCalculator.class, DvrpModes.mode(TransportMode.drt)));
        }
    }

    private static Run run(Arm arm, boolean nativeSearch) throws Exception {
        Path dir = Files.createDirectories(Path.of("test", "output", "hagrid", "lausitz", "drt",
                "SparseDetourPathSearchEndToEndTest", arm + (nativeSearch ? "_native" : "_sparse")));
        Network net = grid();
        Path netFile = dir.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());
        Path fleet = dir.resolve("fleet.xml.gz");
        writeFleet(fleet);

        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.global().setNumberOfThreads(1);
        config.qsim().setNumberOfThreads(1);
        config.eventsManager().setNumberOfThreads(1);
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
        DrtConfigComposer.composeConfig(config, "UNUSED_for_door2door.shp", fleet.toString(), 4);
        DrtConfigGroup drtCfg = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
        drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
        drtCfg.setDrtServiceAreaShapeFile(null);
        if (arm == Arm.SHARED_USE) {
            DrtConfigComposer.composeSharedUse(config);
        }

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories()
                .setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        List<Link> links = new ArrayList<>(scenario.getNetwork().getLinks().values());
        links.sort(java.util.Comparator.comparing(l -> l.getId().toString()));
        Random rnd = new Random(20261127L);
        for (int i = 0; i < 70; i++) {
            Link from = links.get(rnd.nextInt(links.size()));
            Link to = links.get(rnd.nextInt(links.size()));
            if (from == to) {
                continue;
            }
            addPassenger(scenario, "pax_" + i, 8 * 3600 + rnd.nextInt(2700), from.getId().toString(),
                    to.getId().toString());
        }
        if (arm == Arm.SHARED_USE) {
            for (int i = 0; i < 12; i++) {
                Link to = links.get(rnd.nextInt(links.size()));
                if (!to.getId().toString().equals("g_l0")) {
                    addParcel(scenario, SharedUse.PARCEL_PERSON_PREFIX + "d_" + i, 8 * 3600 + rnd.nextInt(1800), "g_l0",
                            to.getId().toString());
                }
            }
        }

        EventLog log = new EventLog();
        CalculatorProbe probe = new CalculatorProbe();
        Controler controler = new Controler(scenario);
        DrtConfigComposer.installModules(controler);
        String before = System.getProperty(DrtConfigComposer.NATIVE_PATH_SEARCH_PROPERTY);
        try {
            if (nativeSearch) {
                System.setProperty(DrtConfigComposer.NATIVE_PATH_SEARCH_PROPERTY, "true");
            } else {
                System.clearProperty(DrtConfigComposer.NATIVE_PATH_SEARCH_PROPERTY);
            }
            int added = DrtConfigComposer.installSparsePathSearch(config, controler::addOverridingModule);
            assertThat(added).isEqualTo(nativeSearch ? 0 : 1);
        } finally {
            if (before == null) {
                System.clearProperty(DrtConfigComposer.NATIVE_PATH_SEARCH_PROPERTY);
            } else {
                System.setProperty(DrtConfigComposer.NATIVE_PATH_SEARCH_PROPERTY, before);
            }
        }
        if (arm == Arm.SHARED_USE) {
            controler.addOverridingModule(new SharedUseModule(drtCfg, 900.0));
        } else if (arm == Arm.MODULAR) {
            // no tours, never dispatches: the 1d optimizer, entry factory and timing updater are in effect
            controler.addOverridingModule(new ModularDispatchModule(drtCfg, List.of(), 1.0,
                    new ModularPlanStats(0, 0, 0, 0, Map.of(), Map.of())));
        }
        controler.addOverridingModule(new AbstractModule() {
            @Override
            public void install() {
                addEventHandlerBinding().toInstance(log);
                addMobsimListenerBinding().toInstance(probe);
            }
        });
        controler.run();
        return new Run(List.copyOf(log.events), probe.calculator);
    }

    private static void writeFleet(Path out) {
        List<DvrpVehicleSpecification> vehicles = new ArrayList<>();
        String[] starts = {"g_l0", "g_l40", "g_l80", "g_l110"};
        for (int i = 0; i < starts.length; i++) {
            vehicles.add(ImmutableDvrpVehicleSpecification.newBuilder()
                    .id(Id.create("drt_" + i, DvrpVehicle.class))
                    .startLinkId(Id.createLinkId(starts[i]))
                    .capacity(SharedUse.SEATS)
                    .serviceBeginTime(0.0)
                    .serviceEndTime(86400.0)
                    .build());
        }
        new FleetWriter(vehicles.stream(), new IntegerLoadType("passengers")).write(out.toString());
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

    /** 6 x 6 grid, 500 m, both ways (links g_l0..g_l119), car and drt, 10 m/s. */
    private static Network grid() {
        Network net = NetworkUtils.createNetwork();
        NetworkFactory f = net.getFactory();
        Node[][] n = new Node[6][6];
        for (int x = 0; x < 6; x++) {
            for (int y = 0; y < 6; y++) {
                n[x][y] = f.createNode(Id.createNodeId("g_" + x + "_" + y), new Coord(x * 500.0, y * 500.0));
                net.addNode(n[x][y]);
            }
        }
        int linkNo = 0;
        for (int x = 0; x < 6; x++) {
            for (int y = 0; y < 6; y++) {
                if (x < 5) {
                    linkNo = both(net, f, linkNo, n[x][y], n[x + 1][y]);
                }
                if (y < 5) {
                    linkNo = both(net, f, linkNo, n[x][y], n[x][y + 1]);
                }
            }
        }
        return net;
    }

    private static int both(Network net, NetworkFactory f, int linkNo, Node a, Node b) {
        for (Node[] pair : new Node[][]{{a, b}, {b, a}}) {
            Link l = f.createLink(Id.createLinkId("g_l" + linkNo++), pair[0], pair[1]);
            l.setLength(500);
            l.setFreespeed(10);
            l.setCapacity(3600);
            l.setAllowedModes(java.util.Set.of(TransportMode.car, TransportMode.drt));
            net.addLink(l);
        }
        return linkNo;
    }
}
