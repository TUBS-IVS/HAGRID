package hagrid.core.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import hagrid.core.Overtime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.events.CarrierServiceStartEvent;
import org.matsim.freight.carriers.events.CarrierTourEndEvent;
import org.matsim.freight.carriers.events.CarrierTourStartEvent;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class OvertimeScoringTest {
  private static final int HOUR = 3600;
  private final Carrier carrier = CarriersUtils.createCarrier(Id.create("dhl", Carrier.class));
  private final Id<Link> depot = Id.createLinkId("home");
  private final CarrierService service =
      CarrierService.Builder.newInstance(Id.create("s", CarrierService.class), depot)
          .setCapacityDemand(1)
          .build();
  private final Network network = NetworkUtils.createNetwork();
  private final ScoringFunctions factory = new ScoringFunctions(network, 0);

  OvertimeScoringTest() {
    var type = VehicleUtils.createVehicleType(Id.create("van", VehicleType.class));
    type.getCostInformation().setCostsPerSecond(20.0 / HOUR).setCostsPerMeter(0.01);
    CarriersUtils.addCarrierVehicle(
        carrier, CarrierVehicle.Builder.newInstance(Id.createVehicleId("v_1"), depot, type).build());
  }

  @Test
  void chargesOnlyPremiumThroughReturnForEachSimulationVehicle() throws Exception {
    new Overtime(Map.of("*", Map.of("*", new Overtime.Rule(7, 8, 9, 25, 50))))
        .attach(carrier, "dhl");
    var scoring = factory.createScoringFunction(carrier);
    var first = Id.createVehicleId("freight_dhl_veh_v_1_1");
    var second = Id.createVehicleId("freight_dhl_veh_v_1_2");
    var a = Id.create("a", Tour.class);
    var b = Id.create("b", Tour.class);
    var id = carrier.getId();
    scoring.handleEvent(new CarrierTourStartEvent(HOUR, id, depot, first, a));
    scoring.handleEvent(new CarrierServiceStartEvent(HOUR + 60, id, service, first));
    scoring.handleEvent(new CarrierTourStartEvent(2 * HOUR, id, depot, second, b));
    scoring.handleEvent(new CarrierServiceStartEvent(9 * HOUR, id, service, first));
    scoring.handleEvent(new CarrierTourEndEvent(10 * HOUR, id, depot, first, a));
    scoring.handleEvent(new CarrierTourEndEvent(12 * HOUR, id, depot, second, b));
    scoring.finish();

    // Nine hours incur EUR 5 + 10, ten hours incur EUR 5 + 20.
    assertEquals(-40, scoring.getScore(), 1e-8);
    var attributes = carrier.getAttributes();
    assertEquals(40, (double) attributes.getAttribute("costOvertime"), 1e-8);
    assertEquals(40, (double) attributes.getAttribute("costTotal"), 1e-8);
    assertEquals(5.0 * HOUR, attributes.getAttribute("overtimeSeconds"));
    assertEquals(1, attributes.getAttribute("overLimitTours"));
    var recorded = new com.fasterxml.jackson.databind.ObjectMapper()
        .readTree((String) attributes.getAttribute("overtimeByVehicle"));
    assertEquals(15, recorded.get(first.toString()).asDouble(), 1e-8);
    assertEquals(25, recorded.get(second.toString()).asDouble(), 1e-8);
  }

  @Test
  void chargesBaseTravelOnceAndOnlyTheOvertimePortionOfTheReturn() {
    new Overtime(Map.of("*", Map.of("*", new Overtime.Rule(7, 8, 9, 25, 50))))
        .attach(carrier, "dhl");
    var customer = Id.createLinkId("customer");
    var builder = network.getFactory();
    var a = builder.createNode(Id.createNodeId("a"), new Coord(0, 0));
    var b = builder.createNode(Id.createNodeId("b"), new Coord(100, 0));
    network.addNode(a);
    network.addNode(b);
    for (var link : List.of(builder.createLink(depot, a, b), builder.createLink(customer, b, a))) {
      link.setLength(100);
      network.addLink(link);
    }

    var scoring = factory.createScoringFunction(carrier);
    var vehicle = Id.createVehicleId("v_1");
    var tour = Id.create("return", Tour.class);
    var id = carrier.getId();
    double start = 8 * HOUR;
    scoring.handleEvent(new CarrierTourStartEvent(start, id, depot, vehicle, tour));
    double departure = start;
    for (var origin : List.of(depot, customer)) {
      boolean outbound = origin.equals(depot);
      var route = RouteUtils.createNetworkRoute(List.of(origin, outbound ? customer : depot));
      route.setVehicleId(vehicle);
      var leg = PopulationUtils.createLeg("car");
      leg.setRoute(route);
      leg.setDepartureTime(departure);
      leg.setTravelTime(outbound ? 6.5 * HOUR : HOUR);
      scoring.handleLeg(leg);
      departure += leg.getTravelTime().seconds();
    }
    scoring.handleEvent(new CarrierTourEndEvent(departure, id, depot, vehicle, tour));
    scoring.finish();

    // At EUR 20/h the last 30 minutes add 25% of EUR 10 to the two regular legs.
    var attributes = carrier.getAttributes();
    assertEquals(1800.0, attributes.getAttribute("overtimeSeconds"));
    assertEquals(0, attributes.getAttribute("overLimitTours"));
    assertEquals(150, (double) attributes.getAttribute("costTime"), 1e-8);
    assertEquals(4, (double) attributes.getAttribute("costDistance"), 1e-8);
    assertEquals(2.5, (double) attributes.getAttribute("costOvertime"), 1e-8);
    assertEquals(156.5, (double) attributes.getAttribute("costTotal"), 1e-8);
    assertEquals(-156.5, scoring.getScore(), 1e-8);
  }

  @Test
  void retainsOneFlatChargePerTourWithoutMatchingVehicleRule() {
    new Overtime(Map.of("*", Map.of("bike", new Overtime.Rule(7, 8, 9, 25, 50))))
        .attach(carrier, "dhl");
    var scoring = factory.createScoringFunction(carrier);
    var vehicle = Id.createVehicleId("v_1");
    var tour = Id.create("a", Tour.class);
    var id = carrier.getId();
    scoring.handleEvent(new CarrierTourStartEvent(0, id, depot, vehicle, tour));
    for (int hour : new int[] {1, 9, 10}) {
      scoring.handleEvent(new CarrierServiceStartEvent(hour * HOUR, id, service, vehicle));
    }
    scoring.handleEvent(new CarrierTourEndEvent(11 * HOUR, id, depot, vehicle, tour));
    scoring.finish();

    assertEquals(-5, scoring.getScore());
    assertEquals(5.0, carrier.getAttributes().getAttribute("costOvertime"));
    assertEquals(0.0, carrier.getAttributes().getAttribute("overtimeSeconds"));
    assertEquals(0, carrier.getAttributes().getAttribute("overLimitTours"));
  }
}
