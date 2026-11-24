package hagrid.lausitz.drt;

import org.matsim.contrib.drt.optimizer.insertion.CostCalculationStrategy;
import org.matsim.contrib.drt.optimizer.insertion.InsertionCostCalculator;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DetourTimeInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionGenerator;
import org.matsim.contrib.drt.passenger.DrtRequest;

import java.util.Objects;

/**
 * The native {@link CostCalculationStrategy} plus the ride-time cap for passengers already in the schedule (runner key
 * {@code drtEnforceRideCap}, {@link RideCapModule}): an insertion the native strategy accepts is infeasible when it
 * pushes such a passenger past its own maxRideDuration ({@link RideCapVehicleEntry#violatesRideCap}). The native
 * cost is returned unchanged otherwise, so the choice among feasible insertions is the native one.
 */
public final class RideCapCostCalculationStrategy implements CostCalculationStrategy {

    private final CostCalculationStrategy delegate;

    public RideCapCostCalculationStrategy(CostCalculationStrategy delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    /** The native strategy this one wraps (wiring tests). */
    public CostCalculationStrategy delegate() {
        return delegate;
    }

    @Override
    public double calcCost(DrtRequest request, InsertionGenerator.Insertion insertion, DetourTimeInfo detourTimeInfo) {
        double cost = delegate.calcCost(request, insertion, detourTimeInfo);
        if (cost == InsertionCostCalculator.INFEASIBLE_SOLUTION_COST || insertion == null) {
            return cost;
        }
        if (!(insertion.vehicleEntry instanceof RideCapVehicleEntry entry)) {
            // A concept whose entries do not come from RideCapEntryFactory would run uncapped without any error.
            throw new IllegalStateException("drtEnforceRideCap: the vehicle entry of " + insertion.vehicleEntry.vehicle
                    .getId() + " is a " + insertion.vehicleEntry.getClass().getName() + ", not a RideCapVehicleEntry;"
                    + " the modal VehicleDataEntryFactoryImpl override of RideCapModule was bypassed");
        }
        return entry.violatesRideCap(insertion, detourTimeInfo) ? InsertionCostCalculator.INFEASIBLE_SOLUTION_COST : cost;
    }
}
