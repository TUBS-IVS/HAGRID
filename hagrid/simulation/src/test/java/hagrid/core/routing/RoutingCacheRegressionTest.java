package hagrid.core.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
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
  void linksInOneZoneKeepTheirOwnTravelTimesInEitherOrder() {
    var builder = network((network, disutility, time) ->
        (from, to, start, person, vehicle) -> path(200));
    var costs = builder.enableZoneBasedCaching(true).setZoneBasedEuclideanThreshold(1)
        .setTravelTime((link, time, person, vehicle) -> link.getLength() / 10).build();
    var net = costs.getNetwork();
    var near = net.getLinks().get(Id.createLinkId("to"));
    near.setLength(50);
    var far = net.getFactory().createLink(Id.createLinkId("far"), near.getFromNode(), near.getToNode());
    far.setLength(3050);
    net.addLink(far);
    for (var link : net.getLinks().values()) {
      link.getAttributes().putAttribute("zone", link.getId().toString().equals("from") ? 1 : 2);
    }
    Location other = Location.newInstance("far");
    assertEquals(205, costs.getTransportTime(START, END, 0, null, VAN));
    assertEquals(505, costs.getTransportTime(START, other, 0, null, VAN));
    costs.clearTravelTimeCache();
    assertEquals(505, costs.getTransportTime(START, other, 0, null, VAN));
    assertEquals(205, costs.getTransportTime(START, END, 0, null, VAN));
  }

  @Test
  void concurrentMissesComputeOnePathAndAllowRetryAfterFailure() throws Exception {
    var calls = new AtomicInteger();
    var costs = network((n, d, t) -> (from, to, time, person, vehicle) -> {
      if (calls.incrementAndGet() == 1) throw new IllegalStateException("temporary");
      LockSupport.parkNanos(50_000_000);
      return path(4);
    }).setRouterPoolSize(4).setTravelTime((l, t, p, v) -> 1).build();
    assertThrows(IllegalStateException.class, () -> costs.getTransportTime(START, END, 0, null, VAN));
    var barrier = new CyclicBarrier(4);
    try (var pool = Executors.newFixedThreadPool(4)) {
      var answers = new ArrayList<Future<Double>>();
      for (int i = 0; i < 4; i++) {
        answers.add(pool.submit(() -> {
          barrier.await(5, TimeUnit.SECONDS);
          return costs.getTransportTime(START, END, 0, null, VAN);
        }));
      }
      for (var answer : answers) assertEquals(5, answer.get(5, TimeUnit.SECONDS));
    }
    assertEquals(2, calls.get());
    var stats = costs.snapshotAndResetSummaryWindow();
    assertEquals(5, stats.totalRequests());
    assertEquals(2, stats.totalSearches());
    assertEquals(3, stats.totalHits() + stats.totalCoalesced());
    assertEquals(1, stats.totalMemoized());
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
