package hagrid.core.simulation;

import static org.junit.jupiter.api.Assertions.*;

import com.google.inject.Guice;
import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.job.Service;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleTypeImpl;
import com.graphhopper.jsprit.core.util.Solutions;
import hagrid.core.routing.HAGRIDRouterUtils;
import hagrid.core.routing.RoutingSolutions;
import hagrid.core.routing.ThreadingType;
import hagrid.core.routing.ZoneBasedTransportCosts;
import hagrid.core.util.StudyArea;
import hagrid.hannover.demand.CarrierRouter;
import hagrid.hannover.demand.Router;
import hagrid.hannover.pipeline.PipelineExecutor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.LinkEnterEvent;
import org.matsim.api.core.v01.events.VehicleEntersTrafficEvent;
import org.matsim.api.core.v01.events.VehicleLeavesTrafficEvent;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.router.util.TravelTime;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierCapabilities;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierPlanWriter;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.TimeWindow;
import org.matsim.freight.carriers.events.CarrierServiceStartEvent;
import org.matsim.freight.carriers.jsprit.MatsimJspritFactory;
import org.matsim.freight.carriers.jsprit.NetworkBasedTransportCosts;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class RoutingIntegrityTest {
  private static final Id<Link> DEPOT = Id.createLinkId("depot");
  private static final Id<Link> STOP = Id.createLinkId("customer");
  private final Network network = NetworkUtils.createNetwork();
  private final VehicleType van =
      VehicleUtils.createVehicleType(Id.create("van", VehicleType.class));
  private final CarrierVehicleTypes types = new CarrierVehicleTypes();
  private final TravelTime times = (link, t, p, v) -> link.getLength() / 10;

  @BeforeEach
  void setUp() {
    var factory = network.getFactory();
    var a = factory.createNode(Id.createNodeId("a"), new Coord(0, 0));
    var b = factory.createNode(Id.createNodeId("b"), new Coord(100, 0));
    network.addNode(a);
    network.addNode(b);
    for (var link : List.of(factory.createLink(DEPOT, a, b), factory.createLink(STOP, b, a))) {
      link.setFreespeed(10);
      link.setLength(link.getId().equals(DEPOT) ? 100 : 300);
      link.setAllowedModes(Set.of("car"));
      link.setCapacity(1000);
      network.addLink(link);
    }
    van.setNetworkMode("car");
    van.getCapacity().setOther(10);
    van.getCostInformation().setCostsPerMeter(1.0).setCostsPerSecond(0.0).setFixedCost(10.0);
    types.getVehicleTypes().put(van.getId(), van);
  }

  private Carrier carrier(int count, int duration, int open, int close) {
    return carrier("test-carrier", count, duration, open, close);
  }

  private Carrier carrier(String name, int count, int duration, int open, int close) {
    var c = CarriersUtils.createCarrier(Id.create(name, Carrier.class));
    CarriersUtils.setCarrierMode(c, "car");
    c.getCarrierCapabilities().setFleetSize(CarrierCapabilities.FleetSize.INFINITE);
    CarriersUtils.addCarrierVehicle(
        c,
        CarrierVehicle.Builder.newInstance(Id.createVehicleId("van1"), DEPOT, van)
            .setEarliestStart(50)
            .setLatestEnd(40000)
            .build());
    CarriersUtils.addService(
        c,
        CarrierService.Builder.newInstance(Id.create("stop", CarrierService.class), STOP)
            .setCapacityDemand(count)
            .setServiceDuration(duration)
            .setServiceStartingTimeWindow(TimeWindow.newInstance(open, close))
            .build());
    return c;
  }

  private ZoneBasedTransportCosts costs(TravelTime profile) {
    return ZoneBasedTransportCosts.Builder.newInstance(network, List.of(van))
        .setTravelTime(profile)
        .setTimeSliceWidth(1800)
        .build();
  }

  private Router plan(Carrier c, ThreadingType mode) {
    var router = new Router(mode, null, null, types);
    var carriers = new Carriers();
    carriers.addCarrier(c);
    router.routeCarriers(
        carriers,
        NetworkBasedTransportCosts.Builder.newInstance(network, List.of(van))
            .setTimeSliceWidth(1800)
            .build(),
        network,
        "delivery");
    return router;
  }

  @ParameterizedTest
  @ValueSource(ints = {399, 400})
  void cargoBikeLimitIncludesTheReturnToTheHub(int limit) {
    var c = carrier(2, 60, 0, 5000);
    c.getCarrierCapabilities().setFleetSize(CarrierCapabilities.FleetSize.FINITE);
    van.setNetworkMode("cargobike");
    CarriersUtils.setCarrierMode(c, "cargobike");
    network.getLinks().values().forEach(link -> link.setAllowedModes(Set.of("cargobike")));
    c.getAttributes().putAttribute("maxTourM", (double) limit);
    if (limit == 400) {
      plan(c, ThreadingType.FIXED_THREAD_POOL);
      assertTrue(RoutingSolutions.coversAllJobs(c, c.getSelectedPlan()));
      c.getAttributes().putAttribute("maxTourM", 399.0);
      assertFalse(RoutingSolutions.rerouteIfComplete(c, c.getSelectedPlan(), costs(times)));
    } else {
      assertThrows(IllegalStateException.class, () -> plan(c, ThreadingType.FIXED_THREAD_POOL));
      // The assignment must fail in jsprit, even before checking the routed MATSim legs.
      assertEquals(1, c.getAttributes().getAttribute("unassignedJobs"));
      assertNull(c.getSelectedPlan());
    }
  }

  @ParameterizedTest
  @EnumSource(ThreadingType.class)
  void rejectsUnassignedCarrier(ThreadingType mode) {
    var c = carrier(11, 10, 0, 5000);
    var error = assertThrows(RuntimeException.class, () -> plan(c, mode));
    assertTrue(error.toString().contains("test-carrier"), error::toString);
    assertNull(c.getSelectedPlan());
  }

  @Test
  void pipelineDoesNotReportSuccessWhenRoutingFails() {
    var failure = new IllegalStateException("test-carrier is incomplete");
    var injector =
        Guice.createInjector(
            binder ->
                binder
                    .bind(CarrierRouter.class)
                    .toProvider(
                        () ->
                            new CarrierRouter() {
                              @Override
                              public void run() {
                                throw failure;
                              }
                            }));
    var executor = new PipelineExecutor(injector);
    assertSame(
        failure,
        assertThrows(
            IllegalStateException.class,
            () -> executor.runRouter(ThreadingType.COMPLETABLE_FUTURE)));
  }

  @Test
  void replansSelectedToursAfterAnOrderWasAdded() {
    var c = carrier(1, 10, 0, 5000);
    plan(c, ThreadingType.COMPLETABLE_FUTURE);
    CarriersUtils.addService(
        c,
        CarrierService.Builder.newInstance(Id.create("extra", CarrierService.class), STOP)
            .setCapacityDemand(1)
            .build());
    plan(c, ThreadingType.COMPLETABLE_FUTURE);
    assertTrue(RoutingSolutions.coversAllJobs(c, c.getSelectedPlan()));
    assertEquals(1, c.getPlans().size());
    assertEquals(2, c.getAttributes().getAttribute("totalDeliveries"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"same", "opening", "duration", "fleet", "seed"})
  void restoreOnlyCompatibleToursWithoutReplacingInputs(String change, @TempDir Path dir) {
    String key = "hagrid.router.cache.dir";
    String seed = "hagrid.jsprit.seed";
    var saved = (java.util.Properties) System.getProperties().clone();
    try {
      System.setProperty(key, dir.toString());
      System.setProperty("hagrid.runId", "trial");
      System.setProperty(seed, "4711");
      plan(carrier(1, 10, 0, 1500), ThreadingType.COMPLETABLE_FUTURE);
      if (change.equals("seed")) System.setProperty(seed, "72");
      if (change.equals("fleet")) van.getCapacity().setOther(20);
      var c =
          carrier(
              1, change.equals("duration") ? 120 : 10, change.equals("opening") ? 1000 : 0, 1500);
      var requested = c.getServices().values().iterator().next();
      var vehicle = c.getCarrierCapabilities().getCarrierVehicles().values().iterator().next();
      var router = plan(c, ThreadingType.COMPLETABLE_FUTURE);
      assertEquals(change.equals("same") ? 0 : 1, router.getMetrics().size());
      assertSame(requested, c.getServices().get(requested.getId()));
      assertSame(vehicle, c.getCarrierCapabilities().getCarrierVehicles().get(vehicle.getId()));
      assertTrue(RoutingSolutions.coversAllJobs(c, c.getSelectedPlan()));
    } finally {
      System.setProperties(saved);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {10, 25160})
  void rejectsActualArrivalOrReturnAfterDeadline(int duration) {
    TravelTime dynamic = (link, t, p, v) -> link.getId().equals(STOP) && t >= 50 ? 80 : 10;
    var c = carrier(1, duration, 0, duration == 10 ? 90 : 40000);
    var plan = new CarrierPlan(new ArrayList<>());
    c.addPlan(plan);
    var module =
        new CarrierVehicleReRouter(
                network, network, types, dynamic, true, Map.of("car", costs(dynamic)), 1, 0)
            .createModule();
    module.prepareReplanning(() -> 25);
    module.handlePlan(plan);
    var error = assertThrows(RuntimeException.class, module::finishReplanning);
    assertTrue(error.toString().contains("test-carrier"), error::toString);
    assertTrue(plan.getScheduledTours().isEmpty());
  }

  @Test
  void rechecksTheExistingToursBeforeAcceptingAFallback() {
    var c = carrier(1, 10, 0, 90);
    plan(c, ThreadingType.COMPLETABLE_FUTURE);
    var original = c.getSelectedPlan();
    var before = original.getScheduledTours().iterator().next();
    var leg = (org.matsim.freight.carriers.Tour.Leg) before.getTour().getTourElements().getFirst();
    double travelTime = leg.getExpectedTransportTime();
    TravelTime slower = (link, t, p, v) -> link.getId().equals(STOP) && t >= 50 ? 80 : 10;
    var module =
        new CarrierVehicleReRouter(
                network, network, types, slower, true, Map.of("car", costs(slower)), 1, 0)
            .createModule();
    module.prepareReplanning(() -> 25);
    module.handlePlan(original);
    assertThrows(IllegalStateException.class, module::finishReplanning);
    assertSame(before, original.getScheduledTours().iterator().next());
    assertEquals(travelTime, leg.getExpectedTransportTime());
  }

  @Test
  void timeMutationDiscardsCopyThatCannotReturnBeforeTheLimit() {
    var c = carrier(1, 28800, 0, 39000);
    new hagrid.core.Overtime(Map.of("*", Map.of("*",
        new hagrid.core.Overtime.Rule(7, 8, 9, 25, 50)))).attach(c, "dhl");
    plan(c, ThreadingType.FIXED_THREAD_POOL);
    var original = c.getSelectedPlan();
    original.setScore(-100.0); // In MATSim the selected plan has already been scored.
    var before = c.getPlans().size();
    TravelTime congested = (link, t, p, v) -> 2000;
    try (var router = new CarrierVehicleReRouter(network, network, types, congested, true,
        Map.of("car", costs(congested)), 1, 0)) {
      var strategy = ReplanningStrategies.timeAllocationStrategy(router);
      strategy.init(() -> 25);
      strategy.run(c);
      strategy.finish();
    }
    assertSame(original, c.getSelectedPlan());
    assertEquals(before, c.getPlans().size());
    assertTrue(RoutingSolutions.isScheduleFeasible(c, original, costs(times)));
  }

  @Test
  void plannedAndReplannedOvertimeIncludesTheLastLegAndRejectsLateMutations() {
    var c = carrier(1, 28800, 0, 39000);
    new hagrid.core.Overtime(Map.of("*", Map.of("*",
        new hagrid.core.Overtime.Rule(7, 8, 9, 25, 50)))).attach(c, "dhl");
    plan(c, ThreadingType.FIXED_THREAD_POOL);
    var original = c.getSelectedPlan();
    var costs = costs(times);
    var module = new CarrierVehicleReRouter(
        network, network, types, times, true, Map.of("car", costs), 1, 0).createModule();
    module.prepareReplanning(() -> 25);
    module.handlePlan(original);
    module.finishReplanning();
    assertTrue(RoutingSolutions.isScheduleFeasible(c, original, costs));
    var scheduled = original.getScheduledTours().iterator().next();
    var trip = new ReturnRepair.Trip(c, scheduled, Id.createVehicleId("driver"), 100);
    assertEquals(32500, trip.shiftEnd(true));
    assertEquals(32500, trip.shiftEnd(false));
    hagrid.core.Overtime.STANDARD.attach(c, "dhl");
    assertEquals(27100, trip.shiftEnd(true));
    assertEquals(25300, trip.shiftEnd(false));
    assertFalse(RoutingSolutions.isScheduleFeasible(c, original, costs));
    new hagrid.core.Overtime(Map.of("*", Map.of("*",
        new hagrid.core.Overtime.Rule(7, 8, 9, 25, 50)))).attach(c, "dhl");
    var leg = (org.matsim.freight.carriers.Tour.Leg) scheduled.getTour().getTourElements().getLast();
    leg.setExpectedTransportTime(3601);
    assertFalse(RoutingSolutions.isScheduleFeasible(c, original, costs));
  }

  @Test
  void respectsLastReplanningIterationAfterActivation() {
    var module =
        new CarrierVehicleReRouter(
                network, network, types, times, true, Map.of("car", costs(times)), 1, 0)
            .createModule();
    for (int iteration : new int[] {24, 25, 100, 101}) {
      var plan = new CarrierPlan(new ArrayList<>());
      carrier(1, 10, 0, 5000).addPlan(plan);
      module.prepareReplanning(() -> iteration);
      module.handlePlan(plan);
      module.finishReplanning();
      assertEquals(iteration == 25 || iteration == 100 ? 1 : 0, plan.getScheduledTours().size());
    }
  }

  @Test
  void distanceIncludesTheDestinationLinkAndExcludesTheOrigin() {
    var vehicle =
        MatsimJspritFactory.createRoutingProblemBuilder(carrier(1, 10, 0, 500), network)
            .build()
            .getVehicles()
            .iterator()
            .next();
    var costs = costs(times);
    var from = Location.newInstance("depot");
    var to = Location.newInstance("customer");
    assertEquals(300, costs.getDistance(from, to, 50, vehicle));
    assertEquals(300, costs.getTransportCost(from, to, 50, null, vehicle));
    assertEquals(0, costs.getDistance(from, from, 50, vehicle));
  }

  @Test
  void backwardsUsesTheDepartureTimeSlice() {
    var costs = costs((link, t, p, v) -> t < 1800 ? 80 : 150);
    var vehicle =
        MatsimJspritFactory.createRoutingProblemBuilder(carrier(1, 10, 0, 500), network)
            .build()
            .getVehicles()
            .iterator()
            .next();
    var from = Location.newInstance("depot");
    var to = Location.newInstance("customer");
    assertEquals(80, costs.getBackwardTransportTime(from, to, 1850, null, vehicle));
    assertEquals(150, costs.getBackwardTransportTime(from, to, 1950, null, vehicle));
    double departure = 1900 - costs.getBackwardTransportTime(from, to, 1900, null, vehicle);
    assertEquals(Math.nextDown(1800.0), departure);
    assertTrue(departure + costs.getTransportTime(from, to, departure, null, vehicle) <= 1900);
  }

  @ParameterizedTest
  @ValueSource(ints = {24000, 30000})
  void movingFirstStopMovesTheReturnDeadline(int opening) {
    var vehicle =
        VehicleImpl.Builder.newInstance("v")
            .setStartLocation(Location.newInstance(0, 0))
            .setLatestArrival(40000)
            .setType(
                VehicleTypeImpl.Builder.newInstance("van")
                    .setFixedCost(100)
                    .setCostPerDistance(1)
                    .build())
            .build();
    var flexible =
        Service.Builder.newInstance("flexible")
            .setLocation(Location.newInstance(30, 0))
            .setPriority(1)
            .setTimeWindow(
                com.graphhopper.jsprit.core.problem.solution.route.activity.TimeWindow.newInstance(
                    0, 40000))
            .build();
    var late =
        Service.Builder.newInstance("late")
            .setLocation(Location.newInstance(60, 0))
            .setPriority(10)
            .setTimeWindow(
                com.graphhopper.jsprit.core.problem.solution.route.activity.TimeWindow.newInstance(
                    opening, 40000))
            .build();
    var problem =
        VehicleRoutingProblem.Builder.newInstance()
            .addVehicle(vehicle)
            .addJob(flexible)
            .addJob(late)
            .build();
    var algorithm = HAGRIDRouterUtils.configureAlgorithm(problem, 2, 1, null, 0);
    algorithm.setMaxIterations(0);
    var result = Solutions.bestOf(algorithm.searchSolutions());
    assertTrue(result.getUnassignedJobs().isEmpty());
    assertEquals(1, result.getRoutes().size());
    var route = result.getRoutes().iterator().next();
    assertEquals(120, route.getEnd().getArrTime() - route.getDepartureTime());
  }

  @Test
  void preservesMeasuredValuesWhenMerging(@TempDir Path root) throws Exception {
    var saved = (java.util.Properties) System.getProperties().clone();
    try {
      System.setProperty("hagrid.pipeline.root", root.toString());
      var config =
          new HAGRIDSimulationConfig(
              "test", LocalDate.of(2025, 1, 1), 1, 1, false, 0, 0, "", StudyArea.HANNOVER, 4711);
      assertTrue(config.getDeliveryCarrierPath().toAbsolutePath().startsWith(root));
      Files.createDirectories(config.getDeliveryCarrierPath().getParent());
      var delivery = new Carriers();
      var c = carrier(1, 10, 0, 5000);
      CarriersUtils.setCarrierMode(c, "cargobike");
      CarriersUtils.setJspritIterations(c, 3);
      CarriersUtils.setJspritComputationTime(c, 2.5);
      delivery.addCarrier(c);
      new CarrierPlanWriter(delivery).write(config.getDeliveryCarrierPath().toString());
      var supply = new Carriers();
      supply.addCarrier(carrier("supply", 2, 10, 0, 5000));
      new CarrierPlanWriter(supply).write(config.getSupplyCarrierPath().toString());
      HAGRIDScenarioBuilder.mergeCarriers(types, config);
      var merged = new Carriers();
      new CarrierPlanXmlReader(merged, types).readFile(config.getMergedCarrierPath().toString());
      var actual = merged.getCarriers().get(c.getId());
      assertEquals("cargobike", CarriersUtils.getCarrierMode(actual));
      assertEquals(3, CarriersUtils.getJspritIterations(actual));
      assertEquals(2.5, CarriersUtils.getJspritComputationTime(actual));
    } finally {
      System.setProperties(saved);
    }
  }

  @Test
  void overtimeIsChargedOncePerDriverEvenWithInterleavedStops() {
    var c = carrier(1, 10, 0, 5000);
    var scorer = new ScoringFunctions(network, 0).createScoringFunction(c);
    var service = c.getServices().values().iterator().next();
    var early = Id.createVehicleId("driver1");
    var late = Id.createVehicleId("driver2");
    scorer.handleEvent(new CarrierServiceStartEvent(8 * 3600, c.getId(), service, early));
    scorer.handleEvent(new CarrierServiceStartEvent(17 * 3600, c.getId(), service, late));
    scorer.handleEvent(new CarrierServiceStartEvent(17 * 3600 + 1, c.getId(), service, early));
    scorer.handleEvent(new CarrierServiceStartEvent(17 * 3600 + 60, c.getId(), service, early));
    scorer.finish();
    assertEquals(5.0, c.getAttributes().getAttribute("costOvertime"));
    assertEquals(-5, scorer.getScore());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void scoresSingleLinkAndStationaryLegsSeparately(int entered) {
    var c = carrier(1, 10, 0, 5000);
    var scorer = new ScoringFunctions(network, 0).createScoringFunction(c);
    var driver = Id.createPersonId("test_driver");
    var vehicle = Id.createVehicleId("van1");
    scorer.handleEvent(new VehicleEntersTrafficEvent(50, driver, DEPOT, vehicle, "car", 1.0));
    if (entered == 1) scorer.handleEvent(new LinkEnterEvent(51, vehicle, STOP));
    var end = entered == 1 ? STOP : DEPOT;
    scorer.handleEvent(new VehicleLeavesTrafficEvent(81, driver, end, vehicle, "car", 1.0));
    var leg = PopulationUtils.createLeg("car");
    leg.setDepartureTime(50);
    leg.setTravelTime(31);
    leg.setRoute(RouteUtils.createGenericRouteImpl(end, end));
    scorer.handleLeg(leg);
    scorer.finish();
    assertEquals(entered * 300.0, c.getAttributes().getAttribute("totalDistanceMeters"));
    assertEquals(entered * 31.0, c.getAttributes().getAttribute("totalTravelTimeSeconds"));
    assertEquals(entered * 300.0, c.getAttributes().getAttribute("costDistance"));
  }

  @Test
  void replayWithoutTrafficExitUsesTheSimulatedDriverVehicle() {
    var c = carrier(1, 10, 0, 5000);
    var scorer = new ScoringFunctions(network, 0).createScoringFunction(c);
    var vehicle = Id.createVehicleId("freight_test-carrier_veh_van1_1");
    var driver = Id.createPersonId(vehicle);
    scorer.handleEvent(new VehicleEntersTrafficEvent(50, driver, DEPOT, vehicle, "car", 1.0));
    scorer.handleEvent(new LinkEnterEvent(51, vehicle, STOP));
    var leg = PopulationUtils.createLeg("car");
    leg.setDepartureTime(50);
    leg.setTravelTime(31);
    leg.setRoute(RouteUtils.createGenericRouteImpl(STOP, STOP));
    scorer.handleLeg(leg);
    scorer.finish();
    assertEquals(300.0, c.getAttributes().getAttribute("costDistance"));
    assertEquals(31.0, c.getAttributes().getAttribute("totalTravelTimeSeconds"));
  }

  @Test
  void networkLegIsNeverChargedTwice() {
    var c = carrier(1, 10, 0, 5000);
    var scorer = new ScoringFunctions(network, 0).createScoringFunction(c);
    var vehicle = Id.createVehicleId("van1");
    var driver = Id.createPersonId(vehicle);
    scorer.handleEvent(new VehicleEntersTrafficEvent(50, driver, DEPOT, vehicle, "car", 1.0));
    scorer.handleEvent(new LinkEnterEvent(51, vehicle, STOP));
    scorer.handleEvent(new LinkEnterEvent(81, vehicle, DEPOT));
    scorer.handleEvent(new VehicleLeavesTrafficEvent(91, driver, DEPOT, vehicle, "car", 1.0));
    var leg = PopulationUtils.createLeg("car");
    leg.setDepartureTime(50);
    leg.setTravelTime(41);
    var route = RouteUtils.createNetworkRoute(List.of(STOP, DEPOT));
    route.setVehicleId(vehicle);
    leg.setRoute(route);
    scorer.handleLeg(leg);
    scorer.finish();
    assertEquals(400.0, c.getAttributes().getAttribute("costDistance"));
    assertEquals(41.0, c.getAttributes().getAttribute("totalTravelTimeSeconds"));
  }

  @Test
  void chargesFixedCostsExactlyOnceBeforeWritingTotals() {
    var c = carrier(1, 10, 0, 5000);
    plan(c, ThreadingType.COMPLETABLE_FUTURE);
    var scorer = new ScoringFunctions(network, 0).createScoringFunction(c);
    scorer.finish();
    assertEquals(10.0, c.getAttributes().getAttribute("costFix"));
    assertEquals(10.0, c.getAttributes().getAttribute("costTotal"));
    assertEquals(-10, scorer.getScore());
    assertEquals(-10, scorer.getScore());
  }
}
