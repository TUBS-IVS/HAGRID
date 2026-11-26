package hagrid.lausitz.shareduse;

import org.matsim.contrib.drt.passenger.AcceptedDrtRequest;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.schedule.DrtStopTask;
import org.matsim.contrib.drt.stops.MinimumStopDurationAdapter;
import org.matsim.contrib.drt.stops.StopTimeCalculator;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;

/**
 * {@code MinimumStopDurationAdapter} for parcel stops only (spec 2026-11-17 section 4.4,
 * {@code paxStopTimes=harmann} in 1c): a stop that serves a parcel - the request being inserted or
 * any request already at the stop - lasts at least {@code parcelFloorS}; a passenger-only stop
 * keeps the delegate's time (28 s boarding / 18 s alighting). Where the floor applies, MATSim's own
 * {@link MinimumStopDurationAdapter} applies it (pickup from the stop begin, dropoff from the insertion
 * time), so parcel stops time out exactly as under {@code legacy}; this class only decides WHERE.
 */
public final class ParcelFloorStopTimeCalculator implements StopTimeCalculator {

    private final StopTimeCalculator delegate;
    /** The delegate under MATSim's floor rules, used for every stop that serves a parcel. */
    private final StopTimeCalculator floored;

    /**
     * @param parcelFloorS production: {@link SharedUse#PARCEL_STOP_FLOOR_S}, the value the χ-gate nets
     */
    public ParcelFloorStopTimeCalculator(StopTimeCalculator delegate, double parcelFloorS) {
        this.delegate = delegate;
        this.floored = new MinimumStopDurationAdapter(delegate, parcelFloorS);
    }

    @Override
    public double initEndTimeForPickup(DvrpVehicle vehicle, double beginTime, DrtRequest request) {
        return (ChiGateInsertionCostCalculator.isParcel(request) ? floored : delegate)
                .initEndTimeForPickup(vehicle, beginTime, request);
    }

    @Override
    public double updateEndTimeForPickup(DvrpVehicle vehicle, DrtStopTask stop, double insertionTime,
                                         DrtRequest request) {
        return (servesParcel(stop, request) ? floored : delegate)
                .updateEndTimeForPickup(vehicle, stop, insertionTime, request);
    }

    @Override
    public double initEndTimeForDropoff(DvrpVehicle vehicle, double beginTime, DrtRequest request) {
        return (ChiGateInsertionCostCalculator.isParcel(request) ? floored : delegate)
                .initEndTimeForDropoff(vehicle, beginTime, request);
    }

    @Override
    public double updateEndTimeForDropoff(DvrpVehicle vehicle, DrtStopTask stop, double insertionTime,
                                          DrtRequest request) {
        return (servesParcel(stop, request) ? floored : delegate)
                .updateEndTimeForDropoff(vehicle, stop, insertionTime, request);
    }

    @Override
    public double shiftEndTime(DvrpVehicle vehicle, DrtStopTask stop, double beginTime) {
        return (servesParcel(stop) ? floored : delegate).shiftEndTime(vehicle, stop, beginTime);
    }

    private static boolean servesParcel(DrtStopTask stop, DrtRequest request) {
        return ChiGateInsertionCostCalculator.isParcel(request) || servesParcel(stop);
    }

    private static boolean servesParcel(DrtStopTask stop) {
        for (AcceptedDrtRequest r : stop.getPickupRequests().values()) {
            if (ChiGateInsertionCostCalculator.isParcel(r.getRequest())) {
                return true;
            }
        }
        for (AcceptedDrtRequest r : stop.getDropoffRequests().values()) {
            if (ChiGateInsertionCostCalculator.isParcel(r.getRequest())) {
                return true;
            }
        }
        return false;
    }
}
