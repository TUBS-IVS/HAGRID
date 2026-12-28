package hagrid.hannover.demand;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hagrid.core.HagridConfig;
import hagrid.core.routing.CarrierRoutingStatusLogger;
import hagrid.core.routing.HAGRIDRouterUtils;
import hagrid.core.routing.RoutingSolutions;
import hagrid.core.routing.ThreadingType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.speedy.SpeedyALT;
import org.matsim.core.router.speedy.SpeedyDijkstraFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierCapabilities;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.jsprit.NetworkBasedTransportCosts;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class ParallelRoutingTest {
  private final Network network = NetworkUtils.createNetwork();
  private final CarrierVehicleTypes types = new CarrierVehicleTypes();
  private final VehicleType van = VehicleUtils.createVehicleType(Id.create("van", VehicleType.class));

  @BeforeEach
  void setUp() {
    var factory = network.getFactory();
    var a = factory.createNode(Id.createNodeId("a"), new Coord(0, 0));
    var b = factory.createNode(Id.createNodeId("b"), new Coord(100, 0));
    network.addNode(a);
    network.addNode(b);
    for (var link : List.of(factory.createLink(Id.createLinkId("depot"), a, b),
        factory.createLink(Id.createLinkId("stop"), b, a))) {
      link.setLength(100);
      link.setFreespeed(10);
      link.setCapacity(1000);
      network.addLink(link);
    }
    van.getCapacity().setOther(10);
    van.setNetworkMode("car");
    van.getCostInformation().setCostsPerMeter(1.0).setCostsPerSecond(0.0).setFixedCost(10.0);
    types.getVehicleTypes().put(van.getId(), van);
  }

  @Test
  void concurrentRoutersShareLandmarksButNotSearchState() throws Exception {
    var costs = CarrierRouter.createNetworkCosts(network, types);
    var barrier = new CyclicBarrier(2);
    Callable<LeastCostPathCalculator> acquire = () -> {
      barrier.await(10, TimeUnit.SECONDS);
      return costs.getRouter();
    };
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first = pool.submit(acquire);
      var second = pool.submit(acquire);
      var left = first.get(20, TimeUnit.SECONDS);
      var right = second.get(20, TimeUnit.SECONDS);
      assertNotSame(left, right);
      // MATSim 2025 exposes no public accessor for its precomputed landmark data.
      var landmarks = SpeedyALT.class.getDeclaredField("astarData");
      landmarks.setAccessible(true);
      assertSame(landmarks.get(left), landmarks.get(right));
      var otherRun = CarrierRouter.createNetworkCosts(network, types).getRouter();
      assertNotSame(landmarks.get(left), landmarks.get(otherRun));
    }
  }

  @ParameterizedTest
  @EnumSource(ThreadingType.class)
  void honorsConfiguredSearchBudgetAndReportsEveryCarrier(ThreadingType mode) {
    var config = new HagridConfig();
    config.routing().setJspritIterations(8);
    var router = new Router(mode, null, config, types);
    var delivery = group("delivery");
    router.routeCarriers(delivery, CarrierRouter.createNetworkCosts(network, types), network, "delivery");
    for (var carrier : delivery.getCarriers().values()) {
      assertEquals(8, CarriersUtils.getJspritIterations(carrier), carrier.getId().toString());
      assertTrue(RoutingSolutions.coversAllJobs(carrier, carrier.getSelectedPlan()));
    }
    assertEquals(delivery.getCarriers().size(), router.getMetrics().size());
    String effectiveMode = mode == ThreadingType.SINGLE_THREAD ? "SINGLE_THREAD" : "FIXED_THREAD_POOL";
    for (var metric : router.getMetrics()) {
      assertEquals(effectiveMode, metric.threadingType);
    }
  }

  @ParameterizedTest
  @EnumSource(ThreadingType.class)
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void deliveryAndSupplyReuseWorkersAndReleaseThemBeforeReturning(ThreadingType mode)
      throws InterruptedException {
    int parallelism = mode == ThreadingType.SINGLE_THREAD ? 1 : HAGRIDRouterUtils.routingThreads();
    checkWorkerCount(mode, Math.min(2, parallelism));
  }

  @Test
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void scenarioSettingsLimitWorkersAndInvalidateCachedSearch(@TempDir Path temp) {
    var saved = (java.util.Properties) System.getProperties().clone();
    try {
      System.clearProperty("hagrid.routing.threads");
      System.clearProperty("hagrid.jsprit.seed");
      System.setProperty("hagrid.router.cache.dir", temp.toString());
      var config = new HagridConfig();
      Set<Thread> workers = ConcurrentHashMap.newKeySet();
      var costs = NetworkBasedTransportCosts.Builder.newInstance(network, List.of(van))
          .setThreadSafeLeastCostPathCalculatorFactory((net, disutility, time) -> {
            workers.add(Thread.currentThread());
            return new SpeedyDijkstraFactory().createPathCalculator(net, disutility, time);
          }).build();
      for (long seed : List.of(42L, 42L, 43L)) {
        config.routing().setOptions(new HagridConfig.RoutingOptions(1, seed));
        var router = new Router(ThreadingType.FIXED_THREAD_POOL, null, config, types);
        var fresh = group("options");
        boolean cached = seed == 42 && !workers.isEmpty();
        router.routeCarriers(fresh, costs, network, "delivery");
        assertEquals(cached ? 0 : 2, router.getMetrics().size());
        if (seed == 42 && !cached) assertEquals(1, workers.size());
        for (var c : fresh.getCarriers().values()) {
          assertTrue(RoutingSolutions.coversAllJobs(c, c.getSelectedPlan()));
        }
      }
    } finally {
      System.setProperties(saved);
    }
  }

  @Test
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void cachePreservesFractionalTimesButRejectsChangedServiceDurations(@TempDir Path temp) {
    var saved = (java.util.Properties) System.getProperties().clone();
    try {
      System.setProperty("hagrid.router.cache.dir", temp.toString());
      var config = new HagridConfig();
      var costs = CarrierRouter.createNetworkCosts(network, types);
      for (int pass = 0; pass < 3; pass++) {
        double seconds = pass == 2 ? 637.875 : 637.4594648518746;
        var fresh = group("fractional", seconds, 123.8125);
        var router = new Router(ThreadingType.FIXED_THREAD_POOL, null, config, types);
        router.routeCarriers(fresh, costs, network, "delivery");
        assertEquals(pass == 1 ? 0 : 2, router.getMetrics().size());
        for (var c : fresh.getCarriers().values()) {
          var tour = c.getSelectedPlan().getScheduledTours().iterator().next();
          assertEquals(123.8125, tour.getVehicle().getEarliestStartTime());
          assertTrue(tour.getDeparture() >= 123.8125);
          assertEquals(0, c.getAttributes().getAttribute("unassignedParcels"));
          assertTrue(c.getAttributes().getAttribute("uTurnPenaltyStepA") instanceof Double);
          assertTrue(RoutingSolutions.coversAllJobs(c, c.getSelectedPlan()));
        }
      }
    } finally {
      System.setProperties(saved);
    }
  }

  @Test
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void equivalentVehicleSkillsSurviveJspritNormalization(@TempDir Path temp) {
    var saved = (java.util.Properties) System.getProperties().clone();
    try {
      System.setProperty("hagrid.router.cache.dir", temp.toString());
      var config = new HagridConfig();
      var costs = CarrierRouter.createNetworkCosts(network, types);
      for (int pass = 0; pass < 3; pass++) {
        CarriersUtils.setSkills(van, Set.of(pass == 2 ? "another" : "cargoBike"));
        var router = new Router(ThreadingType.FIXED_THREAD_POOL, null, config, types);
        router.routeCarriers(group("skills"), costs, network, "delivery");
        assertEquals(pass == 1 ? 0 : 2, router.getMetrics().size());
      }
    } finally {
      System.setProperties(saved);
    }
  }

  @Test
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void oneStatusClockForAllCarriers(@TempDir Path temp) throws Exception {
    var file = temp.resolve("status.csv");
    var status = new CarrierRoutingStatusLogger(file);
    var router = new Router(ThreadingType.FIXED_THREAD_POOL, status, null, types);
    var started = new CountDownLatch(Math.min(2, HAGRIDRouterUtils.routingThreads()));
    var release = new CountDownLatch(1);
    var costs = NetworkBasedTransportCosts.Builder.newInstance(network, List.of(van))
        .setThreadSafeLeastCostPathCalculatorFactory((net, disutility, time) -> {
          started.countDown();
          try {
            assertTrue(release.await(60, TimeUnit.SECONDS));
          } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
          }
          return new SpeedyDijkstraFactory().createPathCalculator(net, disutility, time);
        }).build();
    var carriers = group("clock");
    try (var caller = Executors.newSingleThreadExecutor()) {
      var job = caller.submit(() -> router.routeCarriers(carriers, costs, network, "delivery"));
      try {
        assertTrue(started.await(30, TimeUnit.SECONDS));
        var threads = Thread.getAllStackTraces().keySet().stream().map(Thread::getName).toList();
        assertEquals(1, threads.stream().filter("Router-Status"::equals).count());
        assertEquals(0, threads.stream().filter(n -> n.startsWith("Heartbeat-clock")).count());
      } finally {
        release.countDown();
      }
      job.get(30, TimeUnit.SECONDS);
    }
    assertTrue(Thread.getAllStackTraces().keySet().stream()
        .noneMatch(thread -> thread.getName().equals("Router-Status")));
    var rows = Files.readAllLines(file);
    for (var id : carriers.getCarriers().keySet()) {
      assertEquals(List.of("START", "DONE"), rows.stream()
          .filter(row -> row.contains("," + id + ",")).map(row -> row.split(",")[1]).toList());
    }
  }

  @Test
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void routingLimitAppliesToBothGroupsAndRejectsInvalidValues() throws InterruptedException {
    String key = "hagrid.routing.threads";
    String saved = System.getProperty(key);
    try {
      System.setProperty(key, "1");
      checkWorkerCount(ThreadingType.FIXED_THREAD_POOL, 1);
      System.setProperty(key, "99999");
      assertEquals(Runtime.getRuntime().availableProcessors(), HAGRIDRouterUtils.routingThreads());
      for (String invalid : List.of("0", "-1", "two")) {
        System.setProperty(key, invalid);
        assertThrows(IllegalArgumentException.class, HAGRIDRouterUtils::routingThreads);
      }
    } finally {
      if (saved == null) {
        System.clearProperty(key);
      } else {
        System.setProperty(key, saved);
      }
    }
  }

  private void checkWorkerCount(ThreadingType mode, int expectedWorkers) throws InterruptedException {
    Set<Thread> workers = ConcurrentHashMap.newKeySet();
    var costs = NetworkBasedTransportCosts.Builder.newInstance(network, List.of(van))
        .setThreadSafeLeastCostPathCalculatorFactory((net, disutility, time) -> {
          workers.add(Thread.currentThread());
          return new SpeedyDijkstraFactory().createPathCalculator(net, disutility, time);
        }).build();
    var router = new Router(mode, null, null, types);
    var delivery = group("delivery");
    var supply = group("supply");
    router.routeDeliveryAndSupply(delivery, supply, costs, network);
    for (var group : List.of(delivery, supply)) {
      for (var carrier : group.getCarriers().values()) {
        assertTrue(RoutingSolutions.coversAllJobs(carrier, carrier.getSelectedPlan()));
      }
    }
    assertEquals(4, router.getMetrics().size());
    assertEquals(expectedWorkers, workers.size());
    for (Thread worker : workers) {
      assertTrue(worker.join(Duration.ofSeconds(2)), worker.getName());
    }
  }

  private Carriers group(String kind) {
    return group(kind, 0, 0);
  }

  private Carriers group(String kind, double duration, double start) {
    var carriers = new Carriers();
    for (int i = 0; i < 2; i++) {
      var c = CarriersUtils.createCarrier(Id.create(kind + i, Carrier.class));
      c.getCarrierCapabilities().setFleetSize(CarrierCapabilities.FleetSize.INFINITE);
      CarriersUtils.addCarrierVehicle(c, CarrierVehicle.Builder
          .newInstance(Id.createVehicleId("v" + i), Id.createLinkId("depot"), van)
          .setEarliestStart(start).setLatestEnd(40000).build());
      CarriersUtils.addService(c, CarrierService.Builder
          .newInstance(Id.create("s" + i, CarrierService.class), Id.createLinkId("stop"))
          .setCapacityDemand(1).setServiceDuration(duration).build());
      carriers.addCarrier(c);
    }
    return carriers;
  }
}
