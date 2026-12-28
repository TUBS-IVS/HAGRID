package hagrid.core.simulation;

import com.graphhopper.jsprit.analysis.toolbox.StopWatch;
import com.graphhopper.jsprit.core.algorithm.VehicleRoutingAlgorithm;
import com.graphhopper.jsprit.core.algorithm.box.Jsprit;
import com.graphhopper.jsprit.core.algorithm.listener.IterationEndsListener;
import com.graphhopper.jsprit.core.algorithm.listener.VehicleRoutingAlgorithmListeners;
import com.graphhopper.jsprit.core.algorithm.state.StateManager;
import com.graphhopper.jsprit.core.algorithm.termination.IterationWithoutImprovementTermination;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.constraint.ConstraintManager;
import com.graphhopper.jsprit.core.problem.cost.VehicleRoutingActivityCosts;
import com.graphhopper.jsprit.core.problem.driver.Driver;
import com.graphhopper.jsprit.core.problem.solution.route.activity.TourActivity;
import com.graphhopper.jsprit.core.problem.vehicle.Vehicle;
// import com.graphhopper.jsprit.io.algorithm.AlgorithmConfig;
// import com.graphhopper.jsprit.io.algorithm.AlgorithmConfigXmlReader;
// import com.graphhopper.jsprit.io.algorithm.VehicleRoutingAlgorithms;
import hagrid.core.routing.DepartureTimeReScheduler;
import hagrid.core.routing.HAGRIDRouterUtils;
import hagrid.core.routing.ModeNetworks;
import hagrid.core.routing.ModeRoutingContext;
import hagrid.core.routing.RoutingSolutions;
import hagrid.core.routing.TourDuration;
import hagrid.core.routing.UTurnSoftConstraint;
import hagrid.core.routing.ZoneBasedTransportCosts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.HasPlansAndId;
import org.matsim.core.replanning.GenericPlanStrategy;
import org.matsim.core.replanning.GenericPlanStrategyImpl;
import org.matsim.core.replanning.ReplanningContext;
import org.matsim.core.replanning.modules.GenericPlanStrategyModule;
import org.matsim.core.replanning.selectors.BestPlanSelector;
import org.matsim.core.router.util.TravelTime;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.freight.carriers.jsprit.MatsimJspritFactory;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;

public final class CarrierVehicleReRouter implements AutoCloseable {

  private static final org.apache.logging.log4j.Logger log =
      org.apache.logging.log4j.LogManager.getLogger(CarrierVehicleReRouter.class);

  private final Map<String, ModeRoutingContext> contexts = new HashMap<>();

  private static final int MAXROUTEDURATION = HAGRIDRouterUtils.MAXROUTEDURATION;

  private static final int STARTOPTIMIZATION = 25;
  private static final int STOPOPTIMIZATION = 100;

  private static final int MAXREPLANNINGSIZE = 16;

  private final ExecutorService executor =
      Executors.newFixedThreadPool(
          Math.min(MAXREPLANNINGSIZE, HAGRIDRouterUtils.routingThreads()),
          Thread.ofPlatform().name("carrier-replanning-", 0).daemon(true).factory());

  @Override
  public void close() {
    executor.close();
  }

  private final VehicleRoutingActivityCosts activityCosts;

  private final Boolean isUsingZones;

  private final int jspritIterations;

  private final double uTurnPenaltyCost;

