package hagrid.core.routing;

import com.graphhopper.jsprit.core.algorithm.box.Jsprit;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.cost.VehicleRoutingTransportCosts;
import com.graphhopper.jsprit.core.problem.misc.JobInsertionContext;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import com.graphhopper.jsprit.core.problem.solution.route.activity.Start;
import com.graphhopper.jsprit.core.problem.solution.route.activity.TourActivity;
import com.graphhopper.jsprit.core.problem.vehicle.Vehicle;
import com.graphhopper.jsprit.core.util.CalculationUtils;
import hagrid.core.Overtime;
import org.matsim.freight.carriers.Carrier;

/** One schedule per solve, shared by insertion, objective, and final departure replay. */
public record TourDuration(double fallback, Overtime.Schedule schedule) {
  public TourDuration(double seconds) {
    this(seconds, Overtime.forCarrier(null));
  }

  public static TourDuration forCarrier(Carrier carrier) {
    return new TourDuration(HAGRIDRouterUtils.MAXROUTEDURATION, Overtime.forCarrier(carrier));
  }

  boolean flexible() {
    return !schedule.types().isEmpty() && schedule.flexible();
  }

  double limit(Vehicle vehicle) {
    return schedule.types().isEmpty() ? fallback : schedule.limit(vehicle.getType().getTypeId(), fallback);
  }

  boolean changesVehicleType(JobInsertionContext context) {
    var route = context.getRoute();
    return !schedule.types().isEmpty() && !route.isEmpty()
        && !route.getVehicle().getType().getTypeId().equals(context.getNewVehicle().getType().getTypeId());
  }

  /** Replay the insertion when cached travel times or latest starts no longer apply. */
  double replay(JobInsertionContext context, TourActivity previous, TourActivity added,
      VehicleRoutingTransportCosts costs) {
    var vehicle = context.getNewVehicle();
    var driver = context.getNewDriver();
    var stops = context.getRoute().getActivities();
    int position = previous instanceof Start ? 0 : stops.indexOf(previous) + 1;
    var first = position == 0 ? added : stops.getFirst();
    double departure = DepartureTimeReScheduler.departureForWindow(
        costs, vehicle, driver, first, context.getNewDepTime());
    double time = departure;
    var from = vehicle.getStartLocation();
    int existing = 0;
    for (int i = 0; i <= stops.size(); i++) {
      var stop = i == position ? added : stops.get(existing++);
      time += costs.getTransportTime(from, stop.getLocation(), time, driver, vehicle);
      if (time > stop.getTheoreticalLatestOperationStartTime()) return Double.POSITIVE_INFINITY;
      time = CalculationUtils.getActivityEndTime(time, stop);
      from = stop.getLocation();
    }
    if (vehicle.isReturnToDepot()) {
      time += costs.getTransportTime(from, vehicle.getEndLocation(), time, driver, vehicle);
    }
    return time <= vehicle.getLatestArrival() ? time - departure : Double.POSITIVE_INFINITY;
  }

  double premium(Vehicle vehicle, double seconds) {
    var type = vehicle.getType();
    var rule = schedule.rule(type.getTypeId());
    return rule == null ? 0 : rule.premium(seconds, type.getVehicleCostParams().perTransportTimeUnit);
  }

  public void configure(Jsprit.Builder builder, VehicleRoutingProblem problem) {
    if (flexible()) builder.setObjectiveFunction(solution -> cost(problem, solution));
  }

  // jsprit 1.8's default objective is private. Price each delivery leg and activity once,
  // including the return. HAGRID accepts only complete plans, even at co-located stops
  // where jsprit's default distance-based penalty for dropping a job can be zero.
  private double cost(VehicleRoutingProblem problem, VehicleRoutingProblemSolution solution) {
    double total = 0;
    for (var job : solution.getUnassignedJobs()) {
      total += 1_000_000.0 * (11 - job.getPriority());
    }
    for (var route : solution.getRoutes()) {
      if (route.isEmpty()) continue;
      var vehicle = route.getVehicle();
      var driver = route.getDriver();
      total += vehicle.getType().getVehicleCostParams().fix;
      TourActivity previous = route.getStart();
      for (var stop : route.getActivities()) {
        total += problem.getTransportCosts().getTransportCost(previous.getLocation(),
            stop.getLocation(), previous.getEndTime(), driver, vehicle);
        total += problem.getActivityCosts().getActivityCost(stop, stop.getArrTime(), driver, vehicle);
        previous = stop;
      }
      total += problem.getTransportCosts().getTransportCost(previous.getLocation(),
          route.getEnd().getLocation(), previous.getEndTime(), driver, vehicle);
      total += premium(vehicle, route.getEnd().getArrTime() - route.getDepartureTime());
    }
    return total;
  }
}
