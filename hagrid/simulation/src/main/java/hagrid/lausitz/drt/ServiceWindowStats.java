package hagrid.lausitz.drt;

import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEventHandler;
import org.matsim.core.controler.events.IterationEndsEvent;
import org.matsim.core.controler.listener.IterationEndsListener;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/**
 * What the operating window does, per iteration, so none of it is silent: innovations withdrawn by
 * mode choice ({@link ServiceWindowPlanStrategy}), requests rejected for a departure outside the
 * window ({@link ServiceWindowRequestValidator#OUTSIDE_WINDOW_CAUSE}), and pickups performed after
 * the last pickup (accepted, then delayed by changed travel times - spec 7.2: a planning limit, not a
 * boarding lock) with the largest delay. One row per iteration in {@value #FILE_NAME} of the run's
 * output directory. Window on only (bound by {@link ServiceWindowModule}).
 */
public final class ServiceWindowStats implements PassengerPickedUpEventHandler, PassengerRequestRejectedEventHandler,
        IterationEndsListener {

    public static final String FILE_NAME = "drt_service_window_stats.csv";
    public static final String HEADER = "iteration;innovations_withdrawn;requests_rejected_outside_window;"
            + "pickups_after_last_pickup;max_pickup_delay_after_last_pickup_s";

    private final ServiceWindow window;
    private final String mode;
    private int innovationsWithdrawn;
    private int rejectedOutsideWindow;
    private int pickupsAfterLastPickup;
    private double maxPickupDelay;

    public ServiceWindowStats(ServiceWindow window, String mode) {
        this.window = window;
        this.mode = mode;
    }

    @Override
    public void handleEvent(PassengerPickedUpEvent event) {
        if (mode.equals(event.getMode()) && event.getTime() > window.lastPickup()) {
            pickupsAfterLastPickup++;
            maxPickupDelay = Math.max(maxPickupDelay, event.getTime() - window.lastPickup());
        }
    }

    @Override
    public void handleEvent(PassengerRequestRejectedEvent event) {
        if (mode.equals(event.getMode()) && event.getCause().contains(ServiceWindowRequestValidator.OUTSIDE_WINDOW_CAUSE)) {
            rejectedOutsideWindow++;
        }
    }

    /** Mobsim counters; replanning (withdrawals) happens before the reset and is kept until the row is written. */
    @Override
    public void reset(int iteration) {
        rejectedOutsideWindow = 0;
        pickupsAfterLastPickup = 0;
        maxPickupDelay = 0.0;
    }

    /** Called by {@link ServiceWindowPlanStrategy#finish()} (replanning is single-threaded at that point). */
    synchronized void addInnovationsWithdrawn(int n) {
        innovationsWithdrawn += n;
    }

    @Override
    public void notifyIterationEnds(IterationEndsEvent event) {
        Path file = Path.of(event.getServices().getControlerIO().getOutputFilename(FILE_NAME));
        String row = String.format(Locale.ROOT, "%d;%d;%d;%d;%.1f\n", event.getIteration(), innovationsWithdrawn,
                rejectedOutsideWindow, pickupsAfterLastPickup, maxPickupDelay);
        try {
            if (!Files.exists(file)) {
                Files.writeString(file, HEADER + "\n", StandardCharsets.UTF_8);
            }
            Files.writeString(file, row, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
        innovationsWithdrawn = 0;
    }

    public synchronized int innovationsWithdrawn() {
        return innovationsWithdrawn;
    }

    public int requestsRejectedOutsideWindow() {
        return rejectedOutsideWindow;
    }

    public int pickupsAfterLastPickup() {
        return pickupsAfterLastPickup;
    }

    public double maxPickupDelayAfterLastPickupS() {
        return maxPickupDelay;
    }
}
