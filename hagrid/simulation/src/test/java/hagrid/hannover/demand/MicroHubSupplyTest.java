package hagrid.hannover.demand;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Guice;
import hagrid.core.CargoBikeConfig;
import hagrid.core.HagridConfig;
import hagrid.core.MicroHub;
import hagrid.core.MicroHubRule;
import hagrid.core.routing.ThreadingType;
import hagrid.core.util.Delivery;
import hagrid.core.util.Delivery.ParcelType;
import hagrid.core.util.Hub;
import hagrid.hannover.demand.AllocationPlan.Group;
import hagrid.hannover.pipeline.ScenarioConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierCapabilities.FleetSize;
import org.matsim.freight.carriers.CarrierPlanWriter;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class MicroHubSupplyTest {
  private final CarrierVehicleTypes types = new CarrierVehicleTypes();

  private VehicleType vehicle(String id, int capacity) {
    var type = VehicleUtils.createVehicleType(Id.create(id, VehicleType.class));
    type.getCapacity().setOther(capacity);
    type.getCostInformation().setCostsPerMeter(1.0).setCostsPerSecond(0.0).setFixedCost(10.0);
    type.setMaximumVelocity(12);
    types.getVehicleTypes().put(type.getId(), type);
    return type;
  }

  @Test
  void feederUsesConfiguredCapacityAndCostsWithoutChangingDeliveryVans() {
    var van = vehicle("ct_cep_size_l", 210);
    CarriersUtils.addSkill(van, "conventional");
    var feeder = MicroHubFeederGenerator.vehicleType(types, "160_l");

    assertThat(feeder.getCapacity().getOther()).isEqualTo(160);
    assertThat(feeder.getCostInformation().getFixedCosts()).isEqualTo(10);
    assertThat(feeder.getMaximumVelocity()).isEqualTo(12);
    assertThat(feeder.getNetworkMode()).isEqualTo("car");
    assertThat(types.getVehicleTypes().get(feeder.getId())).isSameAs(feeder);
    assertThat(CarriersUtils.getSkills(feeder)).containsExactly("supply");
    assertThat(van.getCapacity().getOther()).isEqualTo(210);
    assertThat(CarriersUtils.getSkills(van)).containsExactly("conventional");
    assertThat(MicroHubFeederGenerator.vehicleType(types, "l").getCapacity().getOther())
        .isEqualTo(210);
    assertThatThrownBy(() -> MicroHubFeederGenerator.vehicleType(types, "bike"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> MicroHubFeederGenerator.vehicleType(types, "m"))
        .hasMessageContaining("ct_cep_size_m");
  }

  private static final String GATEWAY = "dhl_hannover_anderten";
  private final Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
  private final Map<Id<Hub>, Hub> hubs = new LinkedHashMap<>();
  private final Carriers deliveries = new Carriers();
  private HagridConfig config;

  private void setup(Path temp) throws Exception {
    var old = System.setProperty("hagrid.pipeline.root", temp.toString());
    try {
      config = new HagridConfig();
    } finally {
      if (old == null) {
        System.clearProperty("hagrid.pipeline.root");
      } else {
        System.setProperty("hagrid.pipeline.root", old);
      }
    }
    config.setConcept("white_label");
    config.setSimulationDate(LocalDate.of(2025, 5, 13));
    config.setComparisonSeed(42L);
    var settings =
        ScenarioConfig.builder()
            .whiteLabel(true, "dhl", "amazon")
            .transshipmentHub(GATEWAY)
            .transshipmentCostPerParcel(0.125)
            .build();
    config.setWhiteLabel(settings.getWhiteLabel("white_label"));
    Files.createDirectories(config.io().carrierDir());
    vehicle("ct_truck_heavy", 2000);
    vehicle("ct_cep_size_l", 210);
    var network = scenario.getNetwork();
    var factory = network.getFactory();
    var a = factory.createNode(Id.createNodeId("a"), new Coord(0, 0));
    var b = factory.createNode(Id.createNodeId("b"), new Coord(100, 0));
    network.addNode(a);
    network.addNode(b);
    for (String id : List.of("entry", "gateway", "depot", "micro")) {
      boolean reverse = id.equals("gateway") || id.equals("micro");
      var link = factory.createLink(Id.createLinkId(id), reverse ? b : a, reverse ? a : b);
      link.setFreespeed(10);
      link.setLength(100);
      link.setCapacity(1000);
      link.setAllowedModes(Set.of("car"));
      network.addLink(link);
    }
    for (var direction : config.getSupplyLinkDirections().keySet()) {
      config.supply().setLinkDirection(direction, "entry");
    }
    scenario.addScenarioElement("carrierVehicleTypes", types);
    scenario.addScenarioElement("carFilteredNetwork", network);
    scenario.addScenarioElement("hubList", hubs);
    scenario.addScenarioElement("carriers", deliveries);
    scenario.addScenarioElement("microHubRoadLinks", Map.of("mh", Id.createLinkId("micro")));
  }

  private Hub hub(String id, String operator, String link) {
    var hub = new Hub(Id.create(id, Hub.class), operator, new Coord(50, 0));
    hub.setLink(Id.createLinkId(link));
    hubs.put(hub.getId(), hub);
    return hub;
  }

  private Carriers generate(AllocationPlan plan) {
    scenario.addScenarioElement("microHubAllocation", plan);
    Guice.createInjector(
            binder -> {
              binder.bind(Scenario.class).toInstance(scenario);
              binder.bind(HagridConfig.class).toInstance(config);
            })
        .getInstance(SupplyCarrierGenerator.class)
        .run();
    return (Carriers) scenario.getScenarioElement("supply");
  }

  private static int to(Carriers supply, String destination) {
    return supply.getCarriers().values().stream()
        .flatMap(carrier -> carrier.getServices().values().stream())
        .filter(
            service -> destination.equals(service.getAttributes().getAttribute("destinationHub")))
        .mapToInt(CarrierService::getCapacityDemand)
        .sum();
  }

  private static Delivery parcels(String operator, ParcelType segment, int count) {
    var parcels =
        IntStream.range(0, count)
            .mapToObj(
                i ->
                    new Delivery.Parcel(
                        segment + "-" + i, "wl".equals(operator) ? "dhl" : operator, 1.0))
            .toList();
    return Delivery.builder()
        .id(segment.name())
        .provider(operator)
        .postalCode("30159")
        .parcelType(segment)
        .build()
        .withParcels(parcels);
  }

  private AllocationPlan plan(String operator, String source) throws Exception {
    var access = new MicroHub.Access("micro", null);
    var hub = new MicroHub("mh", 0, 0, access, access, 21600, 64800, 60, 900, 0.1);
    var rule =
        new MicroHubRule(
            "am",
            1,
            hub,
            operator,
            source,
            Set.of("wl".equals(operator) ? "dhl" : operator),
            Set.of("Hannover"),
            Set.of("B2B", "B2C"),
            Set.of("home"),
            10,
            50,
            "20_l",
            2,
            2,
            27000,
            29700,
            33300,
            30600,
            57600,
            3000,
            16000);
    config.setCargoBike(new CargoBikeConfig(List.of(rule)));
    var van = parcels(operator, ParcelType.B2C, 70);
    deliveries.addCarrier(delivery("van", operator, "depot", van));
    var bike = parcels(operator, ParcelType.B2B, 30);
    var group = new Group(operator, source, "mh", "am");
    var decision = new AllocationPlan.Decision(group, Id.createLinkId("customer"), 20, null);
    var decisions = new LinkedHashMap<String, AllocationPlan.Decision>();
    bike.getParcels().forEach(p -> decisions.put(p.id(), decision));
    return new AllocationPlan(Map.of("original", List.of(van, bike)), decisions);
  }

  @Test
  void conventionalSourceReceivesParcelsOnPreviousEvening(@TempDir Path temp) throws Exception {
    setup(temp);
    config.setConcept("basecase");
    config.setWhiteLabel(hagrid.core.WhiteLabelConfig.OFF);
    hub("source", "ups", "gateway");
    hub("depot", "ups", "depot");
    var supply = generate(plan("ups", "source"));
    assertThat(to(supply, "source")).isEqualTo(30);
    assertThat(to(supply, "depot")).isEqualTo(70);
    var inbound =
        supply.getCarriers().values().stream()
            .filter(c -> "inbound".equals(c.getAttributes().getAttribute("supplyStage")))
            .toList();
    assertThat(inbound)
        .hasSize(2)
        .allSatisfy(
            c -> {
              var vehicles = c.getCarrierCapabilities().getCarrierVehicles().values();
              if ("source".equals(c.getAttributes().getAttribute("hubId"))) {
                assertThat(c.getAttributes().getAttribute("serviceDayOffset")).isEqualTo(-1);
                assertThat(vehicles)
                    .singleElement()
                    .satisfies(
                        v -> {
                          assertThat(v.getEarliestStartTime()).isEqualTo(72000);
                          assertThat(v.getLatestEndTime()).isEqualTo(86400);
                        });
              } else {
                assertThat(vehicles).hasSize(2);
              }
            });
  }

  private Carrier delivery(String id, String operator, String depot, Delivery delivery)
      throws Exception {
    var carrier = CarriersUtils.createCarrier(Id.create(id, Carrier.class));
    boolean bike = depot.equals("mh");
    String mode = bike ? "cargobike" : "car";
    CarriersUtils.setCarrierMode(carrier, mode);
    var type = vehicle("test_" + id, 100);
    type.setNetworkMode(mode);
    CarriersUtils.addCarrierVehicle(
        carrier,
        CarrierVehicle.Builder.newInstance(
                Id.createVehicleId(id), Id.createLinkId(bike ? "micro" : depot), type)
            .build());
    carrier.getAttributes().putAttribute("provider", operator);
    carrier.getAttributes().putAttribute("hubId", depot);
    var service =
        CarrierService.Builder.newInstance(
                Id.create(id, CarrierService.class), Id.createLinkId("customer"))
            .setCapacityDemand(delivery.getAmount())
            .build();
    service
        .getAttributes()
        .putAttribute("b2b", delivery.getParcelType() == ParcelType.B2B ? delivery.getAmount() : 0);
    service
        .getAttributes()
        .putAttribute("b2c", delivery.getParcelType() == ParcelType.B2C ? delivery.getAmount() : 0);
    var ids = delivery.getParcels().stream().map(Delivery.Parcel::id).toList();
    service.getAttributes().putAttribute("parcelIds", new ObjectMapper().writeValueAsString(ids));
    CarriersUtils.addService(carrier, service);
    return carrier;
  }

  private void checkSupply(String source, int transferCount) throws Exception {
    hub(GATEWAY, "wl", "gateway");
    hub("depot", "wl", "depot");
    var plan = plan("wl", source);
    var supply = generate(plan);
    assertThat(to(supply, GATEWAY)).isEqualTo(100);
    assertThat(to(supply, "depot")).isEqualTo(transferCount);
    assertThat(to(supply, "mh")).isEqualTo(30);
    deliveries.addCarrier(bike(source));
    ParcelFlowBalance.verify(deliveries, supply, plan);
    var carrier = feeder(supply);
    assertThat(carrier.getAttributes().getAttribute("sourceId")).isEqualTo(source);
    assertThat(carrier.getCarrierCapabilities().getFleetSize()).isEqualTo(FleetSize.FINITE);
    var home = Id.createLinkId(source.equals(GATEWAY) ? "gateway" : "depot");
    assertThat(carrier.getCarrierCapabilities().getCarrierVehicles().values())
        .hasSize(2)
        .allSatisfy(
            v -> {
              assertThat(v.getLinkId()).isEqualTo(home);
              assertThat(v.getEarliestStartTime())
                  .isEqualTo(source.equals(GATEWAY) ? 27000 : 27900);
              assertThat(v.getLatestEndTime()).isEqualTo(33300);
            });
    assertThat(carrier.getServices().values())
        .extracting(CarrierService::getCapacityDemand)
        .containsExactlyInAnyOrder(20, 10);
    double cost =
        supply.getCarriers().values().stream()
            .flatMap(c -> c.getServices().values().stream())
            .mapToDouble(
                s ->
                    Double.parseDouble(
                        s.getAttributes()
                            .getAsMap()
                            .getOrDefault("transshipmentCostEur", "0")
                            .toString()))
            .sum();
    double price = (double) carrier.getAttributes().getAttribute("handlingCostPerParcelEur");
    assertThat(cost + price * to(supply, "mh")).isEqualTo(15.50);
  }

  private static Carrier feeder(Carriers supply) {
    return supply.getCarriers().values().stream()
        .filter(c -> "microhub_feeder".equals(c.getAttributes().getAttribute("supplyStage")))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void directGatewayDoesNotDoubleSupply(@TempDir Path temp) throws Exception {
    setup(temp);
    checkSupply(GATEWAY, 70);
  }

  @Test
  void viaDepotFeedsFromThatDepot(@TempDir Path temp) throws Exception {
    setup(temp);
    checkSupply("depot", 100);
  }

  @Test
  void checksCombinedVanAndBikeDemandAgainstSourceLimit(@TempDir Path temp) throws Exception {
    setup(temp);
    hub(GATEWAY, "wl", "gateway");
    hub("depot", "wl", "depot").setCapacityLimit(99);
    var plan = plan("wl", "depot");
    assertThatThrownBy(() -> generate(plan))
        .hasStackTraceContaining("capacity")
        .hasStackTraceContaining("depot");
    assertThat(scenario.getScenarioElement("supply")).isNull();
  }

  @Test
  void splitConventionalInboundPreservesTransferDeadline(@TempDir Path temp) throws Exception {
    setup(temp);
    config.setConcept("basecase");
    config.setWhiteLabel(hagrid.core.WhiteLabelConfig.OFF);
    config.supply().setVehicleCapacity(25);
    hub(GATEWAY, "dhl", "gateway");
    hub("depot", "dhl", "depot");
    var plan = plan("dhl", "depot");
    var supply = generate(plan);
    assertThat(to(supply, GATEWAY)).isEqualTo(100);
    assertThat(to(supply, "depot")).isEqualTo(100);
    assertThat(to(supply, "mh")).isEqualTo(30);
    assertThat(supply.getCarriers().values())
        .allSatisfy(
            c -> {
              var stage = c.getAttributes().getAttribute("supplyStage");
              var vehicles = c.getCarrierCapabilities().getCarrierVehicles().values();
              if ("inbound".equals(stage)) {
                assertThat(c.getAttributes().getAttribute("serviceDayOffset")).isEqualTo(-1);
                assertThat(vehicles)
                    .singleElement()
                    .satisfies(v -> assertThat(v.getEarliestStartTime()).isEqualTo(72000));
              } else if ("transfer".equals(stage)) {
                assertThat(vehicles)
                    .singleElement()
                    .satisfies(v -> assertThat(v.getLatestEndTime()).isEqualTo(27900));
              } else {
                assertThat(vehicles)
                    .allSatisfy(v -> assertThat(v.getEarliestStartTime()).isEqualTo(27900));
              }
            });
  }

  @Test
  void rejectsOverfullFeederBeforePublication(@TempDir Path temp) throws Exception {
    setup(temp);
    hub(GATEWAY, "wl", "gateway");
    hub("depot", "wl", "depot");
    var plan = plan("wl", "depot");
    MicroHubFeederGenerator.vehicleType(types, "20_l").getCapacity().setOther(10);
    assertThatThrownBy(() -> generate(plan))
        .hasStackTraceContaining("capacity")
        .hasStackTraceContaining("mh");
    assertThat(scenario.getScenarioElement("supply")).isNull();
  }

  private Carrier bike(String source) throws Exception {
    var carrier = delivery("bike", "wl", "mh", parcels("wl", ParcelType.B2B, 30));
    var attributes = carrier.getAttributes();
    attributes.putAttribute("sourceId", source);
    attributes.putAttribute("destinationHub", "mh");
    attributes.putAttribute("operator", "wl");
    attributes.putAttribute("waveId", "am");
    return carrier;
  }

  private Carriers read(String file) {
    var parsed = new Carriers();
    new CarrierPlanXmlReader(parsed, types).readFile(file);
    return parsed;
  }

  @Test
  void verifiesFinalAssignmentsAndRejectsDuplicateAfterXml(@TempDir Path temp) throws Exception {
    setup(temp);
    hub(GATEWAY, "wl", "gateway");
    hub("depot", "wl", "depot");
    var plan = plan("wl", "depot");
    var supply = generate(plan);
    deliveries.addCarrier(bike("depot"));
    ParcelFlowBalance.verify(deliveries, supply, plan);

    var deliveryFile = temp.resolve("deliveries.xml").toString();
    new CarrierPlanWriter(deliveries).write(deliveryFile);
    var parsedDeliveries = read(deliveryFile);
    var network = scenario.getNetwork();
    config.routing().setJspritIterations(8);
    var router = new Router(ThreadingType.SINGLE_THREAD, null, config, types);
    router.routeCarriers(
        supply, CarrierRouter.createNetworkCosts(network, types), network, "supply");
    String file = config.io().supplyCarriersRouted();
    new CarrierPlanWriter(supply).write(file);
    var parsedSupply = read(file);
    var tours = feeder(parsedSupply).getSelectedPlan().getScheduledTours();
    assertThat(tours)
        .hasSize(2)
        .allSatisfy(
            tour -> {
              assertThat(tour.getDeparture()).isGreaterThanOrEqualTo(27900);
              assertThat(tour.getTour().getStartLinkId()).isEqualTo(Id.createLinkId("depot"));
              assertThat(tour.getTour().getEndLinkId()).isEqualTo(Id.createLinkId("depot"));
            });
    assertThat(tours).extracting(tour -> tour.getVehicle().getId()).doesNotHaveDuplicates();
    ParcelFlowBalance.verify(parsedDeliveries, parsedSupply, plan);

    var attrs =
        parsedDeliveries
            .getCarriers()
            .get(Id.create("bike", Carrier.class))
            .getServices()
            .values()
            .iterator()
            .next()
            .getAttributes();
    String ids = (String) attrs.getAttribute("parcelIds");
    attrs.putAttribute("parcelIds", ids.replace("B2B-0", "B2B-1"));
    assertThatThrownBy(() -> ParcelFlowBalance.verify(parsedDeliveries, parsedSupply, plan))
        .hasMessageContaining("B2B-1");
    attrs.putAttribute("parcelIds", ids);
    attrs.putAttribute("b2b", 29);
    attrs.putAttribute("b2c", 1);
    assertThatThrownBy(() -> ParcelFlowBalance.verify(parsedDeliveries, parsedSupply, plan))
        .hasMessageContaining("segment");
  }

  @Test
  void checksExactTransferAndFeederDestinations(@TempDir Path temp) throws Exception {
    setup(temp);
    hub(GATEWAY, "wl", "gateway");
    hub("depot", "wl", "depot");
    var plan = plan("wl", "depot");
    var supply = generate(plan);
    deliveries.addCarrier(bike("depot"));
    var carrier = feeder(supply);
    carrier.getAttributes().putAttribute("sourceId", GATEWAY);
    assertThatThrownBy(() -> ParcelFlowBalance.verify(deliveries, supply, plan))
        .hasMessageContaining("B2B");
    carrier.getAttributes().putAttribute("sourceId", "depot");
    supply.getCarriers().values().stream()
        .filter(c -> "transfer".equals(c.getAttributes().getAttribute("supplyStage")))
        .findFirst()
        .orElseThrow()
        .getServices()
        .values()
        .iterator()
        .next()
        .getAttributes()
        .putAttribute("destinationHub", "wrong");
    assertThatThrownBy(() -> ParcelFlowBalance.verify(deliveries, supply, plan))
        .hasMessageContaining("wrong");
  }

  @Test
  void demotedGroupIsSuppliedOnlyViaItsVanDepot(@TempDir Path temp) throws Exception {
    setup(temp);
    hub(GATEWAY, "wl", "gateway");
    hub("depot", "wl", "depot");
    var original = plan("wl", GATEWAY);
    var plan = original.demote(original.bikeGroups().keySet().iterator().next());
    deliveries.addCarrier(delivery("reserve", "wl", "depot", parcels("wl", ParcelType.B2B, 30)));
    var supply = generate(plan);
    assertThat(to(supply, GATEWAY)).isEqualTo(100);
    assertThat(to(supply, "depot")).isEqualTo(100);
    assertThat(to(supply, "mh")).isZero();
    ParcelFlowBalance.verify(deliveries, supply, plan);
    supply
        .getCarriers()
        .values()
        .removeIf(c -> "inbound".equals(c.getAttributes().getAttribute("supplyStage")));
    assertThatThrownBy(() -> ParcelFlowBalance.verify(deliveries, supply, plan))
        .hasMessageContaining("Missing inbound");
  }
}
