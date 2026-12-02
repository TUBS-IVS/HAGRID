package hagrid.core.routing;

import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.constraint.SoftActivityConstraint;
import com.graphhopper.jsprit.core.problem.cost.VehicleRoutingActivityCosts;
import com.graphhopper.jsprit.core.problem.cost.VehicleRoutingTransportCosts;
import com.graphhopper.jsprit.core.problem.driver.Driver;
import com.graphhopper.jsprit.core.problem.misc.JobInsertionContext;
import com.graphhopper.jsprit.core.problem.solution.SolutionCostCalculator;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import com.graphhopper.jsprit.core.problem.solution.route.VehicleRoute;
import com.graphhopper.jsprit.core.problem.solution.route.activity.End;
import com.graphhopper.jsprit.core.problem.solution.route.activity.Start;
import com.graphhopper.jsprit.core.problem.solution.route.activity.TourActivity;
import com.graphhopper.jsprit.core.problem.vehicle.Vehicle;

import java.util.List;

/**
 * A SOFT target on the jsprit route duration: every second a route lasts beyond
 * {@code targetSeconds} costs {@code costPerExcessSecond}. The hard cap
 * ({@link MaxRouteDurationConstraint}) stays what it is; this prices the stretch between the
 * target and that cap.
 *
 * <p>Used by the tour folding of the 1d capsule tours of the Lausitz study only (which moved to its
 * own repository with its runner key {@code tourFoldCeilingS}): it is installed only by
 * {@link HAGRIDRouterUtils#configureAlgorithm(VehicleRoutingProblem, int, int,
 * org.matsim.api.core.v01.network.Network, double, int, SoftTourDuration)} with a non-null
 * instance. Every other path passes none and is untouched.
 *
 * <p>Two parts, because jsprit 1.8 scores a solution and prices an insertion separately:
 * <ul>
 *   <li>{@link #objective}: jsprit's default objective (fixed cost per used vehicle, transport
 *       and activity costs, a cost per unassigned job) plus the excess cost of every route. The
 *       default sits in a private method of {@code Jsprit} and cannot be wrapped, so its terms
 *       are restated here; the break term is left out (HAGRID vehicles have no breaks, a vehicle
 *       with one is refused).</li>
 *   <li>{@link #insertionConstraint}: the excess cost an insertion adds, so that the recreate
 *       step spreads work over the routes it has instead of filling one up to the hard cap.</li>
 * </ul>
 *
 * <p><b>Duration</b> is the hard constraint's: arrival back at the depot minus the "real" start,
 * i.e. the departure that reaches the first stop exactly when it may begin
 * ({@link RouteRealStartTimeMemorizer}). It is recomputed from the route's activities here, with
 * stops begun on arrival or at their earliest time, so it does not depend on jsprit's route
 * states being current when a solution is scored.
 */
public final class SoftTourDuration {

    private final double targetSeconds;
    private final double costPerExcessSecond;

    public SoftTourDuration(double targetSeconds, double costPerExcessSecond) {
        if (!(targetSeconds > 0) || !(costPerExcessSecond >= 0)) {
            throw new IllegalArgumentException("soft tour duration needs target > 0 and cost >= 0, got "
                    + targetSeconds + " / " + costPerExcessSecond);
        }
        this.targetSeconds = targetSeconds;
        this.costPerExcessSecond = costPerExcessSecond;
    }

    public double targetSeconds() {
        return targetSeconds;
    }

    /** Seconds of {@code durationSeconds} beyond the target; 0 at or below it. */
    public double excessSeconds(double durationSeconds) {
        return Math.max(0.0, durationSeconds - targetSeconds);
    }

    double excessCost(double durationSeconds) {
        return costPerExcessSecond * excessSeconds(durationSeconds);
    }

