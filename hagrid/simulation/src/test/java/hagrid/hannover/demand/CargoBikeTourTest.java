package hagrid.hannover.demand;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.inject.Guice;
import hagrid.core.CargoBikeConfig;
import hagrid.core.HagridConfig;
import hagrid.core.MicroHub;
import hagrid.core.MicroHubRule;
import hagrid.core.routing.ModeNetworks;
import hagrid.core.routing.RoutingSolutions;
import hagrid.core.routing.ThreadingType;
import hagrid.core.simulation.ConceptQSim;
import hagrid.core.util.Delivery;
import hagrid.core.util.HAGRIDSummary;
import hagrid.core.util.Hub;
import hagrid.hannover.BicycleSpeeds;
import hagrid.hannover.HannoverPaths;
import hagrid.hannover.pipeline.ScenarioExample;
import hagrid.hannover.pipeline.ScenarioFile;
import hagrid.hannover.pipeline.ScenarioFileLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.CarrierPlanWriter;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class CargoBikeTourTest {
  @TempDir Path temp;
  private final Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
  private final CarrierVehicleTypes types = new CarrierVehicleTypes();
  private final Map<Id<Hub>, Hub> hubs = new LinkedHashMap<>();
  private final Map<String, ArrayList<Delivery>> deliveries = new LinkedHashMap<>();
  private HagridConfig config;
  private com.google.inject.Injector injector;

  @BeforeEach
  void setup() throws Exception {
    String oldRoot = System.setProperty("hagrid.pipeline.root", temp.toString());
    try {
      config = new HagridConfig();
    } finally {
      if (oldRoot == null) System.clearProperty("hagrid.pipeline.root");
      else System.setProperty("hagrid.pipeline.root", oldRoot);
    }
    config.setConcept("basecase");
    config.setSimulationDate(LocalDate.of(2025, 5, 13));
    config.setComparisonSeed(42L);
    config.setCepVehicleSizes(List.of("2_l"));
    config.setProviderVehicleSizes("dhl", List.of("2_l"));
    config.setProviderDispatchHours("dhl", List.of(9));
    new HannoverPaths(config.io()).createOutputDirectories();
    type("ct_truck_heavy", 2000, "car");
    type("ct_cep_size_l", 160, "car");
    type("ct_cep_bike", 2, "cargobike");
    ring(scenario.getNetwork(), "car");
    var roads = NetworkUtils.createNetwork();
    ring(roads, "car");
    for (String direction : config.getSupplyLinkDirections().keySet()) {
      config.supply().setLinkDirection(direction, "car_2");
    }
    var hub = new Hub(Id.create("dhl_hannover_anderten", Hub.class), "dhl", new Coord(50, 0));
    hub.setLink(Id.createLinkId("car_0"));
    hubs.put(hub.getId(), hub);
    scenario.addScenarioElement("carrierVehicleTypes", types);
    scenario.addScenarioElement("carFilteredNetwork", roads);
    scenario.addScenarioElement("parcelServiceNetwork", roads);
    scenario.addScenarioElement("hubList", hubs);
    scenario.addScenarioElement("deliveries", deliveries);
    scenario.addScenarioElement(
        "summary", HAGRIDSummary.builder().totalDeliveries(1).totalParcels(3).build());
    var parcels =
        List.of(
            new Delivery.Parcel("a", "dhl", 1.0),
            new Delivery.Parcel("b", "dhl", 2.0),
            new Delivery.Parcel("c", "dhl", 12.0));
    var stop =
        Delivery.builder()
            .id("test")
            .postalCode("30159")
            .provider("dhl")
            .parcelType(Delivery.ParcelType.B2C)
            .stopType("home")
            .municipality("Hannover")
            .deliveryMode(Delivery.DeliveryMode.HOME)
            .coordinate(new Coord(50, 100))
            .build()
            .withParcels(parcels);
    deliveries.put("dhl_30159", new ArrayList<>(List.of(stop)));
    injector =
        Guice.createInjector(
            binder -> {
              binder.bind(Scenario.class).toInstance(scenario);
              binder.bind(HagridConfig.class).toInstance(config);
            });
  }

  private void type(String id, int capacity, String mode) {
    var type = VehicleUtils.createVehicleType(Id.create(id, VehicleType.class));
    type.getCapacity().setOther(capacity);
    type.setNetworkMode(mode);
    type.setMaximumVelocity(5);
    type.getCostInformation().setCostsPerMeter(0.01).setCostsPerSecond(0.01).setFixedCost(10.0);
    types.getVehicleTypes().put(type.getId(), type);
  }

  private static void ring(Network network, String mode) {
    var factory = network.getFactory();
    var points =
        List.of(new Coord(0, 0), new Coord(100, 0), new Coord(100, 100), new Coord(0, 100));
    for (int i = 0; i < 4; i++) {
      network.addNode(factory.createNode(Id.createNodeId(mode + i), points.get(i)));
    }
    for (int i = 0; i < 4; i++) {
      var link =
          factory.createLink(
              Id.createLinkId(mode + "_" + i),
              network.getNodes().get(Id.createNodeId(mode + i)),
              network.getNodes().get(Id.createNodeId(mode + (i + 1) % 4)));
      link.setFreespeed(10);
      link.setLength(100);
      link.setCapacity(1000);
      link.setAllowedModes(Set.of(mode));
      network.addLink(link);
    }
  }

  @Test
  void splittingVanStopsPreservesTheParcelIndicesAndBusinessSegment() throws Exception {
    injector.getInstance(CarrierGenerator.class).run();
    var vans = (Carriers) scenario.getScenarioElement("carriers");
    var ids = new ArrayList<String>();
    for (var service : vans.getCarriers().values().iterator().next().getServices().values()) {
      var data = service.getAttributes();
      assertThat(data.getAttribute("b2c")).isEqualTo(service.getCapacityDemand());
      assertThat(data.getAttribute("b2b")).isEqualTo(0);
      ids.addAll(
          List.of(
              new ObjectMapper()
                  .readValue(data.getAttribute("parcelIds").toString(), String[].class)));
    }
    assertThat(ids).containsExactlyInAnyOrder("a", "b", "c");
  }

  @Test
  void smallCarriersNeverMergeAcrossHubs() {
    var other = new Hub(Id.create("dhl_local", Hub.class), "dhl", new Coord(50, 100));
    other.setLink(Id.createLinkId("car_3"));
    hubs.put(other.getId(), other);
    var first = deliveries.remove("dhl_30159").getFirst();
    var parcels = first.getParcels();
    var second = first.withParcels(parcels.subList(1, 3));
    first = first.withParcels(List.of(parcels.getFirst()));
    first.setCoordinate(new Coord(50, 0));
    deliveries.put("dhl_30159", new ArrayList<>(List.of(first)));
    deliveries.put("dhl_30161", new ArrayList<>(List.of(second)));
    ((HAGRIDSummary) scenario.getScenarioElement("summary")).setTotalDeliveries(2);
    injector.getInstance(CarrierGenerator.class).run();
    var carriers = (Carriers) scenario.getScenarioElement("carriers");
    assertThat(carriers.getCarriers().values())
        .extracting(c -> c.getAttributes().getAttribute("hubId"))
        .containsExactlyInAnyOrder("dhl_hannover_anderten", "dhl_local");
  }

  private void enableBikes(String roadLink) {
    enableBikes(roadLink, 57600);
  }

  private void enableBikes(String roadLink, int returnBy) {
    var hub =
        new MicroHub(
            "mitte",
            50,
            0,
            new MicroHub.Access(roadLink, null),
            new MicroHub.Access(null, 5.0),
            21600,
            64800,
            10,
            900,
            0.1);
    var rule =
        new MicroHubRule(
            "wave",
            1,
            hub,
            config.isWhiteLabel() ? "wl" : "dhl",
            "dhl_hannover_anderten",
            Set.of("dhl"),
            Set.of("Hannover"),
            Set.of("B2C"),
            Set.of("home"),
            10,
            50,
            "160_l",
            1,
            1,
            27900,
            29700,
            33300,
            30600,
            returnBy,
            200,
            400);
    config.setCargoBike(new CargoBikeConfig(List.of(rule)));
    loadBikeNetwork();
  }

  private void loadBikeNetwork() {
    loadBikeNetwork(false);
  }

  private void loadBikeNetwork(boolean elevated) {
    var bikes = NetworkUtils.createNetwork();
    ring(bikes, "cargobike");
    if (elevated) {
      for (var node : bikes.getNodes().values()) {
        var xy = node.getCoord();
        node.setCoord(new Coord(xy.getX(), xy.getY(), xy.getY() * 0.05));
      }
      bikes.getLinks().values().forEach(link ->
          link.getAttributes().putAttribute("bikeClass", "path|asphalt|unknown"));
      BicycleSpeeds.apply(bikes, new ScenarioFile.Bicycle(15, true));
    }
    Path path = temp.resolve("bikes.xml");
    new NetworkWriter(bikes).write(path.toString());
    var roads = (Network) scenario.getScenarioElement("carFilteredNetwork");
    ModeNetworks.planning(scenario, roads, roads, path, CarrierRouter::createNetworkCosts);
  }

  @Test
  void wrongRoadLinkFailsBeforeFleetOrSupplyGeneration() {
    enableBikes("cargobike_0");
    var planning = injector.getInstance(MicroHubPlanning.class);
    assertThatThrownBy(() -> planning.prepare(true, true))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("mitte");
    assertThat(scenario.getScenarioElement("microHubAllocation")).isNull();
  }

  @Test
  void infeasibleWaveReturnsAllParcelsToTheVanWithoutAFeeder() {
    // One parcel can make the round trip, but the two-parcel service exceeds the shift.
    enableBikes("car_1", 30600 + 80 + config.getDurationPerParcel() * 60 + 1);
    var planning = injector.getInstance(MicroHubPlanning.class);
    planning.prepare(true, true);
    var plan = (AllocationPlan) scenario.getScenarioElement("microHubAllocation");
    assertThat(plan.bikeCount()).isZero();
    assertThat(plan.reserveCount()).isEqualTo(3);
    assertThat(plan.bikeParcelsBySource()).isEmpty();
    assertThat(plan.reserve())
        .extracting(AllocationPlan.Reserve::reason)
        .containsExactlyInAnyOrder(
            AllocationPlan.Reason.BIKE_PLAN_INFEASIBLE, AllocationPlan.Reason.PARCEL_WEIGHT);
    injector.getInstance(CarrierGenerator.class).run();
    injector.getInstance(SupplyCarrierGenerator.class).run();
    planning.finish();
    var supply = (Carriers) scenario.getScenarioElement("supply");
    assertThat(supply.getCarriers().values())
        .noneMatch(c -> "microhub_feeder".equals(c.getAttributes().getAttribute("supplyStage")));
  }

  @Test
  void completeBikeRoundTripSurvivesTheFinalJointRoutingAndXml() throws Exception {
    enableBikes("car_1");
    var planning = injector.getInstance(MicroHubPlanning.class);
    planning.prepare(true, true);
    var plan = (AllocationPlan) scenario.getScenarioElement("microHubAllocation");
    assertThat(plan.bikeCount()).isEqualTo(2);
    assertThat(plan.reserveCount()).isEqualTo(1);
    assertThat(plan.reserve().getFirst().reason()).isEqualTo(AllocationPlan.Reason.PARCEL_WEIGHT);
    injector.getInstance(CarrierGenerator.class).run();
    injector.getInstance(SupplyCarrierGenerator.class).run();
    planning.finish();
    var vansAndBikes = (Carriers) scenario.getScenarioElement("carriers");
    var supply = (Carriers) scenario.getScenarioElement("supply");
    var networks = ModeNetworks.from(scenario);
    new Router(ThreadingType.FIXED_THREAD_POOL, null, config, types)
        .routeDeliveryAndSupply(vansAndBikes, supply, networks);
    var file = temp.resolve("with-bikes.xml").toString();
    new CarrierPlanWriter(vansAndBikes).write(file);
    var parsed = new Carriers();
    new CarrierPlanXmlReader(parsed, types).readFile(file);
    assertThat(parsed.getCarriers()).hasSize(2);
    for (var carrier : parsed.getCarriers().values()) {
      var mode = ModeNetworks.modeOf(carrier);
      networks.forMode(mode).validate(carrier);
      assertThat(RoutingSolutions.coversAllJobs(carrier, carrier.getSelectedPlan())).isTrue();
      if ("cargobike".equals(mode)) {
        var tour = carrier.getSelectedPlan().getScheduledTours().iterator().next();
        assertThat(tour.getDeparture()).isGreaterThanOrEqualTo(30600);
        assertThat(tour.getVehicle().getLinkId().toString()).isEqualTo("cargobike_0");
        assertThat(carrier.getServices().values().iterator().next().getLocationLinkId().toString())
            .isEqualTo("cargobike_2");
      }
    }
    ParcelFlowBalance.verify(parsed, supply, plan);
    assertThat(Files.readString(config.io().summaryDir().resolve("microhub-allocation.json")))
        .contains("PARCEL_WEIGHT", "cargobike", "mitte");
  }

  private void checkUnroutedInputs() throws Exception {
    var files = new HannoverPaths(config.io());
    for (String file : List.of(files.deliveryCarriersUnrouted(), files.deliveryCarriersMerged())) {
      var input = new Carriers();
      new CarrierPlanXmlReader(input, types).readFile(file);
      var ids = new ArrayList<String>();
      for (var carrier : input.getCarriers().values()) {
        assertThat(carrier.getPlans()).isEmpty();
        for (var service : carrier.getServices().values()) {
          ids.addAll(
              List.of(
                  new ObjectMapper()
                      .readValue(
                          service.getAttributes().getAttribute("parcelIds").toString(),
                          String[].class)));
        }
      }
      assertThat(ids).as(file).containsExactlyInAnyOrder("a", "b", "c");
    }
  }

  @ParameterizedTest
  @CsvSource({"false,false", "true,false", "false,true", "true,true"})
  void sameParcelsAcrossFourConcepts(boolean pooled, boolean bikes) throws Exception {
    runConcept(pooled, bikes, 0);
  }

  @Test
  void profileWorksThroughMergeXmlAndQSimWithoutBikeTemplate() throws Exception {
    types.getVehicleTypes().remove(Id.create("ct_cep_bike", VehicleType.class));
    runConcept(true, true, 3);
    // At 15 km/h and 5% uphill the Contrib gives 3.125 m/s, i.e. 32 s on 100 m.
    var events = org.matsim.core.events.EventsUtils.createEventsManager();
    var link = Id.createLinkId("cargobike_1");
    var times = new ArrayList<Double>();
    events.addHandler((org.matsim.api.core.v01.events.handler.LinkEnterEventHandler) event -> {
      if (event.getLinkId().equals(link)) times.add(event.getTime());
    });
    events.addHandler((org.matsim.api.core.v01.events.handler.LinkLeaveEventHandler) event -> {
      if (event.getLinkId().equals(link)) times.add(event.getTime());
    });
    new org.matsim.core.events.MatsimEventsReader(events)
        .readFile(temp.resolve("qsim/ITERS/it.26/26.events.xml.gz").toString());
    assertThat(times).hasSize(2);
    assertThat(times.getLast() - times.getFirst()).isBetween(32.0, 33.0);
  }

  @Test
  void payloadRequiresTwoToursEvenWhenOneBikeHasEnoughParcelSlots() throws Exception {
    runConcept(true, true, 2);
  }

  @Test
  void retryUsesSameBikeAndVanAndNeverAddsAFurtherAttempt() throws Exception {
    config.setRecovery(new hagrid.core.DeliveryRecovery("retry", 1, 0, 60, 1800, 2, 60, Map.of()));
    runConcept(true, true, 0);
    var result = new ObjectMapper().readTree(temp.resolve("qsim/parcel-outcomes.json").toFile());
    assertThat(result.get("retryDelivered").asInt()).isEqualTo(3);
    assertThat(result.get("returned").asInt()).isZero();
    assertThat(result.get("extraStops").asInt()).isEqualTo(2);
  }

  @Test
  void aFailedRetryGoesBackToTheDepot() throws Exception {
    config.setRecovery(new hagrid.core.DeliveryRecovery("retry", 1, 1, 60, 1800, 2, 60, Map.of()));
    runConcept(true, true, 0, true);
    var result = new ObjectMapper().readTree(temp.resolve("qsim/parcel-outcomes.json").toFile());
    assertThat(result.get("retryDelivered").asInt()).isZero();
    assertThat(result.get("returned").asInt()).isEqualTo(3);
    assertThat(result.get("extraStops").asInt()).isEqualTo(2);
  }

  @Test
  void noExtraStopWhenTheServiceAloneExceedsTheBudget() throws Exception {
    config.setRecovery(new hagrid.core.DeliveryRecovery("retry", 1, 0, 60, 1, 2, 60, Map.of()));
    runConcept(true, true, 0, true);
    var result = new ObjectMapper().readTree(temp.resolve("qsim/parcel-outcomes.json").toFile());
    assertThat(result.get("returned").asInt()).isEqualTo(3);
    assertThat(result.get("extraStops").asInt()).isZero();
  }

  @Test
  void aFullShopDoesNotLoseParcels() throws Exception {
    config.setRecovery(new hagrid.core.DeliveryRecovery("shop", 1, 0, 0, 1800, 2, 60,
        Map.of("shop", new hagrid.core.DeliveryRecovery.Shop(
            Map.of("car", "car_3"), 0, 86400, 1))));
    runConcept(true, false, 0);
    var result = new ObjectMapper().readTree(temp.resolve("qsim/parcel-outcomes.json").toFile());
    assertThat(result.get("shopDelivered").asInt()).isEqualTo(1);
    assertThat(result.get("returned").asInt()).isEqualTo(2);
    assertThat(result.get("extraStops").asInt()).isOne();
  }

  @Test
  void shopReturnsCanUseOvertimeButMustRespectTheLimitFromActualDeparture() throws Exception {
    // Compressed thresholds exercise both tiers in a tiny network. A 30-minute
    // shop service alone would consume the entire shift after the regular stop.
    config.setOvertime(new hagrid.core.Overtime(Map.of("*", Map.of("*",
        new hagrid.core.Overtime.Rule(0.001, 0.002, 0.5, 25, 50, 20.0)))));
    config.setRecovery(new hagrid.core.DeliveryRecovery("shop", 1, 0, 0, 2400, 2, 1800,
        Map.of("shop", new hagrid.core.DeliveryRecovery.Shop(
            Map.of("car", "car_3"), 0, 86400, 3)), 1500));
    runConcept(true, true, 0, true);
    var result = new ObjectMapper().readTree(temp.resolve("qsim/parcel-outcomes.json").toFile());
    assertThat(result.get("shopDelivered").asInt()).isZero();
    assertThat(result.get("returned").asInt()).isEqualTo(3);
  }

  @Test
  void affordableShopReturnUsesOvertimeOnBothDeliveryVehicles() throws Exception {
    config.setOvertime(new hagrid.core.Overtime(Map.of("*", Map.of("*",
        new hagrid.core.Overtime.Rule(0.001, 0.002, 0.5, 25, 50, 20.0)))));
    assertSharedShopVisit();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {0, 30})
  void onlyTheShopBufferAllowsTheLongHandover(int minutes) throws Exception {
    // Regular trips fit in 15 minutes. A 20-minute handover requires the buffer.
    config.setOvertime(new hagrid.core.Overtime(Map.of("*", Map.of("*",
        new hagrid.core.Overtime.Rule(0.25, 0.5, 1, 25, 50, 20.0, minutes))), false));
    config.setRecovery(new hagrid.core.DeliveryRecovery("shop", 1, 0, 0, 1800, 2, 1200,
        Map.of("shop", new hagrid.core.DeliveryRecovery.Shop(
            Map.of("car", "car_3"), 0, 86400, 3)), 1500));
    runConcept(true, true, 0, true);
    var result = new ObjectMapper().readTree(temp.resolve("qsim/parcel-outcomes.json").toFile());
    assertThat(result.get("shopDelivered").asInt()).isEqualTo(minutes == 0 ? 0 : 3);
    assertThat(result.get("returned").asInt()).isEqualTo(minutes == 0 ? 3 : 0);
  }

  @Test
  void failedHomeParcelsShareOneShopVisitPerVehicle() throws Exception {
    assertSharedShopVisit();
  }

  private void assertSharedShopVisit() throws Exception {
    config.setRecovery(new hagrid.core.DeliveryRecovery("shop", 1, 0, 0, 1800, 2, 60,
        Map.of("shop", new hagrid.core.DeliveryRecovery.Shop(
            Map.of("car", "car_3"), 0, 86400, 3)), 1500));
    runConcept(true, true, 0, true);
    var result = new ObjectMapper().readTree(temp.resolve("qsim/parcel-outcomes.json").toFile());
    assertThat(result.get("parcels").asInt()).isEqualTo(3);
    assertThat(result.get("shopDelivered").asInt()).isEqualTo(3);
    assertThat(result.get("returned").asInt()).isZero();
    assertThat(result.get("extraStops").asInt()).isEqualTo(2);
  }

  @Test
  void providerWithoutShopAccessReturnsToDepotEvenOnPooledTour() throws Exception {
    var contract = new hagrid.core.DeliveryRecovery.ProviderRule(
        List.of("shop"), true, 3, 1500, 900, 600, 120, 10, 1.0);
    config.setRecovery(new hagrid.core.DeliveryRecovery("shop", 1, 0, 0, 900, 2, 120,
        Map.of("shop", new hagrid.core.DeliveryRecovery.Shop(
            Map.of("car", "car_3"), 0, 86400, 50, Map.of("test", 800))),
        null, Map.of("dhl", contract)));
    runConcept(true, true, 0, true);
    var result = new ObjectMapper().readTree(temp.resolve("qsim/parcel-outcomes.json").toFile());
    assertThat(result.get("shopDelivered").asInt()).isEqualTo(2);
    assertThat(result.get("returned").asInt()).isOne();
    assertThat(result.get("extraStops").asInt()).isOne();
  }

  @ParameterizedTest
  @CsvSource({
      "3_l, 1, true, 1, 86400, 0, 3, 2",
      "3_l, 1, true, 3, 86400, 0, 1, 1",
      "3_l, 1, false, 1, 86400, 0, 1, 1",
      "3_l, 1, true, 3, 1, 0, 3, 1",
      "3_l, 1, true, 1, 86400, 86400, 0, 0",
      "2_l, 2, true, 3, 1, 0, 3, 2"
  })
  void providerFallbackRespectsCapacityClosingTimeMinimumAndShift(
      String vanSize, int tours, boolean fallback, int minimum, int closing, int reserve,
      int accepted, int stops)
      throws Exception {
    var contract = new hagrid.core.DeliveryRecovery.ProviderRule(
        List.of("primary", "backup"), fallback, minimum, 1500, 900, reserve, 120, 10, null);
    var primary = new hagrid.core.DeliveryRecovery.Shop(
        Map.of("car", "car_3"), 0, closing, 1, Map.of("test", 100));
    var backup = new hagrid.core.DeliveryRecovery.Shop(
        Map.of("car", "car_1"), 0, 86400, 50, Map.of("test", 500));
    config.setRecovery(new hagrid.core.DeliveryRecovery("shop", 1, 0, 0, 900, 2, 120,
        Map.of("primary", primary, "backup", backup), null,
        Map.of("dhl", contract, "hermes", contract)));
    runConcept(true, false, 0, false, vanSize);
    var plans = new ObjectMapper().readTree(temp.resolve("qsim/shop-plans.json").toFile());
    assertThat(plans.size()).isEqualTo(tours);
    var result = new ObjectMapper().readTree(temp.resolve("qsim/parcel-outcomes.json").toFile());
    assertThat(result.get("shopDelivered").asInt()).isEqualTo(accepted);
    assertThat(result.get("returned").asInt()).isEqualTo(3 - accepted);
    assertThat(result.get("extraStops").asInt()).isEqualTo(stops);
  }

  @Test
  void roadHubRunsWithNamedCooperationAndNoBikeGraph() throws Exception {
    runConcept(true, true, 0, true);
    assertThat(Files.isRegularFile(temp.resolve("qsim/microhub-timing.json"))).isTrue();
    var report = new ObjectMapper().readTree(
        config.io().summaryDir().resolve("microhub-allocation.json").toFile());
    assertThat(report.path("hubVanParcels").asInt()).isEqualTo(2);
    assertThat(report.path("bikeParcels").asInt()).isZero();
  }

  private void runConcept(boolean pooled, boolean bikes, int payloadKg) throws Exception {
    runConcept(pooled, bikes, payloadKg, false);
  }

  private void runConcept(boolean pooled, boolean bikes, int payloadKg, boolean roadHub)
      throws Exception {
    runConcept(pooled, bikes, payloadKg, roadHub, "2_l");
  }

  private void runConcept(boolean pooled, boolean bikes, int payloadKg, boolean roadHub,
      String vanSize) throws Exception {
    boolean profiled = payloadKg > 0;
    var json = new ObjectMapper().readTree(ScenarioExample.read());
    if (profiled) {
      ((ObjectNode) json).putObject("bikeProfiles").putObject("city")
          .put("parcels", 40).put("payloadKg", payloadKg).put("lengthM", 2.7).put("maxSpeedKmh", 25)
          .put("serviceSecondsPerStop", 120).put("serviceSecondsPerParcel", 5)
          .put("fixedEurPerDay", 15).put("eurPerHour", 20).put("eurPerKm", 0.04);
      ((ObjectNode) json.at("/chains/bike_mitte/stages/1")).put("bikeProfile", "city");
      ((ObjectNode) json.at("/sites/mh_mitte")).put("unloadSecondsPerParcel", 5);
    }
    var active = (ArrayNode) json.at("/run/activeVariants");
    active.removeAll().add("baseline").add("white_label").add("cargo_bike").add("combined");
    var site = json.at("/sites/mh_mitte");
    var location = (ObjectNode) site.get("location");
    location.put("x", 50).put("y", 0);
    var roadAccess = (ObjectNode) site.at("/access/car");
    roadAccess.removeAll().put("linkId", "car_1");
    if (roadHub) {
      var doc = (ObjectNode) json;
      doc.put("schemaVersion", 2);
      doc.putObject("cooperations").set("alliance", doc.remove("whiteLabel"));
      doc.withObject("/variants").forEach(v -> {
        var groups = ((ObjectNode) v).putArray("activeCooperations");
        if (((ObjectNode) v).remove("whiteLabel").asBoolean()) groups.add("alliance");
      });
      ((ObjectNode) site.get("access")).remove("cargobike");
      ((ObjectNode) doc.at("/chains/bike_mitte/stages/1"))
          .put("mode", "car").put("vehicleSize", "electricVan").put("vehicleProfile", "ev2");
      doc.putObject("vehicleProfiles").putObject("ev2")
          .put("parcels", 2).put("payloadKg", 100).put("lengthM", 5.5).put("maxSpeedKmh", 30)
          .put("serviceSecondsPerStop", 120).put("serviceSecondsPerParcel", 0)
          .put("fixedEurPerDay", 30).put("eurPerHour", 20).put("eurPerKm", 0.15);
      if (config.recovery() != null) {
        doc.putObject("destinationRules").set("failed", new ObjectMapper().valueToTree(config.recovery()));
        ((ObjectNode) doc.at("/variants/combined")).putArray("activeDestinationRules").add("failed");
      }
    }
    var file = Files.writeString(temp.resolve("scenario.json"), json.toString());
    var variants = ScenarioFileLoader.resolve(ScenarioFileLoader.read(file)).scenarios();
    var variant = variants.get((pooled ? 1 : 0) + (bikes ? 2 : 0));
    assertThat(RegionalNetwork.settings(file).roadBufferKm()).isEqualTo(10);
    if (roadHub) {
      assertThat(variant.recovery()).isEqualTo(config.recovery());
      config.setRecovery(variant.recovery());
    }
    var concept = variant.getConcepts().getFirst();
    config.setConcept(concept);
    config.setWhiteLabel(variant.getWhiteLabel(concept));
    config.setComparisonSeed(variant.comparisonSeed());
    config.setCargoBike(variant.cargoBike());
    config.setTag(variant.getTag());
    config.setSimulationDate(variant.getDates().getFirst());
    config.routing().setJspritIterations(variant.getPipelineSettings().getJspritIterations());
    new HannoverPaths(config.io()).createOutputDirectories();
    assertThat(config.cargoBike().enabled()).isEqualTo(bikes);
    assertThat(config.isWhiteLabel()).isEqualTo(pooled);
    var stop = deliveries.remove("dhl_30159").getFirst();
    var all = new ArrayList<>(stop.getParcels());
    all.set(2, new Delivery.Parcel("c", "hermes", 12));
    var second =
        new Hub(
            Id.create("hermes_langenhagen", Hub.class),
            pooled ? "wl" : "hermes",
            new Coord(50, 100));
    second.setLink(Id.createLinkId("car_3"));
    hubs.put(second.getId(), second);
    if (pooled) {
      hubs.get(Id.create("dhl_hannover_anderten", Hub.class)).setProvider("wl");
      stop.setProvider("wl");
      deliveries.put("wl_30159", new ArrayList<>(List.of(stop.withParcels(all))));
    } else {
      deliveries.put("dhl_30159", new ArrayList<>(List.of(stop.withParcels(all.subList(0, 2)))));
      var hermes = stop.withParcels(List.of(all.getLast()));
      hermes.setProvider("hermes");
      hermes.setId("hermes");
      deliveries.put("hermes_30159", new ArrayList<>(List.of(hermes)));
      ((HAGRIDSummary) scenario.getScenarioElement("summary")).setTotalDeliveries(2);
    }
    for (String provider : List.of("wl", "dhl", "hermes")) {
      config.setProviderVehicleSizes(provider, List.of(vanSize));
      config.setProviderDispatchHours(provider, List.of(9));
    }
    if (bikes && !roadHub) loadBikeNetwork(profiled);
    if (!bikes || roadHub) {
      config.network().setScenarioFile(file);
      var roads = (Network) scenario.getScenarioElement("carFilteredNetwork");
      ModeNetworks.planningOnNetworks(
          scenario, roads, roads, null, CarrierRouter::createNetworkCosts);
    }
    var planning = injector.getInstance(MicroHubPlanning.class);
    planning.prepare(true, true);
    injector.getInstance(CarrierGenerator.class).run();
    injector.getInstance(SupplyCarrierGenerator.class).run();
    var merger = injector.getInstance(CarrierServiceMerger.class);
    merger.setFullMerge(true);
    merger.run();
    checkUnroutedInputs();
    if (bikes) {
      var plan = (AllocationPlan) scenario.getScenarioElement("microHubAllocation");
      assertThat(plan.bikeCount()).isEqualTo(2);
      assertThat(plan.reserveCount()).isOne();
      assertThat(plan.reserve().getFirst().reason()).isEqualTo(AllocationPlan.Reason.PARCEL_WEIGHT);
    }
    planning.finish();
    injector.getInstance(CarrierRouter.class).run();
    var carriers = (Carriers) scenario.getScenarioElement("carriers");
    var ids = new ArrayList<String>();
    int onBikes = 0;
    for (var carrier : carriers.getCarriers().values()) {
      assertThat(RoutingSolutions.coversAllJobs(carrier, carrier.getSelectedPlan())).isTrue();
      for (var service : carrier.getServices().values()) {
        ids.addAll(
            List.of(
                new ObjectMapper()
                    .readValue(
                        service.getAttributes().getAttribute("parcelIds").toString(),
                        String[].class)));
        if ("cargobike".equals(ModeNetworks.modeOf(carrier)))
          onBikes += service.getCapacityDemand();
      }
    }
    assertThat(ids).containsExactlyInAnyOrder("a", "b", "c");
    assertThat(onBikes).isEqualTo(bikes && !roadHub ? 2 : 0);
    if (roadHub) {
      assertThat(carriers.getCarriers().values().stream()
          .flatMap(carrier -> carrier.getCarrierCapabilities().getCarrierVehicles().values().stream())
          .map(vehicle -> vehicle.getType()))
          .anySatisfy(type -> {
            assertThat(type.getEngineInformation().getAttributes().getAttribute("fuelType"))
                .isEqualTo("electricity");
            assertThat(type.getCostInformation().getFixedCosts()).isEqualTo(30);
          });
    }
    if (profiled) {
      var bike = carriers.getCarriers().values().stream()
          .filter(c -> "cargobike".equals(ModeNetworks.modeOf(c))).findFirst().orElseThrow();
      var type = bike.getCarrierCapabilities().getCarrierVehicles().values().iterator().next().getType();
      assertThat(type.getLength()).isEqualTo(2.7);
      assertThat(type.getMaximumVelocity()).isEqualTo(25.0 / 3.6);
      assertThat(type.getCapacity().getOther().intValue()).isEqualTo(40);
      assertThat(type.getCostInformation().getFixedCosts()).isEqualTo(15.0);
      if (payloadKg == 2) {
        assertThat(bike.getSelectedPlan().getScheduledTours()).hasSize(2);
        assertThat(bike.getServices().values())
            .extracting(hagrid.core.routing.BikePayload::kg).containsExactlyInAnyOrder(1.0, 2.0);
      } else {
        assertThat(bike.getServices().values()).singleElement().satisfies(service -> {
          assertThat(service.getServiceDuration()).isEqualTo(130);
          assertThat(service.getAttributes().getAttribute("cargoKg")).isEqualTo(3.0);
        });
      }
    }
    var road = (Network) scenario.getScenarioElement("carFilteredNetwork");
    ConceptQSim.run(config, temp, types, road, bikes && !roadHub ? temp.resolve("bikes.xml") : null);
  }
}
