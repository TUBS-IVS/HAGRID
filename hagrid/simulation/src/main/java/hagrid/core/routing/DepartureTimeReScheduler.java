package hagrid.core.routing;

/*******************************************************************************
 * Copyright (C) 2013  Stefan Schroeder
 * 
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either 
 * version 3.0 of the License, or (at your option) any later version.
 * 
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 * 
 * You should have received a copy of the GNU Lesser General Public 
 * License along with this library.  If not, see <http://www.gnu.org/licenses/>.
 ******************************************************************************/

import com.graphhopper.jsprit.core.algorithm.VehicleRoutingAlgorithm;
import com.graphhopper.jsprit.core.algorithm.listener.AlgorithmEndsListener;
import com.graphhopper.jsprit.core.algorithm.listener.AlgorithmStartsListener;
import com.graphhopper.jsprit.core.algorithm.listener.IterationStartsListener;
import com.graphhopper.jsprit.core.algorithm.state.UpdateActivityTimes;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.driver.Driver;
import com.graphhopper.jsprit.core.problem.solution.route.activity.TourActivity;
import com.graphhopper.jsprit.core.problem.vehicle.Vehicle;
import com.graphhopper.jsprit.core.problem.cost.TransportTime;
import com.graphhopper.jsprit.core.problem.cost.VehicleRoutingActivityCosts;
import com.graphhopper.jsprit.core.problem.solution.SolutionCostCalculator;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import com.graphhopper.jsprit.core.problem.solution.route.RouteActivityVisitor;
import com.graphhopper.jsprit.core.problem.solution.route.VehicleRoute;
import com.graphhopper.jsprit.core.util.Solutions;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;

/** Replays the initial and returned plans before comparing them on their actual departure times. */
public class DepartureTimeReScheduler
    implements AlgorithmStartsListener, IterationStartsListener, AlgorithmEndsListener {
  private final TourDuration duration;
  private SolutionCostCalculator objective;
  private VehicleRoutingProblemSolution initial;

  /** Delay departure only when a forward replay can still reach the first window. */
  static double departureForWindow(
      TransportTime costs, Vehicle vehicle, Driver driver, TourActivity stop, double earliest) {
    double start = stop.getTheoreticalEarliestOperationStartTime();
    if (start <= earliest) return earliest;
    var from = vehicle.getStartLocation();
    var to = stop.getLocation();
    double candidate = start - costs.getBackwardTransportTime(from, to, start, driver, vehicle);
    if (candidate <= earliest) return earliest;
    double arrival = candidate + costs.getTransportTime(from, to, candidate, driver, vehicle);
    return arrival <= start + 1e-6 ? candidate : earliest;
  }

  public DepartureTimeReScheduler() {
    this(HAGRIDRouterUtils.MAXROUTEDURATION);
  }

  public DepartureTimeReScheduler(int maxRouteDuration) {
    this(new TourDuration(maxRouteDuration));
  }

  public DepartureTimeReScheduler(TourDuration duration) {
    this.duration = duration;
  }

  @Override
  public void informAlgorithmStarts(VehicleRoutingProblem problem, VehicleRoutingAlgorithm algorithm,
      Collection<VehicleRoutingProblemSolution> solutions) {
    objective = algorithm.getObjectiveFunction();
    initial = null;
  }

  @Override
  public void informIterationStarts(int iteration, VehicleRoutingProblem problem,
      Collection<VehicleRoutingProblemSolution> solutions) {
    // At the first iteration the construction heuristic has finished, regardless of listener order.
    if (iteration == 1 && !solutions.isEmpty()) {
      initial = VehicleRoutingProblemSolution.copyOf(Solutions.bestOf(solutions));
    }
  }

  @Override
  public void informAlgorithmEnds(VehicleRoutingProblem problem,
      Collection<VehicleRoutingProblemSolution> solutions) {
    // jsprit may return the same reference as both incumbent and best-ever.
    var candidates = new LinkedHashSet<>(solutions);
    if (initial != null) {
      candidates.add(initial);
    }
    var evaluated = new ArrayList<VehicleRoutingProblemSolution>();
    for (var candidate : candidates) {
      var shifted = VehicleRoutingProblemSolution.copyOf(candidate);
      boolean changed = false;
      for (var route : shifted.getRoutes()) {
        if (route.isEmpty()) continue;
        var first = route.getActivities().getFirst();
        double departure = route.getDepartureTime();
        double later = departureForWindow(
            problem.getTransportCosts(), route.getVehicle(), route.getDriver(), first, departure);
        if (later > departure) {
          route.getStart().setEndTime(later);
          changed = true;
        }
      }
      evaluate(problem, shifted, evaluated);
      if (changed) {
        // With time-dependent costs the original departure can be cheaper or the only feasible one.
        evaluate(problem, VehicleRoutingProblemSolution.copyOf(candidate), evaluated);
      }
    }
    if (evaluated.isEmpty()) {
      throw new IllegalStateException("No timed solution satisfies service windows and shift limits");
    }
    solutions.clear();
    solutions.addAll(evaluated);
  }

  private void evaluate(VehicleRoutingProblem problem, VehicleRoutingProblemSolution solution,
      Collection<VehicleRoutingProblemSolution> evaluated) {
    for (var route : solution.getRoutes()) {
      if (route.isEmpty()) continue;
      updateActivityTimes(route, problem.getTransportCosts(), problem.getActivityCosts());
      double end = route.getEnd().getArrTime();
      if (!Double.isFinite(end) || end > route.getVehicle().getLatestArrival()
          || end - route.getDepartureTime() > duration.limit(route.getVehicle())) return;
      for (var stop : route.getActivities()) {
        if (!Double.isFinite(stop.getEndTime())
            || stop.getArrTime() > stop.getTheoreticalLatestOperationStartTime()) return;
      }
    }
    double cost = objective.getCosts(solution);
    if (Double.isFinite(cost)) {
      solution.setCost(cost);
      evaluated.add(solution);
    }
  }

  public void updateActivityTimes(VehicleRoute route, TransportTime transportTimes,
      VehicleRoutingActivityCosts activityCosts) {
    var visitor = new RouteActivityVisitor();
    visitor.addActivityVisitor(new UpdateActivityTimes(transportTimes, activityCosts));
    visitor.visit(route);
  }
}
