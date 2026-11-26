package hagrid.lausitz.freight;

import com.graphhopper.jsprit.core.algorithm.VehicleRoutingAlgorithm;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import com.graphhopper.jsprit.core.problem.solution.route.VehicleRoute;
import com.graphhopper.jsprit.core.problem.vehicle.Vehicle;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.util.Solutions;
import hagrid.core.routing.HAGRIDRouterUtils;
import hagrid.core.routing.SoftTourDuration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.network.Network;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Tour folding (probe, user idea 2026-11-26): the tour duration is a TARGET, and a tour is given
 * up when the depot's other tours can take its stops.
 *
 * <p><b>Why.</b> Under the hard cap jsprit already plans the fewest tours the cap allows
 * (METHODS-LOG 2.109), so the short left-over tours - 89 parcels of one depot in two tours, a
 * tour for three parcels - are forced by the cap, not chosen. Each tour costs the fleet an
 * approach to the depot and two capsule swaps that the tour plan does not see.
 *
 * <p><b>What it does,</b> per carrier, after the normal plan under the hard cap = target:
 * re-plan with ONE VEHICLE FEWER (finite fleet), a hard cap at the ceiling and a price on every
 * second beyond the target ({@link SoftTourDuration}); keep the result if every stop is still
 * served and its cost - fixed cost per tour, driving, excess - is lower; repeat. The price is
 * the vehicle's fixed cost spread over {@code excessBudget} seconds, so one saved tour is worth
 * that much excess in total (default one hour), less whatever the driving changes.
 *
 * <p>Switched on by {@value #CEILING_PROPERTY}; without it nothing here runs and the plan is the
 * one from before. Both properties enter the jsprit cache key ({@link JspritCacheKey}).
 * Single vehicle type only (the capsule); a carrier with several types is left as planned.
 */
final class TourFolding {

    private static final Logger LOG = LogManager.getLogger(TourFolding.class);

    /** Hard cap (seconds) of the folded plans, e.g. {@code -Dhagrid.jsprit.foldCeilingS=14400}. */
    static final String CEILING_PROPERTY = "hagrid.jsprit.foldCeilingS";
    /** Seconds of excess over the target that one saved tour is worth; default {@value #DEFAULT_EXCESS_BUDGET_S}. */
    static final String EXCESS_BUDGET_PROPERTY = "hagrid.jsprit.foldExcessBudgetS";
    static final double DEFAULT_EXCESS_BUDGET_S = 3600.0;

    private final int targetSeconds;
    private final int ceilingSeconds;
    private final double excessBudgetSeconds;

    TourFolding(int targetSeconds, int ceilingSeconds, double excessBudgetSeconds) {
        if (ceilingSeconds <= targetSeconds) {
            throw new IllegalArgumentException(CEILING_PROPERTY + "=" + ceilingSeconds
                    + " must be above the tour duration target " + targetSeconds);
        }
        if (!(excessBudgetSeconds > 0)) {
            throw new IllegalArgumentException(EXCESS_BUDGET_PROPERTY + " must be > 0, was " + excessBudgetSeconds);
        }
        this.targetSeconds = targetSeconds;
        this.ceilingSeconds = ceilingSeconds;
        this.excessBudgetSeconds = excessBudgetSeconds;
    }

    /** The folding the system properties ask for, or null when {@value #CEILING_PROPERTY} is unset. */
    static TourFolding fromSystem(int targetSeconds) {
        return from(System::getProperty, targetSeconds);
    }

    static TourFolding from(UnaryOperator<String> property, int targetSeconds) {
        String ceiling = property.apply(CEILING_PROPERTY);
        if (ceiling == null || ceiling.isBlank()) {
            return null;
        }
        String budget = property.apply(EXCESS_BUDGET_PROPERTY);
        try {
            return new TourFolding(targetSeconds, Integer.parseInt(ceiling.trim()),
                    budget == null || budget.isBlank() ? DEFAULT_EXCESS_BUDGET_S : Double.parseDouble(budget.trim()));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(CEILING_PROPERTY + " / " + EXCESS_BUDGET_PROPERTY
                    + " must be numbers, were '" + ceiling + "' / '" + budget + "'", e);
        }
    }

    /**
     * @param planned the carrier's plan under the hard cap = target (infinite fleet)
     * @return {@code planned}, or a plan with fewer tours that serves every stop at lower cost
     */
    VehicleRoutingProblemSolution fold(Carrier carrier, Network network, VRPTransportCosts costs,
                                       int jspritIterations, VehicleRoutingProblemSolution planned) {
        VehicleRoutingProblem base = HAGRIDRouterUtils.createRoutingProblem(carrier, network, costs);
        List<Vehicle> templates = new ArrayList<>(base.getVehicles());
        if (templates.size() != 1) {
            LOG.warn("tour folding skipped for carrier {}: {} vehicle types/vehicles, folding needs exactly one",
                    carrier.getId(), templates.size());
            return planned;
        }
        Vehicle template = templates.get(0);
        double fixedCost = template.getType().getVehicleCostParams().fix;
        if (!(fixedCost > 0)) {
            LOG.warn("tour folding skipped for carrier {}: the vehicle type has no fixed cost to trade against",
                    carrier.getId());
            return planned;
        }
        SoftTourDuration soft = new SoftTourDuration(targetSeconds, fixedCost / excessBudgetSeconds);
        double unassignedCost = 10.0 * fixedCost * Math.max(1, planned.getRoutes().size());

        VehicleRoutingProblemSolution best = planned;
        double bestCost = soft.objective(base, unassignedCost).getCosts(planned);
        int serviceCount = carrier.getServices().size();
        // one vehicle fewer than the best plan so far (a candidate may give up more than one tour)
        while (best.getRoutes().size() > 1) {
            int fleet = best.getRoutes().size() - 1;
            VehicleRoutingProblem vrp = finiteFleet(base, template, fleet);
            VehicleRoutingAlgorithm algorithm = HAGRIDRouterUtils.configureAlgorithm(
                    vrp, serviceCount, jspritIterations, null, 0.0, ceilingSeconds, soft);
            VehicleRoutingProblemSolution candidate = Solutions.bestOf(algorithm.searchSolutions());
            double cost = soft.objective(vrp, unassignedCost).getCosts(candidate);
            boolean complete = candidate.getUnassignedJobs().isEmpty();
            LOG.info("tour folding {}: {} -> {} tours, complete={}, cost {} -> {}, excess {} s, longest {} s",
                    carrier.getId(), best.getRoutes().size(), candidate.getRoutes().size(), complete,
                    Math.round(bestCost), Math.round(cost),
                    Math.round(soft.totalExcessSeconds(candidate, costs)), Math.round(longest(candidate, costs)));
            if (!complete || cost >= bestCost) {
                break;
            }
            best = candidate;
            bestCost = cost;
        }
        if (best != planned) {
            LOG.info("tour folding {}: {} tours instead of {} (target {} s, ceiling {} s, excess budget {} s per tour)",
                    carrier.getId(), best.getRoutes().size(), planned.getRoutes().size(), targetSeconds,
                    ceilingSeconds, Math.round(excessBudgetSeconds));
        }
        return best;
    }

    /** The carrier's jobs and costs with exactly {@code fleet} copies of its one vehicle. */
    private static VehicleRoutingProblem finiteFleet(VehicleRoutingProblem base, Vehicle template, int fleet) {
        VehicleRoutingProblem.Builder builder = VehicleRoutingProblem.Builder.newInstance()
                .setFleetSize(VehicleRoutingProblem.FleetSize.FINITE)
                .setRoutingCost(base.getTransportCosts())
                .setActivityCosts(base.getActivityCosts());
        builder.addAllJobs(base.getJobs().values());
        for (int i = 0; i < fleet; i++) {
            builder.addVehicle(VehicleImpl.Builder.newInstance(template.getId() + "_f" + i)
                    .setType(template.getType())
                    .setStartLocation(template.getStartLocation())
                    .setEndLocation(template.getEndLocation())
                    .setEarliestStart(template.getEarliestDeparture())
                    .setLatestArrival(template.getLatestArrival())
                    .setReturnToDepot(template.isReturnToDepot())
                    .build());
        }
        return builder.build();
    }

    private static double longest(VehicleRoutingProblemSolution solution, VRPTransportCosts costs) {
        double max = 0.0;
        for (VehicleRoute route : solution.getRoutes()) {
            max = Math.max(max, SoftTourDuration.durationSeconds(route, costs));
        }
        return max;
    }
}
