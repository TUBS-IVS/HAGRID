package hagrid.lausitz.drt.stops;

import hagrid.lausitz.drt.DrtConfigComposer;
import hagrid.lausitz.drt.DrtE2eFixtures;
import hagrid.lausitz.drt.DrtFleetGenerator;
import hagrid.lausitz.drt.ServiceWindow;
import hagrid.lausitz.shareduse.DeliveryChannelResolver;
import hagrid.lausitz.shareduse.SharedUse;
import hagrid.lausitz.shareduse.SharedUseModule;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Mini production scenario for the B7 routing tests: {@code serviceAreaBased} DRT over a real
 * service-area shapefile (as composed for every Lausitz run) plus the {@code drtStops} switch.
 *
 * <p>Network: a 5 x 5 grid (200 m, nodes 100..900, {@link StopFixtures#grid}) plus a 3-km street
 * without a cross street from {@code g4_2 (900,500)} east to {@code far (3900,500)}: its middle is
 * a coverage gap, about 1,500 m from the nearest stop node (the audit's 41 parcels &gt; 1,000 m).
 */
final class VirtualStopsScenario {

    // ids as methods, not constants: MatsimTestUtils resets the Id caches before every test, and a
    // static Id would then collide with a fresh one of the same index
    static Id<Link> longLink() {
        return Id.createLinkId("long");
    }
    static Id<Link> longBack() {
        return Id.createLinkId("long_r");
    }
    static Id<Node> mid() {
        return Id.createNodeId("mid");
    }

    /** What a test set up, after {@code controler.run()} (iteration 0 only). */
    record Run(Controler controler, Scenario scenario, Path dir, List<TransitStopFacility> stops) {
    }

    /**
     * Switch and arm settings of one run. {@code switchCalls = false} skips both halves of the
     * {@code drtStops} switch altogether: the code path before the key, for the off-state comparison.
     */
    record Setup(DrtStops drtStops, double paxRadius, boolean sharedUse, ServiceWindow window,
                 boolean windowBeforeStops, boolean switchCalls, double detourAlpha, double detourAbsS) {
        static Setup virtual(double paxRadius) {
            return new Setup(DrtStops.VIRTUAL, paxRadius, false, ServiceWindow.OFF, false, true, 0.0, 0.0);
        }

        static Setup door() {
            return new Setup(DrtStops.DOOR, DrtStops.PAX_MAX_WALK_UNSET, false, ServiceWindow.OFF, false, true, 0.0, 0.0);
        }

        /** Before the key: neither applyDrtStops nor installDrtStops is called. */
        static Setup beforeTheKey() {
            return new Setup(DrtStops.DOOR, DrtStops.PAX_MAX_WALK_UNSET, false, ServiceWindow.OFF, false, false, 0.0, 0.0);
        }

        Setup withSharedUse() {
            return new Setup(drtStops, paxRadius, true, window, windowBeforeStops, switchCalls, detourAlpha, detourAbsS);
        }

        Setup withWindow(ServiceWindow w, boolean before) {
            return new Setup(drtStops, paxRadius, sharedUse, w, before, switchCalls, detourAlpha, detourAbsS);
        }

        /** The B5 detour keys ({@code drtMaxDetourAlpha} / {@code drtMaxAbsoluteDetourS}), in production order. */
        Setup withDetour(double alpha, double absS) {
            return new Setup(drtStops, paxRadius, sharedUse, window, windowBeforeStops, switchCalls, alpha, absS);
        }
    }

    private VirtualStopsScenario() {
    }

    static Network network() {
        Network net = StopFixtures.grid(5, 200.0);
        // a plain street node (2 neighbours) between g1_1 and g2_1: a stop under door (every link end
        // in the area), none under virtual (not an intersection, covered from both ends)
        net.removeLink(StopFixtures.gridLink(1, 1, 2, 1));
        net.removeLink(StopFixtures.gridLink(2, 1, 1, 1));
        Node mid = net.getFactory().createNode(mid(), new Coord(400, 300));
        net.addNode(mid);
        StopFixtures.both(net, StopFixtures.nodeId(1, 1), mid());
        StopFixtures.both(net, mid(), StopFixtures.nodeId(2, 1));
        Node east = net.getNodes().get(StopFixtures.nodeId(4, 2));
        Node far = net.getFactory().createNode(Id.createNodeId("far"), new Coord(3900, 500));
        net.addNode(far);
        StopFixtures.addLink(net, longLink().toString(), east, far);
        StopFixtures.addLink(net, longBack().toString(), far, east);
        return net;
    }

    /**
     * Builds and runs iteration 0. {@code population} adds the persons; {@code extra} adds overriding
     * modules after the switch modules (spies).
     */
    static Run run(Path dir, Setup s, Consumer<Scenario> population, AbstractModule extra) throws Exception {
        Network net = network();
        Path shp = dir.resolve("service_area.shp");
        DrtE2eFixtures.writeSquareShapefile(shp, 5000);
        Path netFile = dir.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());
        Path fleet = dir.resolve("fleet.xml.gz");
        DrtFleetGenerator.write(net, 3, SharedUse.SEATS, 0.0, 86400.0, fleet);
        Path stopFile = dir.resolve("drt-stops.xml");
        List<TransitStopFacility> stops = new ArrayList<>();
        if (s.drtStops() == DrtStops.VIRTUAL) {
            stops.addAll(VirtualStopGenerator.generate(net, StopFixtures.square(5000), null, DrtStops.MAX_SPACING_M));
            VirtualStopGenerator.write(stops, stopFile);
        }

        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.network().setInputFile(netFile.toString());
        config.controller().setOutputDirectory(dir.resolve("matsim").toString());
        config.controller().setLastIteration(0);
        config.controller().setOverwriteFileSetting(OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        config.qsim().setEndTime(30 * 3600.0);
        ReplanningConfigGroup.StrategySettings select = new ReplanningConfigGroup.StrategySettings();
        select.setStrategyName("ChangeExpBeta");
        select.setWeight(1.0);
        config.replanning().addStrategySettings(select);
        // parcel activity types too, for the runs without composeSharedUse (which adds them itself)
        for (String act : s.sharedUse() ? List.of("home", "work")
                : List.of("home", "work", SharedUse.ACT_DEPOT, SharedUse.ACT_DELIVERY)) {
            ScoringConfigGroup.ActivityParams p = new ScoringConfigGroup.ActivityParams(act);
            p.setScoringThisActivityAtAll(false);
            config.scoring().addActivityParams(p);
        }
        // production composition: serviceAreaBased over the shapefile, then the switch's config half
        DrtConfigComposer.composeConfig(config, shp.toString(), fleet.toString(), 1);
        if (s.switchCalls()) {
            DrtConfigComposer.applyDrtStops(config, s.drtStops(), stopFile.toString(), s.paxRadius());
        }
        // B5 config half after the stops (DrtScenarioBuilder order: the passenger set copies the default set)
        DrtConfigComposer.applyPassengerDetourLimit(config, s.detourAlpha(), s.detourAbsS());
        if (s.sharedUse()) {
            DrtConfigComposer.composeSharedUse(config);
        }

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories().setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        population.accept(scenario);

        Controler controler = new Controler(scenario);
        DrtConfigComposer.installModules(controler);
        // B5 binding half first, as installPassengerSwitchModules does (no-op with both keys 0)
        DrtConfigComposer.installPassengerDetourLimit(config, controler::addOverridingModule, s.detourAlpha(),
                s.detourAbsS());
        if (s.window().isOn() && s.windowBeforeStops()) {
            DrtConfigComposer.installServiceWindow(config, controler::addOverridingModule, s.window());
        }
        if (s.switchCalls()) {
            DrtConfigComposer.installDrtStops(config, controler::addOverridingModule, s.drtStops());
        }
        if (s.window().isOn() && !s.windowBeforeStops()) {
            DrtConfigComposer.installServiceWindow(config, controler::addOverridingModule, s.window());
        }
        if (s.sharedUse()) {
            DrtConfigGroup drtCfg = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
            controler.addOverridingModule(new SharedUseModule(drtCfg, 7200.0));
        }
        if (extra != null) {
            controler.addOverridingModule(extra);
        }
        controler.run();
        return new Run(controler, scenario, dir, stops);
    }

    static void addPassenger(Scenario scenario, String id, Coord home, Coord work, double dep) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(id));
        Plan plan = pf.createPlan();
        Activity h = pf.createActivityFromCoord("home", home);
        h.setEndTime(dep);
        plan.addActivity(h);
        plan.addLeg(pf.createLeg(TransportMode.drt));
        plan.addActivity(pf.createActivityFromCoord("work", work));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }

    /** A parcel agent as {@code ParcelAgentGenerator} writes it: links from the generator, coords of the addresses. */
    static void addParcel(Scenario scenario, String id, Id<Link> depotLink, Coord depotCoord, Id<Link> doorLink,
                          Coord doorCoord, double dep) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(id));
        PopulationUtils.putSubpopulation(p, SharedUse.PARCEL_SUBPOPULATION);
        p.getAttributes().putAttribute(SharedUse.LOAD_ATTRIBUTE, 2);
        p.getAttributes().putAttribute(SharedUse.DWELL_ATTRIBUTE, SharedUse.segmentDwellSeconds(2));
        p.getAttributes().putAttribute(SharedUse.WINDOW_END_ATTRIBUTE, SharedUse.WINDOW_END_S);
        p.getAttributes().putAttribute(SharedUse.CHANNEL_ATTRIBUTE, DeliveryChannelResolver.Channel.DOOR.name());
        Plan plan = pf.createPlan();
        Activity depot = pf.createActivityFromLinkId(SharedUse.ACT_DEPOT, depotLink);
        depot.setCoord(depotCoord);
        depot.setEndTime(dep);
        plan.addActivity(depot);
        plan.addLeg(pf.createLeg(TransportMode.drt));
        Activity door = pf.createActivityFromLinkId(SharedUse.ACT_DELIVERY, doorLink);
        door.setCoord(doorCoord);
        plan.addActivity(door);
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }
}
