package hagrid.core.simulation;

import com.google.inject.Inject;
import com.google.inject.Provider;
import hagrid.core.Overtime;
import hagrid.core.WhiteLabelStage;
import hagrid.core.routing.RoutingSolutions;
import hagrid.core.routing.VRPTransportCostsFactory;
import java.util.HashMap;
import java.util.Map;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.HasPlansAndId;
import org.matsim.core.controler.events.ShutdownEvent;
import org.matsim.core.controler.listener.ShutdownListener;
import org.matsim.core.replanning.GenericPlanStrategy;
import org.matsim.core.replanning.GenericPlanStrategyImpl;
import org.matsim.core.replanning.ReplanningContext;
import org.matsim.core.replanning.modules.GenericPlanStrategyModule;
import org.matsim.core.replanning.selectors.BestPlanSelector;
import org.matsim.core.replanning.selectors.KeepSelected;
import org.matsim.core.router.util.TravelTime;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.controller.CarrierControllerUtils;
import org.matsim.freight.carriers.controller.CarrierReRouteVehicles;
import org.matsim.freight.carriers.controller.CarrierStrategyManager;
import org.matsim.freight.carriers.controller.CarrierTimeAllocationMutator;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;

/**
 * This class provides the carrier strategy manager for replanning in the HAGRID simulation. It
 * includes setting up strategies for path calculation, vehicle rerouting, and time allocation.
 */
public class ReplanningStrategies implements Provider<CarrierStrategyManager>, ShutdownListener {
  private CarrierVehicleReRouter router;

  @Override
  public void notifyShutdown(ShutdownEvent event) {
    if (router != null) {
      router.close();
    }
  }

  @Inject private Scenario scenario;

  @Inject private Map<String, TravelTime> modeTravelTimes;

  @Inject private VRPTransportCostsFactory vrpTransportCostsFactory;

  private final CarrierVehicleTypes types;
  private final Boolean isUsingZones;
  private final int jspritIterations;

  private final int stopReplanningJsprit;
  private final int stopReplanning;

  private final double uTurnPenaltyCost;

  double uTurnPenaltyCost() {
    return uTurnPenaltyCost;
  }

  /**
   * Constructor for ReplanningStrategies.
   *
   * @param types The carrier vehicle types used in the simulation.
   * @param isUsingZones Indicates if zone-based routing is used.
   * @param maxIterationsMATSim
   */
  public ReplanningStrategies(
      CarrierVehicleTypes types,
      Boolean isUsingZones,
      int maxIterationsMATSim,
      int jspritIterations,
      double uTurnPenaltyCost) {
    this.uTurnPenaltyCost = uTurnPenaltyCost;
    this.types = types;
    this.isUsingZones = isUsingZones;
    this.stopReplanningJsprit = (int) Math.round(maxIterationsMATSim - maxIterationsMATSim * 0.35);
    this.stopReplanning = (int) Math.round(maxIterationsMATSim - maxIterationsMATSim * 0.2);
    this.jspritIterations = jspritIterations;
  }

  @Override
  public CarrierStrategyManager get() {
    var bikeNetwork = (Network) scenario.getScenarioElement("bikeNetwork");
    var carNetwork = (Network) scenario.getScenarioElement("carNetwork");
    router =
        createReRouter(
            carNetwork,
            bikeNetwork,
            modeTravelTimes.get(TransportMode.car),
            vrpTransportCostsFactory.createVRPTransportCostsWithModeCongestedTravelTime());

    var manager = CarrierControllerUtils.createDefaultCarrierStrategyManager();
    manager.setMaxPlansPerAgent(5);
    addBestPlanStrategy(manager);
    addTimeAllocationAndReroutingStrategy(manager, router);
    var strategy = router.createStrategy();
    manager.addStrategy(strategy, null, 1.0);
    manager.addChangeRequest(stopReplanningJsprit, strategy, null, 0);
    return manager;
  }

