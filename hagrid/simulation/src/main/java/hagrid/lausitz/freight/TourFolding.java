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

/**
 * Tour folding (user idea 2026-11-26; part of the v2 base configuration of 1d): the tour duration is
 * a TARGET, and a tour is given up when the depot's other tours can take its stops.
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
 * <p>Switched on by the runner key {@code tourFoldCeilingS} (budget: {@code tourFoldBudgetS}); without
 * it nothing here runs and the plan is the one from before. Both reach this class as components of
 * {@link LmdPreprocessInputs} and so enter the jsprit cache key ({@link JspritCacheKey}).
 * Measured on the L3r spec: 51 instead of 54 tours (METHODS-LOG 2.110).
 * Single vehicle type only (the capsule); a carrier with several vehicles or without a fixed cost
 * fails, because the run would otherwise be labelled as folded without being it.
 *
 * <p>A carrier whose normal plan already leaves stops unassigned is never folded: every candidate is
 * incomplete too. The ceiling is not used to rescue such stops (Lausitz has none).
 */
final class TourFolding {

    private static final Logger LOG = LogManager.getLogger(TourFolding.class);

    private final int targetSeconds;
    private final int ceilingSeconds;
    private final double excessBudgetSeconds;

    TourFolding(int targetSeconds, int ceilingSeconds, double excessBudgetSeconds) {
        if (ceilingSeconds <= targetSeconds) {
            throw new IllegalArgumentException("tour fold ceiling " + ceilingSeconds
                    + " s must be above the tour duration target " + targetSeconds + " s");
        }
        if (!(excessBudgetSeconds > 0)) {
            throw new IllegalArgumentException("tour fold budget must be > 0 s, was " + excessBudgetSeconds);
        }
        this.targetSeconds = targetSeconds;
        this.ceilingSeconds = ceilingSeconds;
        this.excessBudgetSeconds = excessBudgetSeconds;
    }

    /** The folding {@code in} asks for, or null when it asks for none. */
    static TourFolding of(LmdPreprocessInputs in) {
        if (in.tourFoldCeilingSeconds() == null) {
            return null;
        }
        return new TourFolding(in.maxTourDurationSeconds(), in.tourFoldCeilingSeconds(), in.tourFoldBudgetSeconds());
    }

    /**
     * @param planned the carrier's plan under the hard cap = target (infinite fleet)
     * @return {@code planned}, or a plan with fewer tours that serves every stop at lower cost
     */
    VehicleRoutingProblemSolution fold(Carrier carrier, Network network, VRPTransportCosts costs,
                                       int jspritIterations, VehicleRoutingProblemSolution planned) {
        VehicleRoutingProblem base = HAGRIDRouterUtils.createRoutingProblem(carrier, network, costs);
        List<Vehicle> templates = new ArrayList<>(base.getVehicles());
        // Folding that is asked for but cannot run fails: run_metadata.json and the jsprit cache key
        // say "folded", so a plan that silently is not would be mislabelled (review 2026-11-27, M1).
        if (templates.size() != 1) {
            throw new IllegalStateException("tour folding (tourFoldCeilingS) needs exactly one vehicle per"
                    + " carrier, carrier " + carrier.getId() + " has " + templates.size());
        }
        Vehicle template = templates.get(0);
        double fixedCost = template.getType().getVehicleCostParams().fix;
        if (!(fixedCost > 0)) {
            throw new IllegalStateException("tour folding (tourFoldCeilingS) trades the vehicle's fixed cost"
                    + " against excess time, the vehicle type of carrier " + carrier.getId() + " has none");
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
            // jsprit holds the ceiling as an insertion constraint; checked here so that "no folded tour
            // is longer than the ceiling" does not rest on that alone (review 2026-11-27, M2)
            boolean withinCeiling = longest(candidate, costs) <= ceilingSeconds + 1e-6;
            LOG.info("tour folding {}: {} -> {} tours, complete={}, cost {} -> {}, excess {} s, longest {} s",
                    carrier.getId(), best.getRoutes().size(), candidate.getRoutes().size(), complete,
                    Math.round(bestCost), Math.round(cost),
                    Math.round(soft.totalExcessSeconds(candidate, costs)), Math.round(longest(candidate, costs)));
            if (!complete || !withinCeiling || cost >= bestCost) {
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
