package hagrid.core.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.google.inject.Guice;
import com.google.inject.TypeLiteral;
import hagrid.core.routing.VRPTransportCostsFactory;
import hagrid.core.routing.ZoneBasedTransportCosts;
import hagrid.core.routing.ZoneBasedTransportCostsFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.core.replanning.GenericPlanStrategy;
import org.matsim.core.router.speedy.SpeedyDijkstraFactory;
import org.matsim.core.router.util.LeastCostPathCalculatorFactory;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierCapabilities;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.Tour;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class CarrierVehicleReRouterStepBTest {
  private final List<CarrierVehicleReRouter> routers = new ArrayList<>();
  private final List<ReplanningStrategies> providers = new ArrayList<>();

  @AfterEach
  void shutdown() {
    routers.forEach(CarrierVehicleReRouter::close);
    providers.forEach(p -> p.notifyShutdown(null));
  }

  final Network roads = circuit("car");
  final AtomicInteger seconds = new AtomicInteger(10);
  final TravelTime times = (link, time, person, vehicle) -> seconds.get();
  final CarrierVehicleTypes types = new CarrierVehicleTypes();

  CarrierVehicleReRouterStepBTest() {
    for (String mode : List.of("car", "cargobike")) {
      var type = VehicleUtils.createVehicleType(Id.create(mode, VehicleType.class));
      type.setNetworkMode(mode);
      type.getCapacity().setOther(10);
      type.getCostInformation().setCostsPerMeter(0.001).setCostsPerSecond(0.01).setFixedCost(10.);
      types.getVehicleTypes().put(type.getId(), type);
    }
  }

  static Network circuit(String mode) {
    var network = NetworkUtils.createNetwork();
    var factory = network.getFactory();
    for (int i = 0; i < 4; i++) {
      network.addNode(
          factory.createNode(
              Id.createNodeId(i), new Coord((i == 1 || i == 2) ? 100 : 0, i < 2 ? 0 : 100)));
    }
    for (int i = 0; i < 4; i++) {
      var link =
          factory.createLink(
              Id.createLinkId(mode + i),
              network.getNodes().get(Id.createNodeId(i)),
              network.getNodes().get(Id.createNodeId((i + 1) % 4)));
      link.setAllowedModes(Set.of(mode));
      link.setLength(100);
      link.setCapacity(1000);
      link.setFreespeed(10);
      link.getAttributes().putAttribute("zone", 1);
      network.addLink(link);
    }
    return network;
  }

  Carrier carrier(String name, String mode) {
    var carrier = CarriersUtils.createCarrier(Id.create(name, Carrier.class));
    CarriersUtils.setCarrierMode(carrier, mode);
    carrier.getCarrierCapabilities().setFleetSize(CarrierCapabilities.FleetSize.FINITE);
    var type = types.getVehicleTypes().get(Id.create(mode, VehicleType.class));
    CarriersUtils.addCarrierVehicle(
        carrier,
        CarrierVehicle.Builder.newInstance(
                Id.createVehicleId(name), Id.createLinkId(mode + 0), type)
            .setEarliestStart(100)
            .setLatestEnd(40000)
            .build());
    CarriersUtils.addService(
        carrier,
        CarrierService.Builder.newInstance(
                Id.create("job-" + name, CarrierService.class), Id.createLinkId(mode + 2))
            .setCapacityDemand(1)
            .setServiceDuration(30)
            .build());
    var plan = new CarrierPlan(new ArrayList<>());
    plan.setScore(-12.);
    carrier.addPlan(plan);
    return carrier;
  }

  CarrierVehicleReRouter router() {
    var costs =
        ZoneBasedTransportCosts.Builder.newInstance(roads, types.getVehicleTypes().values())
            .setTravelTime(times)
            .setTimeSliceWidth(1800)
            .build();
    var router =
        new CarrierVehicleReRouter(roads, null, types, times, true, Map.of("car", costs), 8, 0);
    routers.add(router);
    return router;
  }

  static void round(
      GenericPlanStrategy<CarrierPlan, Carrier> strategy, int iteration, Carrier... carriers) {
    strategy.init(() -> iteration);
    for (var carrier : carriers) {
      strategy.run(carrier);
    }
    strategy.finish();
  }

  static void checkTour(Carrier carrier, String mode, double legTime) {
    var plan = carrier.getSelectedPlan();
    assertThat(plan.getScheduledTours()).hasSize(1);
    var tour = plan.getScheduledTours().iterator().next();
    assertThat(tour.getVehicle().getType().getNetworkMode()).isEqualTo(mode);
    var elements = tour.getTour().getTourElements();
    assertThat(elements).hasSize(3);
    var stop = (Tour.ServiceActivity) elements.get(1);
    assertThat(stop.getService().getId().toString()).isEqualTo("job-" + carrier.getId());
    assertThat(stop.getExpectedArrival()).isEqualTo(tour.getDeparture() + legTime);
    for (int i : List.of(0, 2)) {
      var leg = (Tour.Leg) elements.get(i);
      assertThat(leg.getExpectedTransportTime()).isEqualTo(legTime);
      assertThat(((NetworkRoute) leg.getRoute()).getLinkIds())
          .containsExactly(Id.createLinkId(mode + (i + 1)));
    }
  }

  @Test
  void failedAttemptRestoresSelectedPlanAndCanRetryOnlyUntilSuccessful() {
    var carrier = carrier("retry", "car");
    round(router().createStrategy(), 25, carrier);
    carrier.getAttributes().removeAttribute("hadFirstReplanning");
    var original = carrier.getSelectedPlan();
    original.setScore(-5.);
    var router = router();
    var attempts = new AtomicInteger();
    router.constraintManagerObserver = cm -> attempts.incrementAndGet();
    // Neither a fresh solution nor the previous stop order can return within the shift.
    seconds.set(12000);
    var strategy = router.createStrategy();
    assertThatThrownBy(() -> round(strategy, 26, carrier)).hasStackTraceContaining("retry");
    assertThat(carrier.getSelectedPlan()).isSameAs(original);
    assertThat(carrier.getPlans()).hasSize(2);
    checkTour(carrier, "car", 20);
    assertThat(carrier.getAttributes().getAttribute("hadFirstReplanning")).isNull();
    seconds.set(15);
    round(strategy, 27, carrier);
    checkTour(carrier, "car", 30);
    assertThat(carrier.getAttributes().getAttribute("hadFirstReplanning")).isEqualTo(true);
    round(strategy, 28, carrier);
    assertThat(attempts.get()).isEqualTo(2);
  }

  @Test
  void firstSixteenEligibleCarriersArePlannedThenCostsAreRefreshed() {
    var carriers = new Carrier[17];
    for (int i = 0; i < carriers.length; i++) {
      carriers[i] = carrier("batch" + i, "car");
    }
    var strategy = router().createStrategy();
    round(strategy, 24, carriers);
    round(strategy, 25, carriers);
    for (int i = 0; i < 16; i++) {
      checkTour(carriers[i], "car", 20);
    }
    assertThat(carriers[16].getSelectedPlan().getScheduledTours()).isEmpty();
    seconds.set(15);
    round(strategy, 26, carriers);
    checkTour(carriers[16], "car", 30);
    assertThat(carriers[16].getSelectedPlan().getJspritScore()).isCloseTo(-11.3, within(1e-6));
    assertThat(carriers[0].getAttributes().getAttribute("hadFirstReplanning")).isEqualTo(true);
  }

  @Test
  void workersStayAvailableBetweenBatches() throws InterruptedException {
    var router = router();
    var workers = java.util.concurrent.ConcurrentHashMap.<Thread>newKeySet();
    router.constraintManagerObserver = cm -> workers.add(Thread.currentThread());
    var strategy = router.createStrategy();

    var batch = new Carrier[16];
    for (int i = 0; i < batch.length; i++) {
      batch[i] = carrier("worker" + i, "car");
    }
    round(strategy, 25, batch);
    var first = Set.copyOf(workers);
    workers.clear();
    round(strategy, 26, carrier("second", "car"));
    assertThat(workers).isNotEmpty().isSubsetOf(first);
    router.close();
    for (var worker : first) {
      worker.join(1000);
      assertThat(worker.isAlive()).isFalse();
    }
  }

  private org.matsim.freight.carriers.controller.CarrierStrategyManager manager(
      boolean zoneCaching, Network bikes, Carrier carrier, Map<String, TravelTime> timesByMode) {
    var config = ConfigUtils.createConfig();
    var scenario = ScenarioUtils.createMutableScenario(config);
    scenario.setNetwork(roads);
    scenario.addScenarioElement("carNetwork", roads);
    scenario.addScenarioElement("bikeNetwork", bikes);
    var carriers = CarriersUtils.addOrGetCarriers(scenario);
    carriers.addCarrier(carrier);
    var provider = new ReplanningStrategies(types, zoneCaching, 100, 8, 0);
    var costs =
        new ZoneBasedTransportCostsFactory(
            scenario, carriers, timesByMode, config, zoneCaching, 100);
    Guice.createInjector(
            new com.google.inject.AbstractModule() {
              @Override
              protected void configure() {
                bind(Network.class).toInstance(roads);
                bind(Scenario.class).toInstance(scenario);
                bind(LeastCostPathCalculatorFactory.class).toInstance(new SpeedyDijkstraFactory());
                bind(new TypeLiteral<Map<String, TravelTime>>() {}).toInstance(timesByMode);
                bind(VRPTransportCostsFactory.class).toInstance(costs);
              }
            })
        .injectMembers(provider);
    providers.add(provider);
    return provider.get();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void bikeModeSurvivesReplanning(boolean zoneCaching) {
    var bike = carrier("bike", "cargobike");
    bike.getAttributes().putAttribute("maxTourM", 400.0);
    var bikes = circuit("cargobike");
    TravelTime bikeTimes =
        (link, time, person, vehicle) -> {
          assertThat(vehicle.getType().getNetworkMode()).isEqualTo("cargobike");
          return 25;
        };
    var manager = manager(zoneCaching, bikes, bike, Map.of("car", times, "cargobike", bikeTimes));
    round(manager.getStrategies(null).get(2), 25, bike);
    checkTour(bike, "cargobike", 50);
    assertThat(bike.getSelectedPlan().getJspritScore()).isCloseTo(-11.7, within(1e-6));
    round(manager.getStrategies(null).get(1), 26, bike);
    checkTour(bike, "cargobike", 50);
  }

  @Test
  void rejectsBikeTourWhenReturnLegExceedsRange() {
    var bike = carrier("out-of-range", "cargobike");
    bike.getAttributes().putAttribute("maxTourM", 399.0);
    var original = bike.getSelectedPlan();
    var manager = manager(true, circuit("cargobike"), bike, Map.of("cargobike", times));
    var strategy = manager.getStrategies(null).get(2);
    assertThatThrownBy(() -> round(strategy, 25, bike)).hasStackTraceContaining("out-of-range");
    assertThat(bike.getAttributes().getAttribute("unassignedJobs")).isEqualTo(1);
    assertThat(bike.getSelectedPlan()).isSameAs(original);
    assertThat(bike.getAttributes().getAttribute("hadFirstReplanning")).isNull();
  }

  @Test
  void missingBikeTimesIdentifyTheCarrierAndMode() {
    var bike = carrier("missing-profile", "cargobike");
    assertThatThrownBy(() -> manager(true, circuit("cargobike"), bike, Map.of("car", times)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("missing-profile")
        .hasMessageContaining("cargobike");
  }

  @Test
  void noStrategyChangesTheFeederSelectionOrCreatesCopies() {
    var feeder = carrier("feeder", "car");
    round(router().createStrategy(), 25, feeder);
    var original = feeder.getSelectedPlan();
    original.setScore(-15.);
    feeder.getAttributes().removeAttribute("hadFirstReplanning");
    feeder.getAttributes().putAttribute("supplyStage", "microhub_feeder");
    var manager = manager(false, circuit("cargobike"), feeder, Map.of("car", times));
    for (var strategy : manager.getStrategies(null)) {
      round(strategy, 26, feeder);
      assertThat(feeder.getSelectedPlan()).isSameAs(original);
      assertThat(feeder.getPlans()).hasSize(2);
      assertThat(feeder.getAttributes().getAttribute("hadFirstReplanning")).isNull();
      checkTour(feeder, "car", 20);
    }
  }
}