  /**
   * Adds the "Best Plan" strategy to the strategy manager.
   *
   * @param carrierStrategyManager The strategy manager to which the strategy is added.
   */
  private void addBestPlanStrategy(CarrierStrategyManager carrierStrategyManager) {
    carrierStrategyManager.addStrategy(
        excludeFeeders(new GenericPlanStrategyImpl<>(new BestPlanSelector<>())), null, 1.0);
    // Random departures and distance-based rerouting can both invalidate the scheduled supply
    // shifts.
    carrierStrategyManager.addStrategy(
        excludeFeeders(new GenericPlanStrategyImpl<>(new BestPlanSelector<>())),
        WhiteLabelStage.SUPPLY_SUBPOPULATION,
        1.0);
  }

  /**
   * Adds the "Time Allocation and Rerouting" strategy to the strategy manager.
   *
   * @param carrierStrategyManager The strategy manager to which the strategy is added.
   */
  private void addTimeAllocationAndReroutingStrategy(
      CarrierStrategyManager carrierStrategyManager, CarrierVehicleReRouter router) {
    var eligible = timeAllocationStrategy(router);
    carrierStrategyManager.addStrategy(eligible, null, 0.5);
    carrierStrategyManager.addChangeRequest(stopReplanning, eligible, null, 0);
  }

  static GenericPlanStrategy<CarrierPlan, Carrier> timeAllocationStrategy(
      CarrierVehicleReRouter router) {
    // MATSim copies the selection before changing its departure. Keep a valid fallback
    // if time-dependent travel or a new wait makes the mutated copy infeasible.
    var previous = new HashMap<HasPlansAndId<CarrierPlan, Carrier>, CarrierPlan>();
    var strategy = new GenericPlanStrategyImpl<CarrierPlan, Carrier>(new KeepSelected<>()) {
      @Override
      public void run(HasPlansAndId<CarrierPlan, Carrier> agent) {
        if (agent instanceof Carrier carrier
            && carrier.getAttributes().getAttribute(Overtime.ATTRIBUTE) != null) {
          previous.put(agent, agent.getSelectedPlan());
        }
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
    strategy.addStrategyModule(new CarrierTimeAllocationMutator.Factory().build());
    // Keep MATSim's separate mutation and rerouting phases, including their random draw order.
    strategy.addStrategyModule(
        new GenericPlanStrategyModule<>() {
          @Override
          public void prepareReplanning(ReplanningContext context) {}

          @Override
          public void handlePlan(CarrierPlan plan) {
            var costs = router.costsFor(plan.getCarrier());
            new CarrierReRouteVehicles.Factory(
                    costs.getRouter(), costs.getNetwork(), costs.getTravelTime())
                .build()
                .handlePlan(plan);
            var carrier = plan.getCarrier();
            var fallback = previous.get(carrier);
            if (fallback != null && !RoutingSolutions.isScheduleFeasible(carrier, plan, costs)) {
              carrier.setSelectedPlan(fallback);
              carrier.removePlan(plan);
            }
          }

          @Override
          public void finishReplanning() {}
        });
    return excludeFeeders(strategy);
  }

  /**
   * Builds the in-loop re-router with this provider's U-turn penalty. Package-private and
   * overridable so a wiring test can observe the instance {@link #get()} creates (final review I1).
   */
  CarrierVehicleReRouter createReRouter(
      Network carNetwork,
      Network bikeNetwork,
      TravelTime travelTime,
      Map<String, VRPTransportCosts> byModeVRPTransportCosts) {
    return new CarrierVehicleReRouter(
        carNetwork,
        bikeNetwork,
        types,
        travelTime,
        isUsingZones,
        byModeVRPTransportCosts,
        jspritIterations,
        uTurnPenaltyCost);
  }

  /** Skip fixed supply tours before MATSim selects or copies any plan. */
  static GenericPlanStrategy<CarrierPlan, Carrier> excludeFeeders(
      GenericPlanStrategy<CarrierPlan, Carrier> delegate) {
    return new GenericPlanStrategy<>() {
      @Override
      public void init(ReplanningContext context) {
        delegate.init(context);
      }

      @Override
      public void run(HasPlansAndId<CarrierPlan, Carrier> agent) {
        if (!(agent instanceof Carrier carrier && MicroHubTiming.isFeeder(carrier))) {
          delegate.run(agent);
        }
      }

      @Override
      public void finish() {
        delegate.finish();
      }
    };
  }
}
