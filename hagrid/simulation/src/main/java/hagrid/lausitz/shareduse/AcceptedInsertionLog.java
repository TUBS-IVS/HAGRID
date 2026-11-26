package hagrid.lausitz.shareduse;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * One row per ACCEPTED parcel insertion (user 2026-11-25): what taking the segment along cost
 * the vehicle and the passengers already planned on it.
 *
 * <p><b>Why this exists.</b> {@link ChiGateStats} keeps, per segment, the smallest detour ANY
 * evaluated candidate offered - not the insertion that was taken, and nothing per passenger. It
 * can show whether χ binds; it cannot say what a delivered segment did to the service. This log
 * is written at the one place an insertion becomes real, the scheduler
 * ({@link RecordingRequestInsertionScheduler}).
 *
 * <p>Columns of {@value #FILE_NAME} (final iteration, like {@code shareduse_detour_min.csv}):
 * <ul>
 *   <li>{@code time_s} - simulation time of the insertion;</li>
 *   <li>{@code segment}, {@code vehicle}, {@code parcels};</li>
 *   <li>{@code stops_ahead} - stops the vehicle had ahead before the insertion (0 = it had
 *       nothing planned, so nobody could be delayed);</li>
 *   <li>{@code vehicle_extra_s} - time the insertion adds to the vehicle's schedule, the
 *       segment's own loading and door time included (MATSim's
 *       {@code DetourTimeInfo.getTotalTimeLoss()});</li>
 *   <li>{@code vehicle_detour_s} - the value the χ-gate compared with χ for this insertion: the
 *       added DRIVE time under the run's {@code chiGateForm};</li>
 *   <li>{@code vehicle_busy_until_shift_s} - how much later the vehicle's last planned stop ends,
 *       read from the schedule before and after (for a vehicle with nothing planned: from now to
 *       the end of the segment's door stop). This is what the scheduler WROTE;
 *       {@code vehicle_extra_s} is what the search ESTIMATED. They differ where a pickup docks onto
 *       a stop the vehicle has not reached: drt 2025.0 prices that stop's extension from the
 *       stop's begin in the search ({@code InsertionDetourTimeCalculator}) and from the time of the
 *       insertion in the scheduler ({@code DefaultRequestInsertionScheduler}), so a loading time
 *       that fits between "now" and the stop's end extends nothing;</li>
 *   <li>{@code pax_aboard}, {@code pax_aboard_delay_s} - passengers in the vehicle and the sum of
 *       their arrival delays;</li>
 *   <li>{@code pax_scheduled}, {@code pax_scheduled_delay_s}, {@code pax_scheduled_wait_delay_s} -
 *       passengers planned on the vehicle but not yet picked up: the sum of their arrival delays
 *       and, of that, how much is a later pickup;</li>
 *   <li>{@code segments_other}, {@code segments_other_delay_s} - parcel segments already in the
 *       schedule and the sum of their delivery delays.</li>
 * </ul>
 * See {@link ScheduleSnapshot} for how "aboard", "scheduled" and "delay" are defined.
 *
 * <p><b>Limits.</b> Delays are the schedule's own times at the moment of the insertion, not
 * the times later driven: a later insertion into the same vehicle shifts the same passengers
 * again (and is recorded as its own row), and congestion moves everything. Summed over the
 * rows a passenger's delays are what parcel insertions planned onto them, not a comparison
 * with a run without parcels.
 *
 * <p>Controller-scope singleton bound by {@link SharedUseModule} (the scheduler is rebuilt per
 * QSim); reset per iteration and written at shutdown by {@link SharedUseKpiHandler}. Rows keep
 * the order of the insertions, which is the deterministic order the request inserter works in.
 */
public final class AcceptedInsertionLog {

    static final String FILE_NAME = "shareduse_accepted_insertions.csv";
    static final String HEADER = "time_s;segment;vehicle;parcels;stops_ahead;vehicle_extra_s;vehicle_detour_s;"
            + "vehicle_busy_until_shift_s;"
            + "pax_aboard;pax_aboard_delay_s;pax_scheduled;pax_scheduled_delay_s;pax_scheduled_wait_delay_s;"
            + "segments_other;segments_other_delay_s";

    record Row(double time, Id<Person> segment, Id<DvrpVehicle> vehicle, int parcels, int stopsAhead,
               double vehicleExtra, double vehicleDetour, double vehicleBusyShift,
               ScheduleSnapshot.Effect effect) {

        String csv() {
            return time + ";" + segment + ";" + vehicle + ";" + parcels + ";" + stopsAhead + ";"
                    + vehicleExtra + ";" + vehicleDetour + ";" + vehicleBusyShift + ";"
                    + effect.paxAboard() + ";" + effect.paxAboardDelay() + ";"
                    + effect.paxScheduled() + ";" + effect.paxScheduledDelay() + ";"
                    + effect.paxScheduledWaitDelay() + ";"
                    + effect.segmentsOther() + ";" + effect.segmentsOtherDelay();
        }
    }

    private final List<Row> rows = new ArrayList<>();

    synchronized void record(Row row) {
        rows.add(row);
    }

    synchronized List<Row> rows() {
        return List.copyOf(rows);
    }

    /** Clears the rows of the iteration just finished ({@link SharedUseKpiHandler#reset(int)}). */
    synchronized void reset() {
        rows.clear();
    }

    /** Writes the rows; no file when no parcel insertion was accepted (noParcels, χ &lt; 0). */
    synchronized void write(Path path) {
        if (rows.isEmpty()) {
            return;
        }
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (BufferedWriter w = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                w.write(HEADER);
                w.newLine();
                for (Row row : rows) {
                    w.write(row.csv());
                    w.newLine();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write " + path, e);
        }
    }
}