  public CarrierVehicleReRouter(
      Network carNetwork,
      Network bikeNetwork,
      CarrierVehicleTypes vehicleTypes,
      TravelTime travelTimes,
      Boolean isUsingZones,
      Map<String, VRPTransportCosts> byModeVRPTransportCosts,
      int jspritIterations,
      double uTurnPenaltyCost) {
    this.isUsingZones = isUsingZones;
    byModeVRPTransportCosts.forEach(
        (mode, costs) -> {
          Network network = ModeNetworks.CARGO_BIKE.equals(mode) ? bikeNetwork : carNetwork;
          if (network != null) {
            contexts.put(
                mode, new ModeRoutingContext(mode, network, network.getLinks(), () -> costs));
          }
        });
    // The standalone car-only entry point also accepts raw network travel times.
    if (!isUsingZones
        && byModeVRPTransportCosts.isEmpty()
        && carNetwork != null
        && travelTimes != null) {
      contexts.put(
          TransportMode.car,
          new ModeRoutingContext(
              TransportMode.car,
              carNetwork,
              carNetwork.getLinks(),
              () ->
                  ZoneBasedTransportCosts.Builder.newInstance(
                          carNetwork, vehicleTypes.getVehicleTypes().values())
                      .setTravelTime(travelTimes)
                      .setTimeSliceWidth(1800)
                      .build()));
    }
    this.jspritIterations = jspritIterations;
    this.uTurnPenaltyCost = uTurnPenaltyCost;

    this.activityCosts = createVehicleRoutingActivityCosts();
  }

  VRPTransportCosts costsFor(Carrier carrier) {
    String mode = ModeNetworks.modeOf(carrier);
    var context = contexts.get(mode);
    if (context == null) {
      throw new IllegalStateException(
          "No routing costs for mode " + mode + " of carrier " + carrier.getId());
    }
    context.validate(carrier);
    return context.costs();
  }

  /** The U-turn penalty this re-router hands to its jsprit constraints (wiring tests). */
  double uTurnPenaltyCost() {
    return uTurnPenaltyCost;
  }

  /**
   * Test hook (final review I1): sees every constraint manager the solve loop builds, so a test can
   * prove the loop goes through {@link #constraintManagerFor} with this re-router's penalty. No-op
   * in production; it observes, never changes, the manager.
   */
  volatile java.util.function.Consumer<ConstraintManager> constraintManagerObserver = cm -> {};

  /** Constraints of the solve loop, built from THIS re-router's own penalty. */
  ConstraintManager constraintManagerFor(
      VehicleRoutingProblem vrp, StateManager stateManager, Network network) {
    return constraintManagerFor(vrp, stateManager, network, new TourDuration(MAXROUTEDURATION));
  }

  private ConstraintManager constraintManagerFor(VehicleRoutingProblem vrp, StateManager stateManager,
      Network network, TourDuration duration) {
    ConstraintManager cm = buildConstraintManager(vrp, stateManager, network, uTurnPenaltyCost, duration);
    constraintManagerObserver.accept(cm);
    return cm;
  }

  /**
   * Constraints of the in-loop re-router. The U-turn soft constraint follows the same rule as
   * {@code HAGRIDRouterUtils.configureAlgorithm}: only with a network and a positive penalty.
   */
  static ConstraintManager buildConstraintManager(
      VehicleRoutingProblem vrp,
      StateManager stateManager,
      Network network,
      double uTurnPenaltyCost) {
    return buildConstraintManager(vrp, stateManager, network, uTurnPenaltyCost,
        new TourDuration(MAXROUTEDURATION));
  }

  private static ConstraintManager buildConstraintManager(VehicleRoutingProblem vrp,
      StateManager stateManager, Network network, double uTurnPenaltyCost, TourDuration duration) {
    ConstraintManager constraintManager =
        HAGRIDRouterUtils.createConstraints(vrp, stateManager, duration);

    if (network != null && uTurnPenaltyCost > 0.0) {
      constraintManager.addConstraint(new UTurnSoftConstraint(network, uTurnPenaltyCost));
    }
    return constraintManager;
  }

  static VehicleRoutingActivityCosts createVehicleRoutingActivityCosts() {
    // Activity costs
    VehicleRoutingActivityCosts activityCosts =
        new VehicleRoutingActivityCosts() {

          private final double penalty4missedTws = 5.0;

          @Override
          public double getActivityCost(
              TourActivity act, double arrivalTime, Driver arg2, Vehicle vehicle) {
            double tooLate =
                Math.max(0, arrivalTime - act.getTheoreticalLatestOperationStartTime());
            double waiting =
                Math.max(0, act.getTheoreticalEarliestOperationStartTime() - arrivalTime);
            double service =
                act.getOperationTime()
                    * vehicle.getType().getVehicleCostParams().perServiceTimeUnit;
            return penalty4missedTws * tooLate
                + vehicle.getType().getVehicleCostParams().perWaitingTimeUnit * waiting
                + service;
          }

          @Override
          public double getActivityDuration(
              TourActivity act, double arrivalTime, Driver driver, Vehicle vehicle) {
            return act.getOperationTime();
          }
        };
    return activityCosts;
  }

