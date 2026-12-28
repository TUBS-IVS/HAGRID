package hagrid.core.routing;

import com.graphhopper.jsprit.core.algorithm.state.InternalStates;
import com.graphhopper.jsprit.core.algorithm.state.StateId;
import com.graphhopper.jsprit.core.algorithm.state.StateManager;
import com.graphhopper.jsprit.core.problem.constraint.HardActivityConstraint;
import com.graphhopper.jsprit.core.problem.cost.VehicleRoutingTransportCosts;
import com.graphhopper.jsprit.core.problem.misc.JobInsertionContext;
import com.graphhopper.jsprit.core.problem.solution.route.activity.End;
import com.graphhopper.jsprit.core.problem.solution.route.activity.Start;
import com.graphhopper.jsprit.core.problem.solution.route.activity.TourActivity;
import com.graphhopper.jsprit.core.util.CalculationUtils;

/** Estimate the same shift for the hard cap and the marginal cost of inserting a stop. */
public class MaxRouteDurationConstraint implements HardActivityConstraint {
  private final StateManager states;
  private final TourDuration duration;
  private final VehicleRoutingTransportCosts costs;
  private final StateId startId;

  public MaxRouteDurationConstraint(double maxRouteDuration, StateManager states,
      VehicleRoutingTransportCosts costs) {
    this(new TourDuration(maxRouteDuration), states, costs);
  }

  MaxRouteDurationConstraint(TourDuration duration, StateManager states,
      VehicleRoutingTransportCosts costs) {
    this.duration = duration;
    this.costs = costs;
    this.states = states;
    startId = states.createStateId("routeRealStartTime");
  }

  private double current(JobInsertionContext context) {
    var route = context.getRoute();
    if (route.isEmpty()) return 0;
    return route.getEnd().getArrTime() - states.getRouteState(route, startId, Double.class);
  }

  @Override
  public ConstraintsStatus fulfilled(JobInsertionContext context, TourActivity previous,
      TourActivity stop, TourActivity next, double departure) {
    double limit = duration.limit(context.getNewVehicle());
    if (duration.changesVehicleType(context)) {
      return duration.replay(context, previous, stop, costs) <= limit
          ? ConstraintsStatus.FULFILLED : ConstraintsStatus.NOT_FULFILLED;
    }
    double old = current(context);
    if (old > limit && !(previous instanceof Start)) {
      return ConstraintsStatus.NOT_FULFILLED_BREAK;
    }
    return old + increase(context, previous, stop, next, departure) > limit
        ? ConstraintsStatus.NOT_FULFILLED : ConstraintsStatus.FULFILLED;
  }

  double marginalCost(JobInsertionContext context, TourActivity previous, TourActivity stop,
      TourActivity next, double departure) {
    var vehicle = context.getNewVehicle();
    var route = context.getRoute();
    double old = current(context);
    double candidate = duration.changesVehicleType(context)
        ? duration.replay(context, previous, stop, costs)
        : old + increase(context, previous, stop, next, departure);
    // jsprit 1.8 omits opening costs during insertion. Charging the premium alone
    // would make an extra van look free compared to even a minute of overtime.
    double extra = vehicle.getType().getVehicleCostParams().fix;
    if (!route.isEmpty()) {
      extra -= route.getVehicle().getType().getVehicleCostParams().fix
          + duration.premium(route.getVehicle(), Math.max(0, old));
    }
    return extra + duration.premium(vehicle, Math.max(0, candidate));
  }

  private double increase(JobInsertionContext context, TourActivity previous, TourActivity stop,
      TourActivity next, double departure) {
    var vehicle = context.getNewVehicle();
    var driver = context.getNewDriver();
    var route = context.getRoute();
    double arrival = departure + costs.getTransportTime(previous.getLocation(), stop.getLocation(),
        departure, driver, vehicle);
    double start = Math.max(arrival, stop.getTheoreticalEarliestOperationStartTime());
    double end = start + stop.getOperationTime();
    double delta = 0;
    if (previous instanceof Start) {
      double travel = costs.getBackwardTransportTime(previous.getLocation(), stop.getLocation(),
          start, driver, vehicle);
      double oldStart = route.isEmpty() ? departure : states.getRouteState(route, startId, Double.class);
      delta = oldStart - (start - travel);
    }
    if (next instanceof End && !vehicle.isReturnToDepot()) {
      return delta + (end - departure);
    }
    double via = end + costs.getTransportTime(stop.getLocation(), next.getLocation(), end,
        driver, vehicle);
    double direct = departure + costs.getTransportTime(previous.getLocation(), next.getLocation(),
        previous.getEndTime(), route.getDriver(), route.getVehicle());
    double delay = CalculationUtils.getActivityEndTime(via, next)
        - CalculationUtils.getActivityEndTime(direct, next);
    Double waiting = states.getActivityState(next, route.getVehicle(), InternalStates.FUTURE_WAITING,
        Double.class);
    return delta + Math.max(0, delay - (waiting == null ? 0 : waiting));
  }
}