    /** Depot-to-depot duration of {@code route} from its real start; 0 for an empty route. */
    public static double durationSeconds(VehicleRoute route, VehicleRoutingTransportCosts costs) {
        List<TourActivity> acts = route.getActivities();
        if (acts.isEmpty()) {
            return 0.0;
        }
        Driver driver = route.getDriver();
        Vehicle vehicle = route.getVehicle();
        Start start = route.getStart();
        TourActivity first = acts.get(0);
        double departure = start.getEndTime();
        double firstStart = Math.max(
                departure + costs.getTransportTime(start.getLocation(), first.getLocation(), departure, driver, vehicle),
                first.getTheoreticalEarliestOperationStartTime());
        double realStart = firstStart
                - costs.getBackwardTransportTime(start.getLocation(), first.getLocation(), firstStart, driver, vehicle);
        double time = firstStart + first.getOperationTime();
        TourActivity prev = first;
        for (int i = 1; i < acts.size(); i++) {
            TourActivity act = acts.get(i);
            double arrival = time + costs.getTransportTime(prev.getLocation(), act.getLocation(), time, driver, vehicle);
            time = Math.max(arrival, act.getTheoreticalEarliestOperationStartTime()) + act.getOperationTime();
            prev = act;
        }
        End end = route.getEnd();
        double back = time + costs.getTransportTime(prev.getLocation(), end.getLocation(), time, driver, vehicle);
        return back - realStart;
    }

    /** Sum of the routes' seconds beyond the target. */
    public double totalExcessSeconds(VehicleRoutingProblemSolution solution, VehicleRoutingTransportCosts costs) {
        double sum = 0.0;
        for (VehicleRoute route : solution.getRoutes()) {
            sum += excessSeconds(durationSeconds(route, costs));
        }
        return sum;
    }

    /**
     * jsprit's default objective plus the excess cost of every route.
     *
     * @param costPerUnassignedJob what leaving a job out costs; must dwarf any route cost (jsprit's
     *                             own default scales with the instance's largest transport cost,
     *                             which is not accessible from outside)
     */
    public SolutionCostCalculator objective(VehicleRoutingProblem vrp, double costPerUnassignedJob) {
        VehicleRoutingTransportCosts transport = vrp.getTransportCosts();
        VehicleRoutingActivityCosts activity = vrp.getActivityCosts();
        return solution -> {
            double costs = 0.0;
            for (VehicleRoute route : solution.getRoutes()) {
                if (route.getVehicle().getBreak() != null) {
                    throw new IllegalStateException("soft tour duration does not support vehicle breaks (vehicle "
                            + route.getVehicle().getId() + ")");
                }
                costs += route.getVehicle().getType().getVehicleCostParams().fix;
                TourActivity prev = route.getStart();
                for (TourActivity act : route.getActivities()) {
                    costs += transport.getTransportCost(prev.getLocation(), act.getLocation(), prev.getEndTime(),
                            route.getDriver(), route.getVehicle());
                    costs += activity.getActivityCost(act, act.getArrTime(), route.getDriver(), route.getVehicle());
                    prev = act;
                }
                costs += transport.getTransportCost(prev.getLocation(), route.getEnd().getLocation(), prev.getEndTime(),
                        route.getDriver(), route.getVehicle());
                costs += excessCost(durationSeconds(route, transport));
            }
            costs += costPerUnassignedJob * solution.getUnassignedJobs().size();
            return costs;
        };
    }

    /**
     * The excess cost one insertion adds: the route's duration before against an estimate after
     * (drive to the new stop, its service time, drive on, minus the drive it replaces). An
     * estimate - waiting for a time window and the shift of the real start are ignored; the
     * {@link #objective} that accepts or rejects the solution is exact.
     */
    public SoftActivityConstraint insertionConstraint(VehicleRoutingTransportCosts costs) {
        return (JobInsertionContext context, TourActivity prevAct, TourActivity newAct, TourActivity nextAct,
                double prevActDepTime) -> {
            Driver driver = context.getNewDriver();
            Vehicle vehicle = context.getNewVehicle();
            double toNew = costs.getTransportTime(prevAct.getLocation(), newAct.getLocation(), prevActDepTime,
                    driver, vehicle);
            double newEnd = prevActDepTime + toNew + newAct.getOperationTime();
            double onward = costs.getTransportTime(newAct.getLocation(), nextAct.getLocation(), newEnd, driver, vehicle);
            double replaced = costs.getTransportTime(prevAct.getLocation(), nextAct.getLocation(), prevActDepTime,
                    driver, vehicle);
            double added = toNew + newAct.getOperationTime() + onward - replaced;
            double before = durationSeconds(context.getRoute(), costs);
            return excessCost(before + Math.max(0.0, added)) - excessCost(before);
        };
    }
}