  public GenericPlanStrategy<CarrierPlan, Carrier> createStrategy() {

    // MATSim selects a copy before handlePlan. Remember the selection before the selector runs.
    Map<HasPlansAndId<CarrierPlan, Carrier>, CarrierPlan> previous = new HashMap<>();
    var strategy =
        new GenericPlanStrategyImpl<CarrierPlan, Carrier>(new BestPlanSelector<>()) {
          @Override
          public void run(HasPlansAndId<CarrierPlan, Carrier> agent) {
            previous.put(agent, agent.getSelectedPlan());
            super.run(agent);
          }

          @Override
          public void finish() {
            try {
              super.finish();
            } finally {
              previous.clear();
            }
          }
        };
    strategy.addStrategyModule(createModule(previous));
    return ReplanningStrategies.excludeFeeders(strategy);
  }

  GenericPlanStrategyModule<CarrierPlan> createModule() {
    return createModule(Map.of());
  }

  private GenericPlanStrategyModule<CarrierPlan> createModule(
      Map<HasPlansAndId<CarrierPlan, Carrier>, CarrierPlan> previous) {
    return new GenericPlanStrategyModule<>() {
      private boolean startCarrierReplanning;
      private final List<CarrierPlan> plansForOptimization = new ArrayList<>();

      private final AtomicInteger zoneBasedRoutingCount = new AtomicInteger();
      private final AtomicInteger networkRoutingCount = new AtomicInteger();

      record RoutingRunResult(boolean usedZoneRouting, int visitedZones) {}

      @Override
      public void handlePlan(CarrierPlan carrierPlan) {
        Carrier carrier = carrierPlan.getCarrier();

        if (startCarrierReplanning
            && !MicroHubTiming.isFeeder(carrier)
            && carrier.getAttributes().getAttribute("hadFirstReplanning") == null
            && plansForOptimization.size() < MAXREPLANNINGSIZE
            && plansForOptimization.stream().noneMatch(p -> p.getCarrier() == carrier)) {
          plansForOptimization.add(carrierPlan);
        }
      }

      private RoutingRunResult createAndSolveRoutingProblem(
          CarrierPlan carrierPlan, int iterations, int termination) {

        Carrier carrier = carrierPlan.getCarrier();
        VRPTransportCosts transportCosts = costsFor(carrier);
        Network vrpNetwork = transportCosts.getNetwork();
        boolean usingZoneBasedRouting =
            isUsingZones
                && !ModeNetworks.CARGO_BIKE.equals(CarriersUtils.getCarrierMode(carrier))
                && transportCosts instanceof ZoneBasedTransportCosts;
        var vrpBuilder = MatsimJspritFactory.createRoutingProblemBuilder(carrier, vrpNetwork);
        vrpBuilder.setRoutingCost(transportCosts);
        vrpBuilder.setActivityCosts(activityCosts);

        // build the problem
        VehicleRoutingProblem vrp = vrpBuilder.build();

        StateManager stateManager = new StateManager(vrp);

        var duration = TourDuration.forCarrier(carrier);
        ConstraintManager constraintManager = constraintManagerFor(vrp, stateManager, vrpNetwork, duration);

        HAGRIDRouterUtils.addRangeLimit(carrier, vrp, stateManager, constraintManager);
        var builder = Jsprit.Builder.newInstance(vrp)
            .setStateAndConstraintManager(stateManager, constraintManager);
        duration.configure(builder, vrp);
        HAGRIDRouterUtils.applySeedOverride(builder);
        VehicleRoutingAlgorithm algorithm = builder.buildAlgorithm();

        AtomicInteger iterationCounter = new AtomicInteger(0);
        algorithm.addListener(
            (IterationEndsListener)
                (iteration, problem, solutions) -> iterationCounter.incrementAndGet());

        algorithm.setMaxIterations(iterations);
        algorithm.addTerminationCriterion(new IterationWithoutImprovementTermination(termination));
        algorithm
            .getAlgorithmListeners()
            .addListener(new StopWatch(), VehicleRoutingAlgorithmListeners.Priority.HIGH);

        algorithm.addListener(new DepartureTimeReScheduler(duration));

        CarrierPlan plan;
        try {
          plan =
              RoutingSolutions.completePlan(carrier, algorithm.searchSolutions(), transportCosts);
        } catch (RoutingSolutions.IncompletePlanException e) {
          // Recompute legs on a copy. Invalid alternatives must never mutate the original.
          var tours =
              carrierPlan.getScheduledTours().stream()
                  .map(
                      t ->
                          ScheduledTour.newInstance(
                              t.getTour().duplicate(), t.getVehicle(), t.getDeparture()))
                  .toList();
          plan = new CarrierPlan(tours);
          if (!RoutingSolutions.rerouteIfComplete(carrier, plan, transportCosts)) {
            throw e;
          }
          log.warn("{} Keeping existing stops with updated travel times.", e.getMessage());
          plan.setJspritScore(carrierPlan.getJspritScore());
          HAGRIDRouterUtils.recordUnassignedJobs(carrier, List.of());
        }
        CarriersUtils.setJspritIterations(carrier, iterationCounter.get());

        if (transportCosts instanceof ZoneBasedTransportCosts zoneCosts) {
          String mode = CarriersUtils.getCarrierMode(carrier);
          zoneCosts.logCacheSummary(
              String.format("Carrier %s (%s) reroute", carrier.getId(), mode));
        }

        int visitedZones = usingZoneBasedRouting ? countVisitedZones(carrier, vrpNetwork) : -1;

        carrierPlan.getScheduledTours().clear();
        carrierPlan.getScheduledTours().addAll(plan.getScheduledTours());
        carrierPlan.setJspritScore(plan.getJspritScore());

        return new RoutingRunResult(usingZoneBasedRouting, visitedZones);
      }

      @Override
      public void prepareReplanning(ReplanningContext replanningContext) {

        plansForOptimization.clear();
        // MATSim can update travel times between rounds without changing link IDs.
        for (var context : contexts.values()) {
          if (context.costs() instanceof ZoneBasedTransportCosts costs) {
            costs.clearTravelTimeCache();
          }
        }
        int iteration = replanningContext.getIteration();
        startCarrierReplanning = iteration >= STARTOPTIMIZATION && iteration <= STOPOPTIMIZATION;
      }

      @Override
      public void finishReplanning() {
        if (plansForOptimization.isEmpty()) {
          return;
        }
        List<CarrierPlan> tempList = plansForOptimization;
        AtomicInteger globalProgress = new AtomicInteger(0);

        List<CompletableFuture<Void>> futures =
            tempList.stream()
                .map(
                    carrierPlan ->
                        CompletableFuture.runAsync(
                            () -> {
                              int currentNumber = globalProgress.incrementAndGet();
                              Carrier carrier = carrierPlan.getCarrier();
                              int serviceCount = carrier.getServices().size();

                              log.info(
                                  "[Routing {} / {}] START: Carrier {} ({} services)",
                                  currentNumber,
                                  tempList.size(),
                                  carrier.getId(),
                                  serviceCount);

                              long start = System.currentTimeMillis();

                              int noImprovementThreshold =
                                  HAGRIDRouterUtils.calculateNoImprovementThreshold(
                                      jspritIterations);

                              RoutingRunResult runResult;
                              try {
                                runResult =
                                    createAndSolveRoutingProblem(
                                        carrierPlan, jspritIterations, noImprovementThreshold);
                              } catch (RuntimeException | Error failure) {
                                if (previous.containsKey(carrier)) {
                                  carrier.setSelectedPlan(previous.get(carrier));
                                  carrier.removePlan(carrierPlan);
                                }
                                throw failure;
                              }
                              carrier.getAttributes().putAttribute("hadFirstReplanning", true);
                              boolean usedZoneRouting = runResult.usedZoneRouting();
                              int visitedZones = runResult.visitedZones();

                              double algoRunTime = (System.currentTimeMillis() - start) / 1000.0;

                              if (usedZoneRouting) {
                                zoneBasedRoutingCount.incrementAndGet();
                              } else {
                                networkRoutingCount.incrementAndGet();
                              }

                              String providerLabel =
                                  usedZoneRouting
                                      ? String.format(
                                          "zone-based (zones=%d)", Math.max(0, visitedZones))
                                      : "network-based";

                              log.info(
                                  "[Routing {} / {}] DONE: Carrier {} | {} services | {}min (Tour"
                                      + " planning + routing) | provider={}",
                                  currentNumber,
                                  tempList.size(),
                                  carrier.getId(),
                                  serviceCount,
                                  algoRunTime / 60,
                                  providerLabel);

                              carrier.getAttributes().putAttribute("algoRunTime", algoRunTime);
                              CarriersUtils.setJspritComputationTime(carrier, algoRunTime);
                            },
                            executor))
                .toList();

        try {
          // Wait for every worker even after a failure or interruption. The next iteration
          // can then safely clear the shared cost caches.
          CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
          if (Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("Interrupted while routing carriers");
          }
        } catch (CompletionException e) {
          throw new IllegalStateException("Parallel routing failed: " + e.getCause(), e.getCause());
        } finally {

          int totalZoneBased = zoneBasedRoutingCount.get();
          int totalNetworkBased = networkRoutingCount.get();
          if (totalZoneBased + totalNetworkBased > 0) {
            log.info(
                "Carrier routing provider usage summary: {} zone-based | {} network-based",
                totalZoneBased,
                totalNetworkBased);
          }
          zoneBasedRoutingCount.set(0);
          networkRoutingCount.set(0);

          plansForOptimization.clear();
        }
      }

      @SuppressWarnings("deprecation")
      private int countVisitedZones(Carrier carrier, Network networkForCarrier) {
        HashSet<Integer> uniqueZones = new HashSet<>();

        carrier
            .getServices()
            .values()
            .forEach(
                service ->
                    addZoneFromLinkId(networkForCarrier, uniqueZones, service.getLocationLinkId()));

        carrier
            .getShipments()
            .values()
            .forEach(
                shipment -> {
                  addZoneFromLinkId(networkForCarrier, uniqueZones, shipment.getPickupLinkId());
                  addZoneFromLinkId(networkForCarrier, uniqueZones, shipment.getDeliveryLinkId());
                });

        return uniqueZones.size();
      }

      private void addZoneFromLinkId(Network network, HashSet<Integer> zones, Id<Link> linkId) {
        if (linkId == null) {
          return;
        }
        Link link = network.getLinks().get(linkId);
        addZoneFromLink(network, zones, link);
      }

      private void addZoneFromLink(Network network, HashSet<Integer> zones, Link link) {
        if (link == null) {
          return;
        }
        Integer zone = extractZoneIdentifier(link);
        if (zone != null) {
          zones.add(zone);
        }
      }

      private Integer extractZoneIdentifier(Link link) {
        if (link == null) {
          return null;
        }
        Object zoneAttr = link.getAttributes().getAttribute("zone");
        if (zoneAttr instanceof Number number) {
          return number.intValue();
        }
        if (zoneAttr instanceof String stringValue) {
          String trimmed = stringValue.trim();
          if (trimmed.isEmpty()) {
            return null;
          }
          try {
            return Integer.parseInt(trimmed);
          } catch (NumberFormatException ignored) {
            return null;
          }
        }
        return null;
      }
    };
  }
}
