package hagrid.hannover.demand;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.inject.Guice;
import hagrid.core.HagridConfig;
import hagrid.core.routing.ThreadingType;
import hagrid.hannover.HannoverPaths;
import hagrid.hannover.pipeline.ScenarioConfig;
import hagrid.core.util.Hub;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class WhiteLabelSupplyTest {
    private final Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
    private final CarrierVehicleTypes types = new CarrierVehicleTypes();
    private final Map<Id<Hub>, Hub> hubs = new LinkedHashMap<>();
    private final Carriers deliveries = new Carriers();
    private HagridConfig config;
    private com.google.inject.Injector injector;
    private SupplyCarrierGenerator generator;

    @BeforeEach
    void setup(@TempDir Path temp) throws Exception {
        String oldRoot = System.setProperty("hagrid.pipeline.root", temp.toString());
        try {
            config = new HagridConfig();
        } finally {
            if (oldRoot == null) {
                System.clearProperty("hagrid.pipeline.root");
            } else {
                System.setProperty("hagrid.pipeline.root", oldRoot);
            }
        }
        config.setConcept("white_label");
        config.setSimulationDate(LocalDate.of(2025, 5, 13));
        Files.createDirectories(config.io().carrierDir());
        var truck = VehicleUtils.createVehicleType(Id.create("ct_truck_heavy", VehicleType.class));
        truck.getCapacity().setOther(2000);
        truck.getCostInformation().setCostsPerMeter(1.0).setCostsPerSecond(0.0).setFixedCost(10.0);
        types.getVehicleTypes().put(truck.getId(), truck);
        scenario.addScenarioElement("carrierVehicleTypes", types);
        scenario.addScenarioElement("carFilteredNetwork", scenario.getNetwork());
        scenario.addScenarioElement("hubList", hubs);
        scenario.addScenarioElement("carriers", deliveries);
        var network = scenario.getNetwork();
        var factory = network.getFactory();
        var a = factory.createNode(Id.createNodeId("a"), new Coord(0, 0));
        var b = factory.createNode(Id.createNodeId("b"), new Coord(100, 0));
        network.addNode(a);
        network.addNode(b);
        for (String id : java.util.List.of("entry", "depot", "transfer", "outside")) {
            boolean reverse = id.equals("depot") || id.equals("outside");
            var link = factory.createLink(Id.createLinkId(id), reverse ? b : a, reverse ? a : b);
            link.setFreespeed(10);
            link.setLength(100);
            link.setCapacity(1000);
            link.setAllowedModes(java.util.Set.of("car"));
            network.addLink(link);
        }
        for (String direction : config.getSupplyLinkDirections().keySet()) {
            config.supply().setLinkDirection(direction, "entry");
        }
        injector = Guice.createInjector(binder -> {
            binder.bind(Scenario.class).toInstance(scenario);
            binder.bind(HagridConfig.class).toInstance(config);
        });
        generator = injector.getInstance(SupplyCarrierGenerator.class);
    }

    private Hub hub(String id, String operator, String link, int parcels) {
        Hub hub = new Hub(Id.create(id, Hub.class), operator, new Coord(50, 0));
        hub.setLink(Id.createLinkId(link));
        hubs.put(hub.getId(), hub);
        if (parcels > 0) {
            var delivery = CarriersUtils.createCarrier(Id.create("delivery_" + id, Carrier.class));
            delivery.getAttributes().putAttribute("hub", hub);
            delivery.getAttributes().putAttribute("hubId", id);
            delivery.getAttributes().putAttribute("provider", operator);
            hub.increaseAssignedSupplyDemand(parcels);
            CarriersUtils.addService(delivery, CarrierService.Builder.newInstance(
                    Id.create("drop_" + id, CarrierService.class), hub.getLink())
                    .setCapacityDemand(parcels).build());
            deliveries.addCarrier(delivery);
        }
        return hub;
    }

    @Test
    void depotUsesTheRoutableRoadInsteadOfTheCloserCycleway(@TempDir Path temp) throws Exception {
        var road = org.matsim.core.network.NetworkUtils.createNetwork();
        var factory = road.getFactory();
        var a = factory.createNode(Id.createNodeId("road-a"), new Coord(500000, 5800050));
        var b = factory.createNode(Id.createNodeId("road-b"), new Coord(500100, 5800050));
        road.addNode(a);
        road.addNode(b);
        road.addLink(factory.createLink(Id.createLinkId("road"), a, b));
        var scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
        scenario.addScenarioElement("carFilteredNetwork", road);
        var mixed = scenario.getNetwork();
        var c = mixed.getFactory().createNode(Id.createNodeId("cycle-a"), new Coord(500000, 5800000));
        var d = mixed.getFactory().createNode(Id.createNodeId("cycle-b"), new Coord(500100, 5800000));
        mixed.addNode(c);
        mixed.addNode(d);
        var cycleway = mixed.getFactory().createLink(Id.createLinkId("cycle"), c, d);
        cycleway.setAllowedModes(java.util.Set.of("cargobike"));
        mixed.addLink(cycleway);
        var csv = temp.resolve("hubs.csv");
        Files.writeString(csv, "header\n500050;5800000;DHL;Depot;ZB;Street;30159;South\n");
        var data = Guice.createInjector(binder -> {
            binder.bind(Scenario.class).toInstance(scenario);
            binder.bind(HagridConfig.class).toInstance(config);
        }).getInstance(LogisticsDataProcessor.class)
                .readDataFromFile(csv.toString(), LogisticsDataProcessor.DataType.HUB);
        assertThat(data.values()).singleElement().satisfies(h ->
                assertThat(h.getLink()).isEqualTo(Id.createLinkId("road")));
    }

    private Carriers generate() {
        generator.run();
        var supply = (Carriers) scenario.getScenarioElement("supply");
        assertThat(supply).isNotNull();
        return supply;
    }

    private static int to(Carriers carriers, String link) {
        return carriers.getCarriers().values().stream()
                .flatMap(carrier -> carrier.getServices().values().stream())
                .filter(service -> service.getServiceLinkId().equals(Id.createLinkId(link)))
                .mapToInt(CarrierService::getCapacityDemand).sum();
    }

    @Test
    void directSupplyUsesFinalDeliveryDemandOnceAndSurvivesXml() {
        Hub pooled = hub("dhl_1", "wl", "depot", 4100);
        pooled.setAssignedSupplyDemand(4200); // stale reservation before carrier consolidation
        var supply = generate();
        assertThat(to(supply, "depot")).isEqualTo(4100);
        assertThat(pooled.getAssignedSupplyDemand()).isEqualTo(4100);
        var parsed = new Carriers();
        new CarrierPlanXmlReader(parsed, types).readFile(
                new HannoverPaths(config.io()).supplyCarriersSplitUnrouted());
        assertThat(to(parsed, "depot")).isEqualTo(4100);
        assertThat(parsed.getCarriers().values()).allSatisfy(carrier -> {
            assertThat(carrier.getAttributes().getAttribute("provider")).isEqualTo("wl");
            assertThat(carrier.getAttributes().getAttribute("serviceDayOffset")).isEqualTo(-1);
            assertThat(carrier.getCarrierCapabilities().getCarrierVehicles()).hasSize(1);
            assertThat(carrier.getServices().values()).allSatisfy(
                    service -> assertThat(service.getCapacityDemand()).isBetween(1, 2000));
        });
    }

    @Test
    void baseCaseRetainsAndertenWithoutDuplicatingDemand() {
        config.setConcept("basecase");
        hub("dhl_hannover_anderten", "dhl", "transfer", 2);
        hub("dhl_1", "dhl", "depot", 15);
        hub("ups_1", "ups", "outside", 4);
        var supply = generate();
        assertThat(to(supply, "transfer")).isEqualTo(17);
        assertThat(to(supply, "depot")).isEqualTo(15);
        assertThat(to(supply, "outside")).isEqualTo(4);
        assertThat(supply.getCarriers().values()).allSatisfy(carrier -> {
            assertThat(carrier.getAttributes().getAttribute("serviceDayOffset")).isNull();
            assertThat(carrier.getCarrierCapabilities().getCarrierVehicles()).hasSize(2);
        });
    }

    @Test
    void optionalTransferOnlyMovesPooledParcelsAndChargesThemOnce() {
        var settings = ScenarioConfig.builder()
                .whiteLabel(true, "dhl", "amazon")
                .transshipmentHub("dhl_hannover_anderten")
                .transshipmentCostPerParcel(0.125)
                .build();
        config.setWhiteLabel(settings.getWhiteLabel("white_label"));
        hub("dhl_hannover_anderten", "wl", "transfer", 100);
        hub("amazon_garbsen", "wl", "depot", 4200);
        hub("ups_1", "ups", "outside", 23);
        var supply = generate();
        assertThat(to(supply, "transfer")).isEqualTo(4300);
        assertThat(to(supply, "depot")).isEqualTo(4200);
        assertThat(to(supply, "outside")).isEqualTo(23);
        var transfers = supply.getCarriers().values().stream()
                .filter(c -> "transfer".equals(c.getAttributes().getAttribute("supplyStage"))).toList();
        assertThat(transfers).hasSize(1);
        assertThat(transfers.getFirst().getCarrierCapabilities().getCarrierVehicles().values())
                .allSatisfy(v -> assertThat(v.getLinkId()).isEqualTo(Id.createLinkId("transfer")));
        var xml = new Carriers();
        new CarrierPlanXmlReader(xml, types).readFile(
                new HannoverPaths(config.io()).supplyCarriersSplitUnrouted());
        double cost = xml.getCarriers().values().stream()
                .flatMap(c -> c.getServices().values().stream())
                .mapToDouble(s -> Double.parseDouble(s.getAttributes().getAsMap()
                        .getOrDefault("transshipmentCostEur", "0").toString())).sum();
        assertThat(cost).isEqualTo(537.50);
    }

    @Test
    void directHandlingCostDoesNotCreateAnotherLeg() {
        var settings = ScenarioConfig.builder().whiteLabel(true, "dhl", "amazon")
                .transshipmentCostPerParcel(0.125).build();
        config.setWhiteLabel(settings.getWhiteLabel("white_label"));
        hub("amazon_garbsen", "wl", "depot", 80);
        var supply = generate();
        assertThat(supply.getCarriers()).hasSize(1);
        var carrier = supply.getCarriers().values().iterator().next();
        assertThat(carrier.getAttributes().getAttribute("supplyStage")).isEqualTo("inbound");
        var service = carrier.getServices().values().iterator().next();
        assertThat(service.getAttributes().getAttribute("transshipmentCostEur")).isEqualTo("10.000");
    }

    @Test
    void unrelatedDhlRetainsItsOwnGateway() {
        config.setWhiteLabel(hagrid.core.WhiteLabelConfig.selected("ups", "amazon"));
        hub("dhl_hannover_anderten", "dhl", "transfer", 0);
        hub("dhl_1", "dhl", "depot", 8);
        hub("ups_1", "wl", "outside", 14);
        var supply = generate();
        assertThat(to(supply, "transfer")).isEqualTo(8);
        assertThat(to(supply, "depot")).isEqualTo(8);
        assertThat(to(supply, "outside")).isEqualTo(14);
    }

    @Test
    void theMorningDeliveryWaveWaitsForTransferWithoutMovingTheAfternoonWave() {
        var van = VehicleUtils.createVehicleType(Id.create("ct_cep_size_m", VehicleType.class));
        types.getVehicleTypes().put(van.getId(), van);
        var factory = new CarrierVehicleFactory(types);
        var link = Id.createLinkId("depot");
        int readyAt = hagrid.core.WhiteLabelStage.DELIVERY.start();
        var morning = factory.createCEPVehicle(link, "depot", 6, 8 * 3600, "m", readyAt);
        var afternoon = factory.createCEPVehicle(link, "depot", 14, 8 * 3600, "m", readyAt);
        assertThat(morning.getEarliestStartTime()).isEqualTo(27900);
        assertThat(afternoon.getEarliestStartTime()).isGreaterThan(readyAt);
    }

    @Test
    void transferUsesTheFasterRoadButChargesTheDistanceActuallyDriven() {
        var network = scenario.getNetwork();
        var slow = network.getLinks().get(Id.createLinkId("entry"));
        var fast = network.getLinks().get(Id.createLinkId("transfer"));
        slow.setFreespeed(1);
        fast.setLength(300);
        var truck = types.getVehicleTypes().get(Id.create("ct_truck_heavy", VehicleType.class));
        truck.setMaximumVelocity(20);
        var vehicle = VehicleUtils.createVehicle(Id.createVehicleId("transfer"), truck);
        var costs = CarrierRouter.createTransferCosts(network, types);
        var path = costs.getRouter().calcLeastCostPath(
                slow.getFromNode(), slow.getToNode(), 21600, null, vehicle);
        assertThat(path.links).containsExactly(fast);
        assertThat(path.travelCost).isEqualTo(300);
        assertThat(path.travelTime).isEqualTo(31);
    }

    @Test
    void routesBothStagesWithJspritAndReadsBackTheSelectedPlans() {
        var settings = ScenarioConfig.builder().whiteLabel(true, "dhl", "amazon")
                .transshipmentHub("dhl_hannover_anderten").transshipmentCostPerParcel(0.10).build();
        config.setWhiteLabel(settings.getWhiteLabel("white_label"));
        hub("dhl_hannover_anderten", "wl", "transfer", 0);
        hub("amazon_garbsen", "wl", "depot", 120);
        var supply = generate();
        var network = scenario.getNetwork();
        var router = new Router(ThreadingType.COMPLETABLE_FUTURE, null, config, types);
        router.routeCarriers(supply, CarrierRouter.createNetworkCosts(network, types), network, "supply");
        new org.matsim.freight.carriers.CarrierPlanWriter(supply).write(config.io().supplyCarriersRouted());
        var parsed = new Carriers();
        new CarrierPlanXmlReader(parsed, types).readFile(config.io().supplyCarriersRouted());
        assertThat(parsed.getCarriers()).hasSize(2);
        assertThat(parsed.getCarriers().values()).allSatisfy(carrier -> {
            boolean inbound = "inbound".equals(carrier.getAttributes().getAttribute("supplyStage"));
            int start = inbound ? 20 * 3600 : 6 * 3600;
            int end = inbound ? 24 * 3600 : 7 * 3600 + 45 * 60;
            assertThat(carrier.getAttributes().getAttribute("serviceDayOffset")).isEqualTo(inbound ? -1 : 0);
            assertThat(carrier.getSelectedPlan().getScheduledTours()).singleElement().satisfies(tour -> {
                assertThat(tour.getDeparture()).isBetween((double) start, (double) end);
                assertThat(tour.getVehicle().getEarliestStartTime()).isEqualTo(start);
                assertThat(tour.getVehicle().getLatestEndTime()).isEqualTo(end);
            });
            assertThat(carrier.getServices().values()).allSatisfy(service -> {
                var window = service.getServiceStartTimeWindow();
                assertThat(window.getStart()).isEqualTo(start);
                assertThat(window.getEnd() + service.getServiceDuration()).isEqualTo(end);
            });
        });
        assertThat(to(parsed, "transfer")).isEqualTo(120);
        assertThat(to(parsed, "depot")).isEqualTo(120);
    }

    @Test
    void reserveShortensOnlyThePlannedTransferAndKeepsTheEveningInbound() {
        config.setWhiteLabel(new hagrid.core.WhiteLabelConfig(java.util.List.of("dhl", "amazon"),
                "dhl_hannover_anderten", 0));
        config.supply().setTransfer(new hagrid.core.WhiteLabelStage.TransferWindow("05:30", 10));
        hub("dhl_hannover_anderten", "wl", "transfer", 0);
        hub("amazon_garbsen", "wl", "depot", 120);
        var supply = generate();
        assertThat(supply.getCarriers()).hasSize(2);
        for (var carrier : supply.getCarriers().values()) {
            boolean inbound = "inbound".equals(carrier.getAttributes().getAttribute("supplyStage"));
            int start = inbound ? 72000 : 19800;
            int deadline = inbound ? 86400 : 27300;
            assertThat(carrier.getCarrierCapabilities().getCarrierVehicles().values())
                    .singleElement().satisfies(vehicle -> {
                        assertThat(vehicle.getEarliestStartTime()).isEqualTo(start);
                        assertThat(vehicle.getLatestEndTime()).isEqualTo(deadline);
                    });
            assertThat(carrier.getServices().values()).isNotEmpty().allSatisfy(service -> {
                assertThat(service.getServiceStartTimeWindow().getStart()).isEqualTo(start);
                assertThat(service.getServiceStartTimeWindow().getEnd() + service.getServiceDuration())
                        .isEqualTo(deadline);
            });
        }
    }

    @Test
    void aMissingTransferHubFailsBeforePublication() {
        var settings = ScenarioConfig.builder()
                .whiteLabel(true).transshipmentHub("missing").build();
        config.setWhiteLabel(settings.getWhiteLabel("white_label"));
        hub("ups_1", "wl", "outside", 4);
        assertThatThrownBy(generator::run).hasStackTraceContaining("missing");
        assertThat(scenario.getScenarioElement("supply")).isNull();
    }
}
