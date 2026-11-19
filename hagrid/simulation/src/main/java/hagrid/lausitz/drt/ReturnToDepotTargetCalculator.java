package hagrid.lausitz.drt;

import org.matsim.contrib.common.zones.Zone;
import org.matsim.contrib.drt.optimizer.rebalancing.targetcalculator.RebalancingTargetCalculator;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;

import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * Time-switched rebalancing target: before {@code returnStart}, delegates to a
 * demand-based calculator (idle vehicles flow toward demand). From
 * {@code returnStart} onward, each depot zone asks for exactly its CAPACITY, so the
 * MinCostFlow relocator fills the nearest depot first and overflows to the next
 * once it is full — instead of an uncapped pull that legally parks the whole
 * fleet at one depot.
 *
 * <p><b>What this does in a Lausitz run.</b> MATSim only relocates idle vehicles with
 * {@code serviceEndTime > now + minServiceTime} ({@code RebalancingUtils.groupRebalancableVehicles};
 * {@code minServiceTime} is left at its default of 3600 s). With service end 86400 s, return
 * start 81000 s and a rebalancing interval of 1800 s, exactly ONE rebalancing tick (22:30)
 * moves vehicles toward the depots; at 23:00 and 23:30 every vehicle is excluded. The
 * relocation target is the most central link of the depot's zone
 * ({@code TargetLinkSelection.mostCentral}), not the depot link itself. Vehicles busy at
 * that tick stay where their last stop is. No KPI fallback adds the missing return distance.
 *
 * <p>That describes the DRT operating window OFF (the default). With the window on
 * ({@code drtLastPickup}, {@link ServiceWindow}) {@code returnStart} is the window's homing start and
 * {@link DepotHomingStrategy} replaces the strategy from then on: every idle vehicle drives to its own
 * depot link at every tick, so this calculator only ever answers before {@code returnStart}.
 */
public final class ReturnToDepotTargetCalculator implements RebalancingTargetCalculator {

    private final RebalancingTargetCalculator daytime;
    private final Map<Zone, Double> depotCapacities;
    private final double returnStart;

    public ReturnToDepotTargetCalculator(RebalancingTargetCalculator daytime,
                                         Map<Zone, Double> depotCapacities, double returnStart) {
        this.daytime = daytime;
        this.depotCapacities = depotCapacities;
        this.returnStart = returnStart;
    }

    @Override
    public ToDoubleFunction<Zone> calculate(double timeStep, Map<Zone, List<DvrpVehicle>> vehiclesByZone) {
        if (timeStep < returnStart) {
            return daytime.calculate(timeStep, vehiclesByZone);
        }
        return zone -> depotCapacities.getOrDefault(zone, 0.0);
    }
}
