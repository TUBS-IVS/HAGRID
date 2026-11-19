package hagrid.lausitz.drt;

import hagrid.lausitz.drt.fare.DrtFareSettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contrib.drt.optimizer.constraints.DrtRouteConstraints;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEventHandler;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEventHandler;
import org.matsim.contrib.dvrp.vrpagent.TaskEndedEvent;
import org.matsim.contrib.dvrp.vrpagent.TaskEndedEventHandler;
import org.matsim.contrib.dvrp.vrpagent.TaskStartedEvent;
import org.matsim.contrib.dvrp.vrpagent.TaskStartedEventHandler;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.replanning.PlanStrategy;
import com.google.inject.Key;
import com.google.inject.name.Names;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.testcases.MatsimTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static hagrid.lausitz.drt.ServiceWindowFixtures.id;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The DRT operating window in a real QSim (spec 2026-11-17 section 7.2, review focus 2 of Teilplan B),
 * wired as the runner wires it ({@code DrtConfigComposer.installModules} with the window, then
 * {@code DrtConfigComposer.installServiceWindow}); the window itself comes from the production
 * formula ({@link ReturnReserveCalculator#bounds}) on the mini network.
 *
 * <p>One vehicle at depot link {@code dep}; a far node B reached over {@code go} and left over
 * {@code ret}. The last passenger books at 22:59 from the depot link to B: accepted, driven past 23:00,
 * and the vehicle afterwards relocates to {@code dep} and stands there before the simulation ends.
 *
 * <p>Stop times are v2's ({@code paxStopTimes=harmann}, 28 s boarding / 18 s alighting). MATSim's
 * latest pickup is the END of boarding ({@code CostCalculationStrategy}: pickup departure vs
 * {@code latestStartTime}), so with the window's cap at 23:00 a 22:59 request is feasible only if
 * boarding ends by 23:00: with the native 60 s stop and the insertion one time step after the
 * request it ends 23:00:01 and the request is (correctly) rejected.
 */
@DisplayName("DRT window E2E: last pickup 23:00, ride past it, vehicle home to its own depot")
class DepotHomingEndToEndTest {

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    private static final double T_2259 = 22 * 3600 + 59 * 60;

    @Test
    @DisplayName("review focus 2: request 22:59, long ride, drop-off far from the depot -> served, vehicle home before the end")
    void lastPickupFarDropoffThenHome() throws Exception {
        Run run = run(12000, 20, 5, List.of(new Pax("late", T_2259, null)));
        Trip t = run.trip("late");
        assertThat(t.rejected).as("accepted").isNull();
        assertThat(t.latestPickup).as("latest pickup capped at the last pickup").isEqualTo(run.window.lastPickup());
        assertThat(t.pickup).isLessThanOrEqualTo(run.window.lastPickup());
        assertThat(t.dropoff).as("ride driven to the end past 23:00").isGreaterThan(run.window.lastPickup());
        assertVehicleHome(run, t.dropoff);
    }

    @Test
    @DisplayName("trip ends just after a rebalancing tick: waits for the next one, still home before its service end")
    void tripEndingJustAfterATick() throws Exception {
        // go 36820 m at 20 m/s (1842 s): boarding 82741-82769, drive 1 + 1842 s, alighting 18 s -> idle
        // about 84630, half a minute after the 23:30 tick
        Run run = run(36820, 20, 20, List.of(new Pax("late", T_2259, null)));
        Trip t = run.trip("late");
        assertThat(t.rejected).isNull();
        double stopEnd = run.dropoffStopEnd();
        assertThat(stopEnd).as("not idle at the 23:30 tick (busy until %s)", stopEnd)
                .isGreaterThan(84600.0).isLessThan(84600.0 + 120.0);
        RelocateTask home = run.lastRelocation();
        assertThat(home.start).as("relocation waits for the next tick").isEqualTo(86400.0);
        assertVehicleHome(run, t.dropoff);
    }

    @Test
    @DisplayName("stored route inside the window, actual departure 23:01 or 04:59: native rejection event, simulation goes on")
    void departureShiftedOutOfTheWindowIsRejected() throws Exception {
        Run run = run(12000, 20, 5, List.of(
                new Pax("late", T_2259, null),
                new Pax("shifted_late", 23 * 3600 + 60, 22 * 3600 + 50 * 60.0),
                new Pax("shifted_early", 4 * 3600 + 59 * 60, 5 * 3600 + 10 * 60.0)));
        assertThat(run.trip("shifted_late").rejected).contains(ServiceWindowRequestValidator.OUTSIDE_WINDOW_CAUSE);
        assertThat(run.trip("shifted_early").rejected).contains(ServiceWindowRequestValidator.OUTSIDE_WINDOW_CAUSE);
        assertThat(run.trip("late").rejected).as("the simulation went on and served the 22:59 request").isNull();
        assertThat(run.trip("late").dropoff).isGreaterThan(run.window.lastPickup());
        List<String> stats = Files.readAllLines(run.dir.resolve("matsim").resolve(ServiceWindowStats.FILE_NAME));
        assertThat(stats.get(0)).isEqualTo(ServiceWindowStats.HEADER);
        assertThat(stats.get(1)).as("iteration 0: two window rejections").isEqualTo("0;0;2;0;0.0");
        assertVehicleHome(run, run.trip("late").dropoff);
    }

    @Test
    @DisplayName("mode choice wiring: SubtourModeChoice, TimeAllocationMutator and ReRoute are wrapped; no window rejection after replanning")
    void modeChoiceStrategiesAreWrapped() throws Exception {
        Run run = run(12000, 20, 5, List.of(new Pax("late", T_2259, null)), config -> {
            config.controller().setLastIteration(2);
            for (String name : List.of("SubtourModeChoice", "TimeAllocationMutator", "ReRoute")) {
                ReplanningConfigGroup.StrategySettings ss = new ReplanningConfigGroup.StrategySettings();
                ss.setStrategyName(name);
                ss.setWeight(1.0);
                config.replanning().addStrategySettings(ss);
            }
            config.subtourModeChoice().setModes(new String[]{TransportMode.drt, TransportMode.walk});
            config.subtourModeChoice().setChainBasedModes(new String[0]);
            config.timeAllocationMutator().setMutationRange(3600.0);
            ScoringConfigGroup.ModeParams walk = new ScoringConfigGroup.ModeParams(TransportMode.walk);
            config.scoring().addModeParams(walk);
        });
        for (String name : List.of("SubtourModeChoice", "TimeAllocationMutator", "ReRoute")) {
            assertThat(run.controler.getInjector().getInstance(Key.get(PlanStrategy.class, Names.named(name))))
                    .as(name).isInstanceOf(ServiceWindowPlanStrategy.class);
        }
        List<String> stats = Files.readAllLines(run.dir.resolve("matsim").resolve(ServiceWindowStats.FILE_NAME));
        assertThat(stats).hasSize(4);
        for (String row : stats.subList(1, 4)) {
            assertThat(row.split(";")[2]).as("no drt departure outside the window reached the mobsim: %s", row)
                    .isEqualTo("0");
        }
        // under the fixed global seed a time mutation pushes the 22:59 drt trip past 23:00 in iteration 2
        // and is withdrawn - the case the row check above is about, not a vacuous zero (with the guard
        // disabled that row reads 2;0;1;0;0.0: the mutated plan is executed and rejected)
        assertThat(stats.subList(1, 4).stream().mapToInt(r -> Integer.parseInt(r.split(";")[1])).sum())
                .as("innovations withdrawn").isPositive();
    }

    /**
     * F1 (review B6a): two depots, the vehicle belongs to depot 1 (link {@code dep}) and ends its last
     * trip next to depot 2 (end of {@code dep2_r}, 12 km away). Homing must take it to ITS depot, not the
     * nearest one - only {@link DepotHomingStrategy}, rebound by {@code ReturnToDepotRebalancingModule}
     * with the window on, does that; the native zone targets would leave it at depot 2's zone.
     */
    @Test
    @DisplayName("two depots: the vehicle ends next to the other depot and still homes to its OWN depot link")
    void homesToOwnDepotNotTheNearest() throws Exception {
        Network net = ServiceWindowFixtures.twoDepots(12000);
        Run run = run(net, List.of("dep", "dep2"), List.of(new Pax("late", T_2259, null, "dep2_r")), config -> {
        });
        Trip t = run.trip("late");
        assertThat(t.rejected).isNull();
        Id<Link> own = run.depotLinks.get(0);
        Id<Link> other = run.depotLinks.get(1);
        assertThat(own).as("vehicle drt_0 belongs to depot 1").isEqualTo(run.vehicleStartLink);
        Link dropoff = net.getLinks().get(id("dep2_r"));
        double toOther = org.matsim.core.utils.geometry.CoordUtils.calcEuclideanDistance(
                dropoff.getToNode().getCoord(), net.getLinks().get(other).getCoord());
        double toOwn = org.matsim.core.utils.geometry.CoordUtils.calcEuclideanDistance(
                dropoff.getToNode().getCoord(), net.getLinks().get(own).getCoord());
        assertThat(toOther).as("the drop-off is next to the OTHER depot").isLessThan(toOwn);
        RelocateTask home = run.lastRelocation();
        assertThat(home.start).isGreaterThanOrEqualTo(t.dropoff);
        assertThat(home.toLink).as("relocated to its own depot link").isEqualTo(own);
        assertThat(home.end).isLessThan(run.window.vehicleServiceEnd());
        assertThat(run.lastTaskType).isEqualTo("STAY");
        assertThat(run.lastTaskLink).as("stands on its own depot link").isEqualTo(own);
    }

    /**
     * B6b, Restweg in a real QSim: the "just after a tick" trip, but the simulation stops at 87000 s, about
     * 600 s into the homing relocation (start 86400, B -> A over {@code ret} 36820 m at 20 m/s = 1842 s, then
     * {@code dep_r} and {@code dep}, 11 s each). The drive's destination IS the own depot link, a depot stay is
     * planned after it - neither counts as arrived. Residual seconds: the rest of {@code ret} plus
     * {@code dep_r} and {@code dep}, about 1243 + 22 - 1 = 1264 s. Residual km: only the links not yet entered,
     * {@code dep_r} + {@code dep} = 0.2 km ({@code ret} was counted in full by link-enter accounting).
     */
    @Test
    @DisplayName("Restweg: simulation ends mid homing drive, destination already the depot link -> residual > 0")
    void residualWhenTheSimulationEndsMidHomingDrive() throws Exception {
        Run run = run(ServiceWindowFixtures.asymmetric(36820, 20, 20), List.of("dep"),
                List.of(new Pax("late", T_2259, null)), config -> config.qsim().setEndTime(87000.0));
        assertThat(run.trip("late").dropoff).isLessThan(86400.0);
        assertThat(run.relocations).as("the homing relocation never ended").isEmpty();
        assertThat(run.lastTaskType).isEqualTo("RELOCATE");
        List<String> csv = residualCsv(run);
        assertThat(csv.get(0)).isEqualTo(HomingResidual.HEADER);
        assertThat(csv).hasSize(2);
        String[] r = csv.get(1).split(";");
        assertThat(r[0]).isEqualTo("drt_0");
        assertThat(r[1]).as("on its way home, on ret").isEqualTo("ret");
        assertThat(r[2]).as("km: dep_r + dep not yet entered").isEqualTo("0.200");
        assertThat(Double.parseDouble(r[3])).as("s").isPositive().isBetween(1250.0, 1280.0);
    }

    /**
     * B6b, window OFF (ruling: the file is written in both states): a 10:00 trip to the far end of {@code go},
     * simulation stopped at 11:00 with the vehicle idle there (no demand estimate in iteration 0, so no
     * rebalancing). The vehicle stands two links (ret, dep_r) before its depot link: residual = DVRP path
     * go -> ret -> dep_r -> dep, 12000 m at 5 m/s (2401 s) + 2 x 100 m (11 s each),
     * 2 + 2401 + 22 - 1 = 2424 s, 12.2 km.
     */
    @Test
    @DisplayName("Restweg with the window OFF: idle two links before the depot -> exact network path")
    void residualWithTheWindowOff() throws Exception {
        Run run = run(ServiceWindowFixtures.asymmetric(12000, 20, 5), List.of("dep"),
                List.of(new Pax("morning", 10 * 3600.0, null)), config -> config.qsim().setEndTime(11 * 3600.0),
                false);
        assertThat(run.window).isSameAs(ServiceWindow.OFF);
        assertThat(run.trip("morning").dropoff).isLessThan(11 * 3600.0);
        assertThat(residualCsv(run)).containsExactly(HomingResidual.HEADER, "drt_0;go;12.200;2424.0");
    }

    private static List<String> residualCsv(Run run) throws java.io.IOException {
        Path file = run.dir.resolve("matsim").resolve(HomingResidual.FILE_NAME);
        assertThat(file).as("residual written unprefixed into the run output directory").exists();
        return Files.readAllLines(file);
    }

    private static void assertVehicleHome(Run run, double lastDropoff) {
        RelocateTask home = run.lastRelocation();
        assertThat(home.start).as("relocated after the last drop-off").isGreaterThanOrEqualTo(lastDropoff);
        assertThat(home.toLink).isEqualTo(id("dep"));
        assertThat(home.end).as("arrived strictly before its service end %s", run.window.vehicleServiceEnd())
                .isLessThan(run.window.vehicleServiceEnd());
        assertThat(run.lastTaskType).as("last task").isEqualTo("STAY");
        assertThat(run.lastTaskLink).as("stands on its depot start link").isEqualTo(id("dep"));
    }

    // ---- fixture ---------------------------------------------------------------------------

    /** A passenger from {@code dep} to {@code to}; {@code routedAt} != null pre-stores a route computed then. */
    private record Pax(String id, double departure, Double routedAt, String to) {
        /** To {@code go}. */
        Pax(String id, double departure, Double routedAt) {
            this(id, departure, routedAt, "go");
        }
    }

    private static final class Trip {
        double latestPickup = Double.NaN;
        double pickup = Double.NaN;
        double dropoff = Double.NaN;
        String rejected;
    }

    private record RelocateTask(double start, double end, Id<Link> toLink) {
    }

    private static final class Run {
        final Map<String, Trip> trips = new java.util.LinkedHashMap<>();
        final List<RelocateTask> relocations = new ArrayList<>();
        final List<double[]> stops = new ArrayList<>();
        ServiceWindow window;
        Path dir;
        Controler controler;
        List<Id<Link>> depotLinks;
        Id<Link> vehicleStartLink;
        String lastTaskType;
        Id<Link> lastTaskLink;

        Trip trip(String person) {
            assertThat(trips).containsKey(person);
            return trips.get(person);
        }

        RelocateTask lastRelocation() {
            assertThat(relocations).as("a relocation home happened").isNotEmpty();
            return relocations.get(relocations.size() - 1);
        }

        double dropoffStopEnd() {
            return stops.get(stops.size() - 1)[1];
        }
    }

    private static final class Recorder implements DrtRequestSubmittedEventHandler, PassengerPickedUpEventHandler,
            PassengerDroppedOffEventHandler, PassengerRequestRejectedEventHandler, TaskStartedEventHandler,
            TaskEndedEventHandler {
        final Run run;
        private final Map<Integer, Double> startByIndex = new java.util.HashMap<>();

        Recorder(Run run) {
            this.run = run;
        }

        private Trip of(Id<Person> p) {
            return run.trips.computeIfAbsent(p.toString(), k -> new Trip());
        }

        @Override
        public void handleEvent(DrtRequestSubmittedEvent e) {
            of(e.getPersonIds().get(0)).latestPickup = e.getLatestPickupTime();
        }

        @Override
        public void handleEvent(PassengerPickedUpEvent e) {
            of(e.getPersonId()).pickup = e.getTime();
        }

        @Override
        public void handleEvent(PassengerDroppedOffEvent e) {
            of(e.getPersonId()).dropoff = e.getTime();
        }

        @Override
        public void handleEvent(PassengerRequestRejectedEvent e) {
            of(e.getPersonIds().get(0)).rejected = e.getCause();
        }

        @Override
        public void handleEvent(TaskStartedEvent e) {
            if (e.getTaskIndex() == 0) {
                run.vehicleStartLink = e.getLinkId();
            }
            startByIndex.put(e.getTaskIndex(), e.getTime());
            run.lastTaskType = e.getTaskType().name();
            run.lastTaskLink = e.getLinkId();
        }

        @Override
        public void handleEvent(TaskEndedEvent e) {
            double start = startByIndex.getOrDefault(e.getTaskIndex(), Double.NaN);
            if ("RELOCATE".equals(e.getTaskType().name())) {
                run.relocations.add(new RelocateTask(start, e.getTime(), e.getLinkId()));
            } else if ("STOP".equals(e.getTaskType().name())) {
                run.stops.add(new double[]{start, e.getTime()});
            }
        }

        @Override
        public void reset(int iteration) {
        }
    }

    private Run run(double goLength, double goSpeed, double retSpeed, List<Pax> pax) throws Exception {
        return run(goLength, goSpeed, retSpeed, pax, config -> {
        });
    }

    private Run run(double goLength, double goSpeed, double retSpeed, List<Pax> pax,
                    java.util.function.Consumer<Config> tweak) throws Exception {
        return run(ServiceWindowFixtures.asymmetric(goLength, goSpeed, retSpeed), List.of("dep"), pax, tweak);
    }

    /** One vehicle, on the first depot; depots given by the link whose coordinate they sit at. */
    private Run run(Network net, List<String> depotAt, List<Pax> pax,
                    java.util.function.Consumer<Config> tweak) throws Exception {
        return run(net, depotAt, pax, tweak, true);
    }

    /**
     * @param windowOn false: the operating window OFF as the runner wires it ({@link ServiceWindow#OFF}, fleet
     *                 0-86400, native homing tick 81000, no {@link ServiceWindowModule})
     */
    private Run run(Network net, List<String> depotAt, List<Pax> pax,
                    java.util.function.Consumer<Config> tweak, boolean windowOn) throws Exception {
        Run result = new Run();
        Path dir = Path.of(utils.getOutputDirectory());
        result.dir = dir;
        Path netFile = dir.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());

        List<Coord> depots = depotAt.stream().map(l -> net.getLinks().get(id(l)).getCoord()).toList();
        List<Id<Link>> depotLinks = DrtFleetGenerator.depotLinks(net, depots);
        result.depotLinks = depotLinks;
        Map<Id<Link>, Id<Link>> own = new java.util.LinkedHashMap<>();
        depotLinks.forEach(l -> own.put(l, l));
        // the production formula, as LausitzDrtPreprocessor computes it
        ServiceWindow.Bounds bounds = ReturnReserveCalculator.bounds(net, null, own, ReturnReserveCalculator.freeFlow());
        ServiceWindow window = windowOn
                ? ServiceWindow.of(ServiceWindow.V2_REQUEST_OPEN_S, ServiceWindow.V2_LAST_PICKUP_S,
                        bounds.maxJourneyBoundS(), bounds.returnReserveS())
                : ServiceWindow.OFF;
        result.window = window;
        Path fleet = dir.resolve("fleet.xml.gz");
        DrtFleetGenerator.writeFromDepots(net, depots, 1, 8, window.requestOpen(),
                window.vehicleServiceEnd(), fleet);

        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.network().setInputFile(netFile.toString());
        config.controller().setOutputDirectory(dir.resolve("matsim").toString());
        config.controller().setLastIteration(0);
        config.controller().setOverwriteFileSetting(OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        config.qsim().setEndTime(40 * 3600.0);
        for (String act : List.of("home", "work")) {
            ScoringConfigGroup.ActivityParams p = new ScoringConfigGroup.ActivityParams(act);
            p.setTypicalDuration(8 * 3600);
            config.scoring().addActivityParams(p);
        }
        DrtConfigComposer.composeConfig(config, "UNUSED_for_door2door.shp", fleet.toString(), 1);
        DrtConfigGroup drtCfg = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
        drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
        drtCfg.setDrtServiceAreaShapeFile(null);
        DrtConfigComposer.applyPaxStopTimes(config, PaxStopTimes.HARMANN);
        tweak.accept(config);

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories().setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        for (Pax p : pax) {
            addPassenger(scenario, p);
        }

        Controler controler = new Controler(scenario);
        result.controler = controler;
        DrtConfigComposer.installModules(controler, depots, window.homingStart(), 1.0,
                DrtConfigComposer.DEMAND_ESTIMATION_PERIOD_S, DrtFareSettings.NATIVE, window);
        DrtConfigComposer.installPaxStopTimes(controler, PaxStopTimes.HARMANN);
        assertThat(DrtConfigComposer.installServiceWindow(config, controler::addOverridingModule, window))
                .isEqualTo(windowOn);
        Recorder recorder = new Recorder(result);
        controler.addOverridingModule(new AbstractModule() {
            @Override
            public void install() {
                addEventHandlerBinding().toInstance(recorder);
            }
        });
        controler.run();
        return result;
    }

    private static void addPassenger(Scenario scenario, Pax pax) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(pax.id()));
        Plan plan = pf.createPlan();
        Activity home = pf.createActivityFromLinkId("home", id("dep"));
        home.setEndTime(pax.departure());
        plan.addActivity(home);
        Leg leg = pf.createLeg(TransportMode.drt);
        TripStructureUtils.setRoutingMode(leg, TransportMode.drt);
        if (pax.routedAt() != null) {
            // as DrtRouteCreator + LastPickupRouteConstraintsCalculator stored it at routedAt
            IntegerLoadType loadType = new IntegerLoadType("passengers");
            DrtRoute route = new DrtRoute(id("dep"), id("go"));
            route.setDirectRideTime(602);
            route.setDistance(12000);
            route.setTravelTime(602);
            double wait = Math.min(1200.0, ServiceWindow.V2_LAST_PICKUP_S - pax.routedAt());
            route.setConstraints(new DrtRouteConstraints(1.5 * 602 + 1200, Double.POSITIVE_INFINITY, wait,
                    Double.POSITIVE_INFINITY, 0));
            route.setLoad(loadType.fromInt(1), loadType);
            leg.setRoute(route);
            leg.setDepartureTime(pax.routedAt());
            leg.setTravelTime(602);
        }
        plan.addLeg(leg);
        plan.addActivity(pf.createActivityFromLinkId("work", id(pax.to())));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }
}
