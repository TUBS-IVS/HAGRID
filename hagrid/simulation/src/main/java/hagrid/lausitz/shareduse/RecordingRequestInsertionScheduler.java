package hagrid.lausitz.shareduse;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.drt.optimizer.insertion.InsertionWithDetourData;
import org.matsim.contrib.drt.passenger.AcceptedDrtRequest;
import org.matsim.contrib.drt.scheduler.RequestInsertionScheduler;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;

import java.util.Objects;
import java.util.function.DoubleSupplier;

/**
 * Records every accepted parcel insertion into {@link AcceptedInsertionLog} and otherwise is
 * the scheduler it wraps: same call, same result, the schedule is only read.
 *
 * <p>The scheduler is where an insertion becomes real - {@code DefaultUnplannedRequestInserter}
 * calls it once per accepted request with the insertion the search chose - so one record here is
 * one delivered-or-to-be-delivered segment, unlike the cost calculator, which sees every
 * candidate. The vehicle's remaining schedule is read before and after the delegate wrote the
 * insertion ({@link ScheduleSnapshot}); the χ-gate value is taken before, because the
 * {@code marginal} form reads the stops as they were when the candidate was priced.
 *
 * <p>Passenger requests pass through without any read.
 */
final class RecordingRequestInsertionScheduler implements RequestInsertionScheduler {

    private final RequestInsertionScheduler delegate;
    private final ChiGateInsertionCostCalculator gate;
    private final AcceptedInsertionLog log;
    private final DoubleSupplier timeOfDay;

    /**
     * @param gate a gate built like the run's own (same χ form, floor and stop-time calculator)
     *             on {@link ChiGateStats#NO_OP}: only {@link ChiGateInsertionCostCalculator#gateSeconds}
     *             is called, nothing is recorded into the χ counters
     */
    RecordingRequestInsertionScheduler(RequestInsertionScheduler delegate, ChiGateInsertionCostCalculator gate,
                                       AcceptedInsertionLog log, DoubleSupplier timeOfDay) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.gate = Objects.requireNonNull(gate, "gate");
        this.log = Objects.requireNonNull(log, "log");
        this.timeOfDay = Objects.requireNonNull(timeOfDay, "timeOfDay");
    }

    @Override
    public PickupDropoffTaskPair scheduleRequest(AcceptedDrtRequest request, InsertionWithDetourData insertion) {
        Id<Person> segment = ChiGateInsertionCostCalculator.parcelPerson(request.getRequest());
        if (segment == null) {
            return delegate.scheduleRequest(request, insertion);
        }
        DvrpVehicle vehicle = insertion.insertion.vehicleEntry.vehicle;
        ScheduleSnapshot before = ScheduleSnapshot.of(vehicle);
        double detour = gate.gateSeconds(request.getRequest(), insertion.insertion, insertion.detourTimeInfo);

        PickupDropoffTaskPair tasks = delegate.scheduleRequest(request, insertion);

        ScheduleSnapshot after = ScheduleSnapshot.of(vehicle);
        double now = timeOfDay.getAsDouble();
        log.record(new AcceptedInsertionLog.Row(now, segment, vehicle.getId(),
                gate.parcelCount(request.getRequest()), before.stopsAhead(),
                insertion.detourTimeInfo.getTotalTimeLoss(), detour,
                after.busyUntil(now) - before.busyUntil(now),
                before.effectOf(after, request.getId())));
        return tasks;
    }
}
