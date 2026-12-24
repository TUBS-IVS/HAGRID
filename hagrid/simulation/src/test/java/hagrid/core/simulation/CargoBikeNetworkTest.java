package hagrid.core.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.inject.Guice;
import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleTypeImpl;
import hagrid.core.CargoBikeConfig;
import hagrid.core.HagridConfig;
import hagrid.core.HagridPaths;
import hagrid.core.MicroHub;
import hagrid.core.MicroHubRule;
import hagrid.core.routing.ModeNetworks;
import hagrid.core.routing.RoutingSolutions;
import hagrid.core.routing.ThreadingType;
import hagrid.hannover.HannoverPaths;
import hagrid.hannover.demand.CarrierRouter;
import hagrid.hannover.demand.NetworkProcessor;
import hagrid.hannover.demand.Router;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.events.LinkEnterEvent;
import org.matsim.api.core.v01.events.handler.LinkEnterEventHandler;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkWriter;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.Controler;
import org.matsim.core.network.NetworkChangeEvent;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierCapabilities;
import org.matsim.freight.carriers.CarrierPlanWriter;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarrierVehicleTypeReader;
import org.matsim.freight.carriers.CarrierVehicleTypeWriter;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.controller.CarrierModule;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class CargoBikeNetworkTest {
  private static final String BIKE = "cargobike";
  private final CarrierVehicleTypes types = new CarrierVehicleTypes();
  @TempDir Path temp;

  private static void loop(Network network, String mode) {
    var factory = network.getFactory();
    for (int i = 0; i < 4; i++) {
      network.addNode(factory.createNode(Id.createNodeId(i), new Coord(i * 10, 0)));
    }
    for (int i = 0; i < 4; i++) {
      String id = i == 0 ? "home" : i == 2 ? "stop" : mode + i;
      var link =
          factory.createLink(
              Id.createLinkId(id),
              network.getNodes().get(Id.createNodeId(i)),
              network.getNodes().get(Id.createNodeId((i + 1) % 4)));
      link.setLength(i % 2 == 0 ? 40 : mode.equals("car") ? 60 : 180);
      link.setAllowedModes(Set.of(mode));
      link.setFreespeed(10);
      link.setCapacity(1000);
      network.addLink(link);
    }
  }

  private Carrier carrier(String mode) {
    var type = VehicleUtils.createVehicleType(Id.create(mode, VehicleType.class));
    type.setNetworkMode(mode);
    type.setMaximumVelocity(mode.equals("car") ? 10 : 5);
    type.getCapacity().setOther(23);
    type.getCostInformation().setCostsPerMeter(1.0).setCostsPerSecond(0.0).setFixedCost(5.0);
    types.getVehicleTypes().put(type.getId(), type);
    var carrier = CarriersUtils.createCarrier(Id.create(mode, Carrier.class));
    CarriersUtils.setCarrierMode(carrier, mode);
    carrier.getCarrierCapabilities().setFleetSize(CarrierCapabilities.FleetSize.FINITE);
    CarriersUtils.addCarrierVehicle(
        carrier,
        CarrierVehicle.Builder.newInstance(Id.createVehicleId(mode), Id.createLinkId("home"), type)
            .setEarliestStart(100)
            .setLatestEnd(1800)
            .build());
    CarriersUtils.addService(
        carrier,
        CarrierService.Builder.newInstance(
                Id.create("order-" + mode, CarrierService.class), Id.createLinkId("stop"))
            .setCapacityDemand(1)
            .setServiceDuration(30)
            .build());
    return carrier;
  }

  private Path write(Network bikes) {
    var path = temp.resolve("bikes.xml");
    new NetworkWriter(bikes).write(path.toString());
    return path;
  }

  private Scenario scenario() {
    var config = ConfigUtils.createConfig();
    config.network().setTimeVariantNetwork(true);
    config.global().setRandomSeed(42);
    config.controller().setLastIteration(0);
    config.controller().setDumpDataAtEnd(false);
    config.controller().setOutputDirectory(temp.resolve("output").toString());
    config.qsim().setEndTime(3600);
    var modes = Set.of("car", BIKE);
    config.qsim().setMainModes(modes);
    config.routing().setNetworkModes(modes);
    config.travelTimeCalculator().setAnalyzedModes(modes);
    config.travelTimeCalculator().setSeparateModes(true);
    config.scoring().getOrCreateModeParams(BIKE);
    var scenario = ScenarioUtils.createScenario(config);
    loop(scenario.getNetwork(), "car");
    return scenario;
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void routesBothModesOnlyWhenStepAHasABikeNetwork(boolean enabled) throws Exception {
    var before = (java.util.Properties) System.getProperties().clone();
    try {
      var bikes = NetworkUtils.createNetwork();
      loop(bikes, BIKE);
      System.setProperty("hagrid.pipeline.root", temp.toString());
      System.setProperty("hagrid.network.cargobike", write(bikes).toString());
      System.setProperty("hagrid.jsprit.seed", "42");
      System.clearProperty("hagrid.network.scenario");
      System.clearProperty("hagrid.router.cache.dir");
      var config = new HagridConfig();
      config.setSimulationDate(java.time.LocalDate.of(2025, 5, 13));
      config.routing().setJspritIterations(1);
      var access = new MicroHub.Access("home", null);
      var hub = new MicroHub("hub", 0, 0, access, access, 0, 1800, 5, 10, 0);
      var rule =
          new MicroHubRule(
              "chain",
              1,
              hub,
              "dhl",
              "source",
              Set.of("dhl"),
              Set.of("Hannover"),
              Set.of("B2C"),
              Set.of("home"),
              10,
              50,
              "m",
              1,
              1,
              0,
              30,
              60,
              100,
              1800,
              300,
              500);
      if (enabled) config.setCargoBike(new CargoBikeConfig(List.of(rule)));
      java.nio.file.Files.createDirectories(config.io().networkOutputDir());
      String roadFile = temp.resolve("roads.xml").toString();
      new NetworkWriter(scenario().getNetwork()).write(roadFile);
      config.paths().setNetwork(roadFile);
      var scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
      var injector =
          Guice.createInjector(
              binder -> {
                binder.bind(Scenario.class).toInstance(scenario);
                binder.bind(HagridConfig.class).toInstance(config);
              });
      injector.getInstance(NetworkProcessor.class).run();
      var delivery = new Carriers();
      delivery.addCarrier(carrier("car"));
      delivery.addCarrier(carrier(BIKE));
      scenario.addScenarioElement("carrierVehicleTypes", types);
      scenario.addScenarioElement("carriers", delivery);
      scenario.addScenarioElement("supply", new Carriers());
      var router = injector.getInstance(CarrierRouter.class);
      if (!enabled) {
        var error = assertThrows(IllegalStateException.class, router::run);
        assertTrue(error.getMessage().contains(BIKE), error::toString);
        return;
      }
      router.run();
      var loaded = new Carriers();
      new CarrierPlanXmlReader(loaded, types).readFile(config.io().deliveryCarriersRouted());
      assertEquals(2, loaded.getCarriers().size());
      loaded.getCarriers().values().forEach(CargoBikeNetworkTest::checkPlan);
    } finally {
      System.setProperties(before);
    }
  }

  @Test
  void bikeShortcutSurvivesJspritXmlAndQSim() {
    var bikes = NetworkUtils.createNetwork();
    loop(bikes, BIKE);
    var path = write(bikes);
    var networks = planning(path);
    var plans = new Carriers();
    var router = new Router(ThreadingType.FIXED_THREAD_POOL, null, null, types);
    for (String mode : List.of("car", BIKE)) {
      var carrier = carrier(mode);
      var group = new Carriers();
      group.addCarrier(carrier);
      var context = networks.forMode(ModeNetworks.modeOf(carrier));
      context.validate(carrier);
      router.routeCarriers(group, context.costs(), context.network(), "delivery");
      assertSame(context.costs(), context.costs());
      var other = Id.createLinkId(mode.equals(BIKE) ? "car1" : "cargobike1");
      assertFalse(context.serviceLinks().containsKey(other));
      checkPlan(carrier);
      plans.addCarrier(carrier);
    }
    String xml = temp.resolve("plans.xml").toString();
    new CarrierPlanWriter(plans).write(xml);
    String fleetXml = temp.resolve("vehicles.xml").toString();
    new CarrierVehicleTypeWriter(types).write(fleetXml);
    var scenario = scenario();
    var fleet = CarriersUtils.getOrAddCarrierVehicleTypes(scenario);
    new CarrierVehicleTypeReader(fleet).readFile(fleetXml);
    var loaded = CarriersUtils.addOrGetCarriers(scenario);
    new CarrierPlanXmlReader(loaded, fleet).readFile(xml);
    assertEquals(2, loaded.getCarriers().size());
    loaded.getCarriers().values().forEach(CargoBikeNetworkTest::checkPlan);
    HAGRIDScenarioBuilder.attachRoutingNetworks(scenario, path);
    assertEquals(6, scenario.getNetwork().getLinks().size());
    var events = new ArrayList<LinkEnterEvent>();
    var controler = new Controler(scenario);
    controler.addOverridingModule(new CarrierModule());
    controler.addOverridingModule(new HAGRIDSimulationModule(scenario, true, 0, 1, true, 100, 0));
    controler.getEvents().addHandler((LinkEnterEventHandler) events::add);
    controler.run();
    for (String mode : List.of("car", BIKE)) {
      var links =
          events.stream()
              .filter(event -> event.getVehicleId().toString().startsWith("freight_" + mode + "_"))
              .map(event -> event.getLinkId().toString())
              .toList();
      assertEquals(List.of(mode + 1, "stop", mode + 3, "home"), links);
    }
  }

  private ModeNetworks planning(Path path) {
    var scenario = scenario();
    scenario.addScenarioElement("carrierVehicleTypes", types);
    var road = scenario.getNetwork();
    return ModeNetworks.planning(scenario, road, road, path, CarrierRouter::createNetworkCosts);
  }

  private static void checkPlan(Carrier carrier) {
    var mode = CarriersUtils.getCarrierMode(carrier);
    var plan = carrier.getSelectedPlan();
    assertTrue(RoutingSolutions.coversAllJobs(carrier, plan));
    assertEquals(1, plan.getScheduledTours().size());
    var links = new ArrayList<String>();
    for (var element : plan.getScheduledTours().iterator().next().getTour().getTourElements()) {
      if (element instanceof Tour.Leg leg) {
        var route = (NetworkRoute) leg.getRoute();
        route.getLinkIds().forEach(id -> links.add(id.toString()));
      }
    }
    assertEquals(List.of(mode + 1, mode + 3), links);
  }

  @Test
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void bothStagesUseTheRequestedBikeFile() {
    String key = "hagrid.network.cargobike";
    var before = System.getProperty(key);
    try {
      String path = temp.resolve("custom.xml.gz").toString();
      System.setProperty(key, path);
      assertEquals(path, new HannoverPaths(new HagridPaths(temp)).cargobikeNetworkFile());
    } finally {
      if (before == null) System.clearProperty(key);
      else System.setProperty(key, before);
    }
  }

  @Test
  void rejectsAnUnreachableReturnDespiteCarShortcut() {
    var bikes = NetworkUtils.createNetwork();
    loop(bikes, BIKE);
    bikes.removeLink(Id.createLinkId("cargobike3"));
    var path = write(bikes);
    var bike = carrier(BIKE);
    var group = new Carriers();
    group.addCarrier(bike);
    var context = planning(path).forMode(BIKE);
    var router = new Router(ThreadingType.FIXED_THREAD_POOL, null, null, types);
    var costs = context.costs();
    var failure =
        assertThrows(
            RuntimeException.class,
            () -> router.routeCarriers(group, costs, context.network(), "delivery"));
    assertTrue(failure.toString().contains(BIKE), failure::toString);
  }

  @Test
  void rejectsMixedFleet() {
    var bike = carrier(BIKE);
    var van =
        carrier("car").getCarrierCapabilities().getCarrierVehicles().values().iterator().next();
    CarriersUtils.addCarrierVehicle(bike, van);
    assertThrows(IllegalArgumentException.class, () -> ModeNetworks.modeOf(bike));
  }

  @Test
  void preservesSharedCapacityAndRoadSpeedChanges() {
    var scenario = scenario();
    var road = scenario.getNetwork();
    var home = road.getLinks().get(Id.createLinkId("home"));
    var change = new NetworkChangeEvent(200);
    change.addLink(home);
    change.setFreespeedChange(
        new NetworkChangeEvent.ChangeValue(NetworkChangeEvent.ChangeType.ABSOLUTE_IN_SI_UNITS, 3));
    NetworkUtils.addNetworkChangeEvent(road, change);
    var bikes = NetworkUtils.createNetwork();
    loop(bikes, BIKE);
    CarriersUtils.addOrGetCarriers(scenario).addCarrier(carrier(BIKE));
    HAGRIDScenarioBuilder.attachRoutingNetworks(scenario, write(bikes));
    var networks = ModeNetworks.from(scenario);
    assertSame(home, networks.simulationNetwork().getLinks().get(home.getId()));
    assertEquals(Set.of("car", BIKE), home.getAllowedModes());
    assertEquals(1000, home.getCapacity());
    assertEquals(3, home.getFreespeed(201));
    var carLink = networks.forMode("car").network().getLinks().get(home.getId());
    assertEquals(3, carLink.getFreespeed(201));
  }

  @Test
  void changingBikeLinkSpeedInvalidatesTheNetworkIdAndLimitsTravelTime() {
    var bikes = NetworkUtils.createNetwork();
    loop(bikes, BIKE);
    var original = planning(write(bikes)).forMode(BIKE);
    bikes.getLinks().get(Id.createLinkId("cargobike1")).setFreespeed(3);
    var changed = planning(write(bikes)).forMode(BIKE);
    assertNotEquals(original.networkId(), changed.networkId());
    var bike = carrier(BIKE);
    var vehicle = bike.getCarrierCapabilities().getCarrierVehicles().values().iterator().next();
    var view = changed.costs().getTravelTime();
    var links = changed.network().getLinks();
    assertEquals(
        60, view.getLinkTravelTime(links.get(Id.createLinkId("cargobike1")), 0, null, vehicle));
    assertEquals(
        36, view.getLinkTravelTime(links.get(Id.createLinkId("cargobike3")), 0, null, vehicle));
    var home = Location.newInstance("home");
    var stop = Location.newInstance("stop");
    var jsprit =
        VehicleImpl.Builder.newInstance(BIKE)
            .setStartLocation(home)
            .setType(VehicleTypeImpl.Builder.newInstance(BIKE).setMaxVelocity(5).build())
            .build();
    assertEquals(68, changed.costs().getTransportTime(home, stop, 0, null, jsprit));
    assertEquals(44, changed.costs().getTransportTime(stop, home, 0, null, jsprit));
    assertEquals(220, changed.costs().getDistance(home, stop, 0, jsprit));
    assertEquals(220, changed.costs().getTransportCost(home, stop, 0, null, jsprit));
  }

  @Test
  void rejectsConflictingNode() {
    var bikes = NetworkUtils.createNetwork();
    loop(bikes, BIKE);
    bikes.getNodes().get(Id.createNodeId(1)).setCoord(new Coord(90, 50));
    var path = write(bikes);
    assertThrows(IllegalArgumentException.class, () -> planning(path));
  }

  @Test
  void cannotUseRoadsAsAnImplicitBikeNetwork() {
    var path = write(scenario().getNetwork());
    assertThrows(IllegalArgumentException.class, () -> planning(path));
  }

  @Test
  void rejectsConflictingSharedLink() {
    var scenario = scenario();
    CarriersUtils.addOrGetCarriers(scenario).addCarrier(carrier(BIKE));
    var bikes = NetworkUtils.createNetwork();
    loop(bikes, BIKE);
    bikes.getLinks().get(Id.createLinkId("stop")).setLength(400);
    var path = write(bikes);
    assertThrows(
        IllegalArgumentException.class,
        () -> HAGRIDScenarioBuilder.attachRoutingNetworks(scenario, path));
  }
}
