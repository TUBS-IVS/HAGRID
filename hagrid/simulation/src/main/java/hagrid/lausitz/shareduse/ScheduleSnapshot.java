package hagrid.lausitz.shareduse;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.drt.passenger.AcceptedDrtRequest;
import org.matsim.contrib.drt.schedule.DrtStopTask;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.schedule.Schedule;
import org.matsim.contrib.dvrp.schedule.Task;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The requests in one vehicle's remaining schedule and when each of them is picked up and
 * dropped off. Two snapshots, one taken before and one after a parcel insertion was written
 * into the schedule, say what the insertion costs the people already planned on that vehicle
 * ({@link #effectOf}).
 *
 * <p><b>Why the schedule and not the insertion's own numbers.</b> MATSim's
 * {@code DetourTimeInfo} gives the time the VEHICLE loses. What a passenger loses depends on
 * where their stops lie relative to the two inserted ones and on waiting time a stop may
 * absorb; reading both schedules takes the times the scheduler actually wrote instead of
 * re-deriving them.
 *
 * <p><b>Who is "aboard".</b> A request whose pickup lies in a stop that has not started yet is
 * <em>scheduled</em>; every other request with a dropoff ahead is <em>aboard</em> - including
 * a passenger boarding at the stop the vehicle is standing at. A request dropped off at that
 * running stop is leaving and is not affected any more.
 *
 * <p><b>Delay.</b> The shift of the BEGIN of the request's dropoff stop (its arrival), in
 * seconds; for a scheduled request additionally the shift of the begin of its pickup stop. A
 * request of several people counts once per person, in number and in delay. Values are not
 * clamped: the scheduler re-times the tasks behind the insertion, so a shift is what the two
 * schedules say.
 */
final class ScheduleSnapshot {

    /** {@code pickupBegin} is NaN for a request that is aboard. */
    private record Booking(double pickupBegin, double dropoffBegin, int persons, boolean parcel) {
    }

    /**
     * Delays one insertion causes, summed over the people ({@code pax*}) and the other parcel
     * segments in the vehicle's schedule. All delays in person-seconds / segment-seconds.
     */
    record Effect(int paxAboard, double paxAboardDelay, int paxScheduled, double paxScheduledDelay,
                  double paxScheduledWaitDelay, int segmentsOther, double segmentsOtherDelay) {
    }

    private final Map<Id<Request>, Booking> bookings;
    private final int stopsAhead;
    /** End of the last stop ahead, else of the running stop, else NaN (nothing planned). */
    private final double lastStopEnd;

    private ScheduleSnapshot(Map<Id<Request>, Booking> bookings, int stopsAhead, double lastStopEnd) {
        this.bookings = bookings;
        this.stopsAhead = stopsAhead;
        this.lastStopEnd = lastStopEnd;
    }

    /** The remaining schedule of {@code vehicle}: its running stop (if it stands at one) and the stops ahead. */
    static ScheduleSnapshot of(DvrpVehicle vehicle) {
        Schedule schedule = vehicle.getSchedule();
        DrtStopTask running = null;
        int from = 0;
        switch (schedule.getStatus()) {
            case STARTED -> {
                Task current = schedule.getCurrentTask();
                from = current.getTaskIdx() + 1;
                if (current instanceof DrtStopTask stop) {
                    running = stop;
                }
            }
            case COMPLETED -> from = schedule.getTaskCount();
            default -> from = 0; // PLANNED, UNPLANNED: nothing has started
        }
        List<DrtStopTask> ahead = new ArrayList<>();
        List<? extends Task> tasks = schedule.getTasks();
        for (int i = from; i < tasks.size(); i++) {
            if (tasks.get(i) instanceof DrtStopTask stop) {
                ahead.add(stop);
            }
        }
        return of(running, ahead);
    }

    /**
     * @param running the stop the vehicle is standing at, or null
     * @param ahead   the stops that have not started, in schedule order
     */
    static ScheduleSnapshot of(DrtStopTask running, List<DrtStopTask> ahead) {
        Map<Id<Request>, Double> pickupBegin = new HashMap<>();
        for (DrtStopTask stop : ahead) {
            for (Id<Request> id : stop.getPickupRequests().keySet()) {
                pickupBegin.put(id, stop.getBeginTime());
            }
        }
        Map<Id<Request>, Booking> bookings = new HashMap<>();
        for (DrtStopTask stop : ahead) {
            for (AcceptedDrtRequest request : stop.getDropoffRequests().values()) {
                bookings.put(request.getId(), new Booking(
                        pickupBegin.getOrDefault(request.getId(), Double.NaN), stop.getBeginTime(),
                        request.getPassengerIds().size(), isParcel(request)));
            }
        }
        double lastStopEnd = !ahead.isEmpty() ? ahead.get(ahead.size() - 1).getEndTime()
                : running != null ? running.getEndTime() : Double.NaN;
        return new ScheduleSnapshot(bookings, ahead.size(), lastStopEnd);
    }

    private static boolean isParcel(AcceptedDrtRequest request) {
        for (Id<Person> id : request.getPassengerIds()) {
            if (SharedUse.isParcelPerson(id.toString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Until when the vehicle is bound by its stops: the end of the last stop ahead, of the stop it
     * stands at when nothing is ahead, and {@code now} when it has no stop at all.
     *
     * <p>For a vehicle without stops the difference after - before therefore counts from {@code now},
     * while the insertion search counts from the vehicle's start point: the end of the link it is on when
     * it is driving (a relocation), the service begin when its schedule has not started. Such a row's
     * {@code vehicle_busy_until_shift_s} is larger than its {@code vehicle_extra_s} by the rest of that
     * link or the time until service begin (review 2026-11-27, M7; METHODS-LOG 2.108).
     */
    double busyUntil(double now) {
        return Double.isNaN(lastStopEnd) ? now : lastStopEnd;
    }

    /** Stops that had not started when the snapshot was taken (0 = the vehicle had nothing ahead). */
    int stopsAhead() {
        return stopsAhead;
    }

    /**
     * What changed for the requests of this (earlier) snapshot in {@code after}.
     *
     * @param inserted the request the insertion added; never counted among the affected
     */
    Effect effectOf(ScheduleSnapshot after, Id<Request> inserted) {
        int paxAboard = 0;
        int paxScheduled = 0;
        int segments = 0;
        double aboardDelay = 0.0;
        double scheduledDelay = 0.0;
        double waitDelay = 0.0;
        double segmentDelay = 0.0;
        for (Map.Entry<Id<Request>, Booking> e : bookings.entrySet()) {
            Booking was = e.getValue();
            Booking is = after.bookings.get(e.getKey());
            if (is == null || e.getKey().equals(inserted)) {
                continue; // an insertion only adds: a request gone from the schedule is not its effect
            }
            double delay = (is.dropoffBegin() - was.dropoffBegin()) * was.persons();
            if (was.parcel()) {
                segments++;
                segmentDelay += delay;
            } else if (Double.isNaN(was.pickupBegin())) {
                paxAboard += was.persons();
                aboardDelay += delay;
            } else {
                paxScheduled += was.persons();
                scheduledDelay += delay;
                if (!Double.isNaN(is.pickupBegin())) {
                    waitDelay += (is.pickupBegin() - was.pickupBegin()) * was.persons();
                }
            }
        }
        return new Effect(paxAboard, aboardDelay, paxScheduled, scheduledDelay, waitDelay, segments, segmentDelay);
    }
}
