package hagrid.lausitz.drt;

import org.matsim.contrib.drt.optimizer.VehicleDataEntryFactoryImpl;
import org.matsim.contrib.drt.optimizer.VehicleEntry;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.load.DvrpLoadType;

/**
 * The native {@link VehicleDataEntryFactoryImpl} whose entries carry the ride-cap data of {@link RideCapVehicleEntry}
 * (runner key {@code drtEnforceRideCap}, {@link RideCapModule}). The entry content is the native one, unchanged.
 */
public final class RideCapEntryFactory extends VehicleDataEntryFactoryImpl {

    public RideCapEntryFactory(DvrpLoadType loadType) {
        super(loadType);
    }

    @Override
    public VehicleEntry create(DvrpVehicle vehicle, double currentTime) {
        VehicleEntry entry = super.create(vehicle, currentTime);
        return entry == null ? null : RideCapVehicleEntry.of(entry);
    }
}
