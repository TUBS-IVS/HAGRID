package hagrid.lausitz.drt;

import hagrid.lausitz.shareduse.SharedUse;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.drt.optimizer.VehicleEntry;
import org.matsim.contrib.drt.optimizer.Waypoint;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DetourTimeInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionGenerator.Insertion;
import org.matsim.contrib.drt.passenger.AcceptedDrtRequest;
import org.matsim.contrib.drt.schedule.DrtStopTask;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.schedule.Task;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A native {@link VehicleEntry} (content unchanged) plus, precomputed once per entry, every capped request in the
 * vehicle's schedule (runner key {@code drtEnforceRideCap}, {@link RideCapModule}): where its ride starts, at which
 * stop it ends, and how much longer it may still become.
 *
 * <p><b>Ride.</b> Planned arrival at the dropoff stop minus the departure of the pickup stop, the convention of the
 * native check for the request being inserted ({@code CostCalculationStrategy.RejectSoftConstraintViolations}:
 * {@code dropoff.arrivalTime - pickup.departureTime}). The pickup is
 * <ul>
 *   <li>a stop of this entry (scheduled, not yet picked up): its planned departure;</li>
 *   <li>the started stop task the entry begins with: its end time ({@code Waypoint.Start} time);</li>
 *   <li>an earlier, performed stop task (on board): its end time, the actual departure, found once per entry by a
 *       backward scan of the schedule that stops when every such passenger is found.</li>
 * </ul>
 * The budget is {@code max(0, maxRideDuration - planned ride)}: a passenger already over its cap (travel-time
 * deviations, or the native acceptance of a ride a few seconds over) may not grow further, the same rule
 * {@code Waypoint.Stop.getMaxTimeConstraint} applies to an already delayed stop.
 *
 * <p><b>Capped.</b> Passenger requests with a finite maxRideDuration: no passenger id is a {@code parcel_} person (1c
 * parcels keep their own constraints). Requests without a cap (+Inf) cost nothing.
 *
 * <p><b>Check, O(stops + capped requests) per insertion.</b> {@link #violatesRideCap} shifts the stops exactly as the
 * insertion's own {@link DetourTimeInfo} says (it already holds the stop-duration model of the modal
 * {@code StopTimeCalculator}): stops before the pickup insertion point keep their times, stops after it are delayed by
 * {@code pickupTimeLoss}, stops after the dropoff point by the remaining pickup loss plus {@code dropoffTimeLoss}
 * (stay times before a stop absorb delay as in {@code InsertionDetourTimeCalculator
 * .calculateRemainingPickupTimeLossAtDropoff}). A pickup or dropoff merged into an existing stop (same link as the
 * previous waypoint, the native test) does not move that stop's arrival but extends its departure, which shortens,
 * not lengthens, the rides that start there.
 */
public final class RideCapVehicleEntry extends VehicleEntry {

    /** Pickup reference: the started stop task the entry begins with. */
    static final int START = -1;
    /** Pickup reference: a performed stop task before the current one (passenger on board). */
    static final int PAST = -2;

    /** Per capped request: stop index of its pickup in {@link #stops}, or {@link #START} / {@link #PAST}. */
    private final int[] pickupStop;
    /** Per capped request: stop index of its dropoff in {@link #stops}. */
    private final int[] dropoffStop;
    /** Per capped request: max(0, maxRideDuration - planned ride). */
    private final double[] budget;
    /** Highest dropoff stop index of any capped request (-1: none): an insertion point after it stretches no ride. */
    private final int maxDropoffStop;

    private RideCapVehicleEntry(VehicleEntry that, int[] pickupStop, int[] dropoffStop, double[] budget) {
        super(that);
        this.pickupStop = pickupStop;
        this.dropoffStop = dropoffStop;
        this.budget = budget;
        int max = -1;
        for (int d : dropoffStop) {
            max = Math.max(max, d);
        }
        this.maxDropoffStop = max;
    }

    /** Whether the ride cap applies to {@code request}: a passenger request (no {@code parcel_} person) with a finite cap. */
    static boolean isCapped(AcceptedDrtRequest request) {
        if (!Double.isFinite(request.getMaxRideDuration())) {
            return false;
        }
        for (Id<Person> id : request.getPassengerIds()) {
            if (SharedUse.isParcelPerson(id.toString())) {
                return false;
            }
        }
        return true;
    }

