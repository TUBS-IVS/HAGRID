package hagrid.lausitz.shareduse;

import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.schedule.DrtStopTask;
import org.matsim.contrib.drt.stops.ParallelStopTimeCalculator;
import org.matsim.contrib.drt.stops.PassengerStopDurationProvider;
import org.matsim.contrib.drt.stops.StopTimeCalculator;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;

/**
 * The 1c stop-time calculator with the runner key {@code depotLoading} (spec 2026-11-17 section 4.13
 * SU-03, decision 7.5 e): passenger and parcel durations from the {@code paxStopTimes} provider
 * ({@link SharedUseStopDurationProvider}), pickups and dropoffs of one stop in parallel, the parcel
 * floor on every stop that serves a parcel - and, with {@code additive}, depot loading that adds up
 * over the parcel segments of one stop instead of taking their maximum.
 *
 * <p><b>Stateless, by construction.</b> MATSim calls a stop-time calculator when it EVALUATES every
 * candidate ({@code InsertionDetourTimeCalculator}), when it COMMITS the winner
 * ({@code DefaultRequestInsertionScheduler}: the request is added to the stop first, then the end time is
 * set from {@code updateEndTimeForPickup}) and when it SHIFTS stops ({@code DrtStayTaskEndTimeCalculator}
 * via {@code ScheduleTimingUpdater}). A calculator that remembered which segments it has seen would count
 * an evaluated-but-rejected candidate, or count the winner twice. This one reads only the stop's current
 * begin, end and pickup requests, the insertion time and the request; every call is a pure function of
 * those.
 *
 * <p><b>How the five methods map ({@code additive}).</b>
 * <ul>
 *   <li>{@code initEndTimeForPickup} / {@code initEndTimeForDropoff} - a NEW stop: stop begin + the
 *       request's own time (depot load, door dwell, passenger time), under the parcel floor. Identical to
 *       {@code parallel}: one segment has nothing to add up with.</li>
 *   <li>{@code updateEndTimeForPickup}, parcel request - a segment joins an existing stop. If the stop
 *       already holds ANOTHER parcel pickup (matched by request id, so evaluation and commit agree), it
 *       loads from {@code max(current stop end, insertionTime)}; otherwise - a passenger stop, or a stop
 *       with parcel drop-offs only - from {@code max(stop begin, insertionTime)}, parallel to the
 *       passengers' boarding and alighting (spec SU-03). Load time {@link SharedUse#depotPickupSeconds(int)}
 *       via the provider, so still capped at 600 s per segment. The stop end becomes the maximum of that
 *       load end, the parallel passenger end and stop begin + floor. Behind another segment the rule is
 *       conservative by up to the floor: a segment that joins while the stop only waits out its 60 s
 *       floor loads after it (the 90 s instead of 60 s case in the test) - in exchange no segment can be
 *       booked twice.</li>
 *   <li>{@code updateEndTimeForPickup}, passenger request, and {@code updateEndTimeForDropoff} - as under
 *       {@code parallel}: boarding and alighting run in parallel to the loading ({@code additive} changes
 *       no passenger time).</li>
 *   <li>{@code shiftEndTime} - as under {@code parallel}: the accumulated duration {@code end - begin}
 *       moves with the stop. It is NOT rebuilt from the raw sum of the loads, which would drop the extra
 *       wait the rule above booked and make a shifted stop shorter than the committed one.</li>
 * </ul>
 * With {@code additive = false} every method is exactly {@link ParcelFloorStopTimeCalculator} over
 * {@link ParallelStopTimeCalculator}, the B4 chain (the equivalence test pins it).
 *
 * <p>The χ-gate's {@code marginal} form ({@link ChiGateInsertionCostCalculator}) subtracts the stop-end
 * change THIS calculator produces, so the gate and the schedule cannot disagree about the dwell.
 */
public final class SharedUseStopTimeCalculator implements StopTimeCalculator {

    private final PassengerStopDurationProvider durations;
    private final boolean additive;
    /** The {@code parallel} calculator: parcel floor over MATSim's parallel stop timing. */
    private final StopTimeCalculator parallel;

    /**
     * @param paxDurations the {@code paxStopTimes} provider (legacy or harmann); it also prices parcels
     * @param parcelFloorS production: {@link SharedUse#PARCEL_STOP_FLOOR_S}
     * @param additive     {@code depotLoading=additive}; false = {@code parallel}
     */
    public SharedUseStopTimeCalculator(PassengerStopDurationProvider paxDurations, double parcelFloorS,
                                       boolean additive) {
        this.durations = paxDurations;
        this.additive = additive;
        this.parallel = new ParcelFloorStopTimeCalculator(new ParallelStopTimeCalculator(paxDurations), parcelFloorS);
    }

    @Override
    public double initEndTimeForPickup(DvrpVehicle vehicle, double beginTime, DrtRequest request) {
        return parallel.initEndTimeForPickup(vehicle, beginTime, request);
    }

    @Override
    public double updateEndTimeForPickup(DvrpVehicle vehicle, DrtStopTask stop, double insertionTime,
                                         DrtRequest request) {
        double end = parallel.updateEndTimeForPickup(vehicle, stop, insertionTime, request);
        if (!additive || !ChiGateInsertionCostCalculator.isParcel(request)) {
            return end;
        }
        // Loading runs parallel to passenger boarding/alighting (spec SU-03): with no OTHER parcel pickup at
        // the stop the segment loads from the stop begin; behind another segment it queues after the stop end.
        double loadFrom = hasOtherParcelPickup(stop, request)
                ? Math.max(stop.getEndTime(), insertionTime)
                : Math.max(stop.getBeginTime(), insertionTime);
        return Math.max(end, loadFrom + durations.calcPickupDuration(vehicle, request));
    }

    /**
     * Whether {@code stop} holds a parcel pickup other than {@code request} itself. Matched by request id:
     * at evaluation the request is not in the stop yet, at commit {@code DefaultRequestInsertionScheduler}
     * has already added it - both must give the same answer, so its own entry never counts.
     */
    private static boolean hasOtherParcelPickup(DrtStopTask stop, DrtRequest request) {
        for (var e : stop.getPickupRequests().entrySet()) {
            if (!e.getKey().equals(request.getId()) && ChiGateInsertionCostCalculator.isParcel(e.getValue().getRequest())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public double initEndTimeForDropoff(DvrpVehicle vehicle, double beginTime, DrtRequest request) {
        return parallel.initEndTimeForDropoff(vehicle, beginTime, request);
    }

    @Override
    public double updateEndTimeForDropoff(DvrpVehicle vehicle, DrtStopTask stop, double insertionTime,
                                          DrtRequest request) {
        return parallel.updateEndTimeForDropoff(vehicle, stop, insertionTime, request);
    }

    @Override
    public double shiftEndTime(DvrpVehicle vehicle, DrtStopTask stop, double beginTime) {
        return parallel.shiftEndTime(vehicle, stop, beginTime);
    }
}
