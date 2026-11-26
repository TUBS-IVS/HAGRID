package hagrid.lausitz.shareduse;

import hagrid.lausitz.drt.DrtConfigComposer;
import hagrid.lausitz.drt.DrtFleetGenerator;
import hagrid.lausitz.drt.PaxStopTimes;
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
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEventHandler;
import org.matsim.contrib.dvrp.vrpagent.TaskEndedEvent;
import org.matsim.contrib.dvrp.vrpagent.TaskEndedEventHandler;
import org.matsim.contrib.dvrp.vrpagent.TaskStartedEvent;
import org.matsim.contrib.dvrp.vrpagent.TaskStartedEventHandler;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec 2026-11-17 section 4.13 SU-03 through the whole 1c wiring: two parcel segments (8 and 12
 * parcels) leave the same depot link at the same time on a one-vehicle fleet, so MATSim's scheduler
 * merges the second pickup into the first one's stop. The depot stop then lasts 8 x 30 + 12 x 30 =
 * 600 s under {@code depotLoading=additive} and max(240, 360) = 360 s under {@code parallel} - read off
 * the QSim's own task events, i.e. after evaluation, commit ({@code DefaultRequestInsertionScheduler})
 * and every timing update the mobsim made.
 */
@DisplayName("depotLoading through SharedUseModule in a mini-QSim")
class DepotLoadingQSimTest {

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    @Test
    @DisplayName("additive: the shared depot stop lasts 600 s; parallel: 360 s")
    void depotStopDuration() throws Exception {
        assertThat(depotStopDurations(ChiGateForm.LEGS, DepotLoading.PARALLEL, "par")).containsExactly(360.0);
        assertThat(lastStats).as("legs: no divergence column").matches(s -> !s.tracksFormDivergence());
        // v2 combination: the marginal gate runs in the QSim on the modal stop-time calculator
        assertThat(depotStopDurations(ChiGateForm.MARGINAL, DepotLoading.ADDITIVE, "add")).containsExactly(600.0);
        assertThat(lastStats.tracksFormDivergence()).as("marginal binds the divergence-tracking stats").isTrue();
        assertThat(lastStats.recordedEvaluations()).as("the marginal gate evaluated parcels").isPositive();
    }

    /** The controller-scope ChiGateStats of the last run. */
    private ChiGateStats lastStats;

    /** Durations of the depot stops at which parcels were picked up. */
    private List<Double> depotStopDurations(ChiGateForm form, DepotLoading loading, String sub) throws Exception {
        Path dir = Path.of(utils.getOutputDirectory()).resolve(sub);
        Network net = grid();
        Path netFile = dir.resolve("drt_network.xml.gz");
        java.nio.file.Files.createDirectories(dir);
        Path serviceAreaShp = dir.resolve("service_area.shp");
        hagrid.lausitz.drt.DrtE2eFixtures.writeSquareShapefile(serviceAreaShp, 2000);
        PrepareNetwork.prepareDrtNetwork(net, serviceAreaShp.toString());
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
        config.qsim().setEndTime(30 * 3600.0);
        config.qsim().setSimEndtimeInterpretation(
                org.matsim.core.config.groups.QSimConfigGroup.EndtimeInterpretation.onlyUseEndtime);
        DrtConfigComposer.composeConfig(config, "UNUSED_for_door2door.shp", fleet.toString(), 12);
        DrtConfigGroup drtCfg = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
        drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
        drtCfg.setDrtServiceAreaShapeFile(null);
        DrtConfigComposer.composeSharedUse(config);

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories()
                .setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        addParcelPerson(scenario, "parcel_dep_8", 8);
        addParcelPerson(scenario, "parcel_dep_12", 12);

        Controler controler = new Controler(scenario);
        DrtConfigComposer.installModules(controler);
        controler.addOverridingModule(new SharedUseModule(drtCfg, 600.0, PaxStopTimes.LEGACY, form, loading));

        Map<String, Double> stopBegin = new HashMap<>();
        Map<String, Double> stopEnd = new HashMap<>();
        Map<String, Integer> pickups = new HashMap<>();
        Map<String, String> currentStop = new HashMap<>();
        controler.getEvents().addHandler((TaskStartedEventHandler) e -> {
            if (org.matsim.contrib.drt.schedule.DrtTaskBaseType.STOP.isBaseTypeOf(e.getTaskType())) {
                String key = e.getDvrpVehicleId() + "#" + e.getTaskIndex();
                stopBegin.put(key, e.getTime());
                currentStop.put(e.getDvrpVehicleId().toString(), key);
            }
        });
        controler.getEvents().addHandler((TaskEndedEventHandler) e -> {
            if (org.matsim.contrib.drt.schedule.DrtTaskBaseType.STOP.isBaseTypeOf(e.getTaskType())) {
                stopEnd.put(e.getDvrpVehicleId() + "#" + e.getTaskIndex(), e.getTime());
            }
        });
        controler.getEvents().addHandler((PassengerPickedUpEventHandler) e -> {
            if (SharedUse.isParcelPerson(e.getPersonId().toString())) {
                pickups.merge(currentStop.get(e.getVehicleId().toString()), 1, Integer::sum);
            }
        });

        controler.run();
        lastStats = controler.getInjector().getInstance(ChiGateStats.class);

        assertThat(pickups).as("precondition: both segments boarded at ONE stop").containsValue(2).hasSize(1);
        List<Double> durations = new ArrayList<>();
        pickups.keySet().forEach(k -> durations.add(stopEnd.get(k) - stopBegin.get(k)));
        return durations;
    }

    private static void addParcelPerson(Scenario scenario, String id, int parcels) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(id));
        PopulationUtils.putSubpopulation(p, SharedUse.PARCEL_SUBPOPULATION);
        p.getAttributes().putAttribute(SharedUse.LOAD_ATTRIBUTE, parcels);
        p.getAttributes().putAttribute(SharedUse.DWELL_ATTRIBUTE, SharedUse.segmentDwellSeconds(parcels));
        p.getAttributes().putAttribute(SharedUse.WINDOW_END_ATTRIBUTE, SharedUse.WINDOW_END_S);
        p.getAttributes().putAttribute(SharedUse.CHANNEL_ATTRIBUTE, DeliveryChannelResolver.Channel.DOOR.name());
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