    /** The entry with the ride-cap data of its schedule. */
    public static RideCapVehicleEntry of(VehicleEntry entry) {
        List<Waypoint.Stop> stops = entry.stops;
        if (stops.isEmpty()) {
            // no dropoff ahead, so nobody to cap (the common case of an idle vehicle)
            return new RideCapVehicleEntry(entry, new int[0], new int[0], new double[0]);
        }
        Map<Id<Request>, Integer> pickupIndex = new HashMap<>();
        for (int k = 0; k < stops.size(); k++) {
            for (AcceptedDrtRequest r : stops.get(k).task.getPickupRequests().values()) {
                pickupIndex.put(r.getId(), k);
            }
        }
        Task startTask = entry.start.task.orElse(null);
        DrtStopTask startStop = startTask instanceof DrtStopTask s ? s : null;

        List<int[]> refs = new ArrayList<>();        // {pickupStop, dropoffStop}
        List<AcceptedDrtRequest> reqs = new ArrayList<>();
        Map<Id<Request>, Integer> onBoard = new HashMap<>();   // request -> position in refs
        for (int k = 0; k < stops.size(); k++) {
            for (AcceptedDrtRequest r : stops.get(k).task.getDropoffRequests().values()) {
                if (!isCapped(r)) {
                    continue;
                }
                Integer a = pickupIndex.get(r.getId());
                int ref;
                if (a != null) {
                    ref = a;
                } else if (startStop != null && startStop.getPickupRequests().containsKey(r.getId())) {
                    ref = START;
                } else {
                    ref = PAST;
                    onBoard.put(r.getId(), refs.size());
                }
                refs.add(new int[]{ref, k});
                reqs.add(r);
            }
        }

        int n = refs.size();
        int[] pickup = new int[n];
        int[] dropoff = new int[n];
        double[] pickupDeparture = new double[n];
        for (int i = 0; i < n; i++) {
            pickup[i] = refs.get(i)[0];
            dropoff[i] = refs.get(i)[1];
            if (pickup[i] >= 0) {
                pickupDeparture[i] = stops.get(pickup[i]).getDepartureTime();
            } else if (pickup[i] == START) {
                pickupDeparture[i] = entry.start.getDepartureTime();
            }
        }
        if (!onBoard.isEmpty()) {
            // On board: the actual departure of the performed pickup stop, newest tasks first.
            List<? extends Task> tasks = entry.vehicle.getSchedule().getTasks();
            int from = startTask != null ? startTask.getTaskIdx() - 1 : tasks.size() - 1;
            int missing = onBoard.size();
            for (int t = from; t >= 0 && missing > 0; t--) {
                if (tasks.get(t) instanceof DrtStopTask stop) {
                    for (Id<Request> id : stop.getPickupRequests().keySet()) {
                        Integer i = onBoard.get(id);
                        if (i != null) {
                            pickupDeparture[i] = stop.getEndTime();
                            missing--;
                        }
                    }
                }
            }
            if (missing > 0) {
                throw new IllegalStateException("drtEnforceRideCap: vehicle " + entry.vehicle.getId() + " carries "
                        + missing + " passenger(s) whose pickup stop is not in its schedule: " + onBoard.keySet());
            }
        }
        double[] budget = new double[n];
        for (int i = 0; i < n; i++) {
            double plannedRide = stops.get(dropoff[i]).getArrivalTime() - pickupDeparture[i];
            budget[i] = Math.max(0.0, reqs.get(i).getMaxRideDuration() - plannedRide);
        }
        return new RideCapVehicleEntry(entry, pickup, dropoff, budget);
    }

    /** Number of capped requests in the schedule (tests). */
    int cappedRequests() {
        return pickupStop.length;
    }

    /**
     * Whether {@code insertion} pushes a capped request already in this schedule past its maxRideDuration.
     *
     * @param insertion an insertion into THIS entry
     * @param info      its detour times (exact stage, or the admissible pre-filter's estimates)
     */
    public boolean violatesRideCap(Insertion insertion, DetourTimeInfo info) {
        int p = insertion.pickup.index;
        int q = insertion.dropoff.index;
        if (p > maxDropoffStop) {
            return false;   // nothing capped (max = -1), or the whole insertion lies after every capped dropoff
        }
        int m = stops.size();
        double pickupLoss = info.pickupDetourInfo.pickupTimeLoss;
        double dropoffLoss = info.dropoffDetourInfo.dropoffTimeLoss;

        // arrival delay of every stop from the pickup insertion point on
        double[] delay = new double[m];
        double carry = pickupLoss;
        for (int k = p; k < m; k++) {
            if (k == q) {
                carry = (q == p ? pickupLoss : carry) + dropoffLoss;
            } else if (k > p) {
                carry = Math.max(carry - getPrecedingStayTime(k), 0.0);
            }
            delay[k] = carry;
        }

        // a new pickup merged into the waypoint before it (an existing stop, or the started stop task)
        boolean pickupMerged = insertion.pickup.newWaypoint.getLink() == insertion.pickup.previousWaypoint.getLink();
        double pickupMergeExtension = pickupMerged
                ? Math.max(0.0, info.pickupDetourInfo.departureTime - insertion.pickup.previousWaypoint.getDepartureTime())
                : 0.0;
        // a new dropoff merged into the stop before it (only when not directly after the new pickup)
        boolean dropoffMerged = q > p
                && insertion.dropoff.newWaypoint.getLink() == insertion.dropoff.previousWaypoint.getLink();

        for (int i = 0; i < pickupStop.length; i++) {
            int d = dropoffStop[i];
            if (d < p) {
                continue;   // dropped off before the insertion point: unaffected
            }
            int a = pickupStop[i];
            double departureDelay;
            if (a == PAST) {
                departureDelay = 0.0;
            } else if (a == START) {
                departureDelay = p == 0 ? pickupMergeExtension : 0.0;
            } else if (a < p) {
                departureDelay = a == p - 1 ? pickupMergeExtension : 0.0;
            } else {
                departureDelay = delay[a] + (dropoffMerged && a == q - 1 ? dropoffLoss : 0.0);
            }
            if (delay[d] - departureDelay > budget[i]) {
                return true;
            }
        }
        return false;
    }
}
