package hagrid.lausitz.drt;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingStrategy;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.path.VrpPathWithTravelData;
import org.matsim.contrib.dvrp.path.VrpPaths;
import org.matsim.contrib.dvrp.schedule.StayTask;
import org.matsim.core.router.speedy.SpeedyALTFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Homing to the vehicle's OWN depot with the DRT operating window on (spec 2026-11-17 section 4.5 step
 * 3, decision 7.5 b). Before {@code homingStart} the daytime strategy decides (MinCostFlow, where
 * MATSim's native {@code minServiceTime} filter of {@code RebalancingUtils} still applies). From
 * {@code homingStart} on, every idle vehicle not yet there is sent to its start link - the link of its
 * depot (the fleet starts every vehicle on its depot's link) - not to the most central link of a zone
 * and not to the nearest depot.
 *
 * <p>The optimizer hands this strategy the raw stream of idle vehicles ({@code DefaultDrtOptimizer}
 * filters only {@code isIdle}); the remaining-service filter is done here: a relocation is planned
 * only when its arrival, computed exactly as {@code EmptyVehicleRelocator} computes it (same path
 * convention, the DVRP travel time and disutility), lies strictly before the vehicle's service end.
 * Otherwise the native relocator would drop it silently; here it is logged.
 */
public final class DepotHomingStrategy implements RebalancingStrategy {

    private static final Logger LOG = LogManager.getLogger(DepotHomingStrategy.class);

    private final RebalancingStrategy daytime;
    private final double homingStart;
    private final TravelTime travelTime;
    private final LeastCostPathCalculator router;

    public DepotHomingStrategy(RebalancingStrategy daytime, double homingStart, Network network,
                               TravelTime travelTime, TravelDisutility travelDisutility) {
        this.daytime = daytime;
        this.homingStart = homingStart;
        this.travelTime = travelTime;
        this.router = new SpeedyALTFactory().createPathCalculator(network, travelDisutility, travelTime);
    }

    @Override
    public List<Relocation> calcRelocations(Stream<? extends DvrpVehicle> rebalancableVehicles, double time) {
        if (time < homingStart) {
            return daytime.calcRelocations(rebalancableVehicles, time);
        }
        List<Relocation> relocations = new ArrayList<>();
        rebalancableVehicles.forEach(v -> {
            Link current = ((StayTask) v.getSchedule().getCurrentTask()).getLink();
            Link depot = v.getStartLink();
            if (current == depot) {
                return;
            }
            VrpPathWithTravelData path = VrpPaths.calcAndCreatePath(current, depot, time, router, travelTime);
            if (path.getArrivalTime() < v.getServiceEndTime()) {
                relocations.add(new Relocation(v, depot));
            } else {
                LOG.warn("DRT homing: vehicle {} on link {} cannot reach its depot link {} before its service end"
                                + " {} (arrival {}) - stays; its way home counts as residual",
                        v.getId(), current.getId(), depot.getId(), v.getServiceEndTime(), path.getArrivalTime());
            }
        });
        return relocations;
    }
}
