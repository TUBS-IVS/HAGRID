package hagrid.core.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.LeastCostPathCalculatorFactory;

class RoutingCacheRegressionTest {
  private static final Location START = Location.newInstance("from");
  private static final Location END = Location.newInstance("to");
  private static final VehicleImpl VAN = VehicleImpl.Builder.newInstance("van")
      .setStartLocation(START).build();

  private ZoneBasedTransportCosts.Builder network(LeastCostPathCalculatorFactory routers) {
    var network = NetworkUtils.createNetwork();
    var factory = network.getFactory();
    var a = factory.createNode(Id.createNodeId("a"), new Coord(0, 0));
    var b = factory.createNode(Id.createNodeId("b"), new Coord(10, 0));
    var c = factory.createNode(Id.createNodeId("c"), new Coord(20, 0));
    network.addNode(a);
    network.addNode(b);
    network.addNode(c);
    network.addLink(factory.createLink(Id.createLinkId("from"), a, b));
    network.addLink(factory.createLink(Id.createLinkId("to"), b, c));
    var builder = ZoneBasedTransportCosts.Builder.newInstance(network, List.of())
        .setRouterPoolSize(1).setTimeSliceWidth(100)
        .setThreadSafeLeastCostPathCalculatorFactory(routers);
    builder.addVehicleTypeSpecificCosts("default", 0, 1, 0);
    return builder;
  }

  private static LeastCostPathCalculator.Path path(double seconds) {
    return new LeastCostPathCalculator.Path(List.of(), List.of(), seconds, 0);
  }

  @Test
  void reusesOneCalculatorAcrossSuccessiveWorkersAndAfterAnException() throws Exception {
    var built = new AtomicInteger();
    var calls = new AtomicInteger();
    var costs = network((net, disutility, times) -> {
      built.incrementAndGet();
      return (from, to, time, person, vehicle) -> {
        if (calls.getAndIncrement() == 0) throw new IllegalStateException("test failure");
        return path(3);
      };
    }).build();
    assertThrows(IllegalStateException.class,
        () -> costs.getTransportTime(START, END, 0, null, VAN));
    var node = costs.getNetwork().getNodes().get(Id.createNodeId("b"));
    for (int i = 0; i < 3; i++) {
      try (var worker = Executors.newSingleThreadExecutor()) {
        var result = worker.submit(() ->
            costs.getRouter().calcLeastCostPath(node, node, 0, null, null)).get();
        assertEquals(3, result.travelTime);
      }
    }
    assertEquals(1, built.get());
  }

  @Test
  void isolatesNetworksAndProfilesEvenWithTheSameLinkAndVehicleIds() {
    var first = network((n, d, t) -> (from, to, time, person, v) -> path(4))
        .setTravelTime((link, time, person, vehicle) -> 1).build();
    var other = network((n, d, t) -> (from, to, time, person, v) -> path(9))
        .setTravelTime((link, time, person, vehicle) -> 1).build();
    assertEquals(5, first.getTransportTime(START, END, 310, null, VAN));
    assertEquals(10, other.getTransportTime(START, END, 310, null, VAN));
    assertEquals(5, first.getTransportTime(START, END, 310, null, VAN));
  }

  @Test
  void invalidationReadsTheNextTravelTimeProfile() {
    var seconds = new AtomicInteger(4);
    var costs = network((n, d, t) -> (from, to, time, person, v) -> path(seconds.get()))
        .setTravelTime((link, time, person, vehicle) -> 1).build();
    assertEquals(5, costs.getTransportTime(START, END, 1, null, VAN));
    seconds.set(14);
    assertEquals(5, costs.getTransportTime(START, END, 1, null, VAN));
    costs.clearTravelTimeCache();
    assertEquals(15, costs.getTransportTime(START, END, 1, null, VAN));
  }

  @Test
  void timeSliceHasTheSameValueRegardlessOfTheFirstRequest() {
    var costs = network((n, d, t) -> (from, to, time, person, v) -> path(time))
        .setTravelTime((link, time, person, vehicle) -> 1).build();
    assertEquals(201, costs.getTransportTime(START, END, 290, null, VAN));
    assertEquals(201, costs.getTransportTime(START, END, 205, null, VAN));
    assertEquals(101, costs.getTransportTime(START, END, 199, null, VAN));
  }
}
