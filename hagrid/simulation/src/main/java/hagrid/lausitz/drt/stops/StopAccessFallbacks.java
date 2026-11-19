package hagrid.lausitz.drt.stops;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.controler.events.IterationEndsEvent;
import org.matsim.core.controler.listener.IterationEndsListener;
import org.matsim.core.router.RoutingRequest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Run-side count of the passenger walk fallback under {@code drtStops=virtual} (spec 2026-11-17 Review
 * Focus 4). The native {@code DvrpRoutingModule} returns no route in two cases, and MATSim's
 * {@code TripRouter} then silently puts a walk leg with routing mode drt in its place (the trip statistics
 * count it as a drt trip):
 * <ul>
 *   <li>{@link Reason#BEYOND_RADIUS}: start or end lies beyond {@code drtPaxMaxWalkM} from every virtual
 *       stop (the finder finds nothing);</li>
 *   <li>{@link Reason#SAME_STOP}: start and end share their nearest stop (access link == egress link).</li>
 * </ul>
 * {@link PersonTypeDrtRoutingModule} reports every such call here; the counts are written per iteration
 * to {@value #FILE_NAME} ({@code iteration;beyond_radius;same_stop}, the calls since the previous
 * iteration end, i.e. the routing of this iteration's replanning and PrepareForSim) and logged as a
 * warning when above 0. Rail-feeder calls (Raptor intermodal access/egress) are not counted: there a
 * missing route just means drt is not offered at that rail stop.
 */
public final class StopAccessFallbacks implements IterationEndsListener {

    private static final Logger LOG = LogManager.getLogger(StopAccessFallbacks.class);

    /** Output file in the run's output directory. */
    public static final String FILE_NAME = "drt_stop_access_fallbacks.csv";
    private static final String HEADER = "iteration;beyond_radius;same_stop";
    private static final int LOGGED_EXAMPLES = 10;

    /** Why the native module returned no route. */
    public enum Reason {
        /** No virtual stop within {@code drtPaxMaxWalkM} of the start or the end. */
        BEYOND_RADIUS,
        /** Start and end share their nearest virtual stop (access link == egress link). */
        SAME_STOP
    }

    private final AtomicInteger beyondSinceLastIteration = new AtomicInteger();
    private final AtomicInteger sameStopSinceLastIteration = new AtomicInteger();
    private final AtomicInteger examplesLogged = new AtomicInteger();
    private volatile int lastBeyondRadius = 0;
    private volatile int lastSameStop = 0;

    /** One main-mode passenger request without a route (thread-safe: routing runs in parallel). */
    void record(RoutingRequest request, Reason reason) {
        (reason == Reason.BEYOND_RADIUS ? beyondSinceLastIteration : sameStopSinceLastIteration).incrementAndGet();
        if (examplesLogged.getAndIncrement() < LOGGED_EXAMPLES) {
            Person p = request.getPerson();
            LOG.warn("drtStops=virtual: no drt route for person {} ({} -> {}): {} - MATSim's walk fallback"
                            + " (counted in {}; only the first {} are logged)",
                    p == null ? "?" : p.getId(), request.getFromFacility().getCoord(),
                    request.getToFacility().getCoord(),
                    reason == Reason.BEYOND_RADIUS ? "no virtual stop within drtPaxMaxWalkM"
                            : "start and end share their nearest virtual stop",
                    FILE_NAME, LOGGED_EXAMPLES);
        }
    }

    /** Both counts written at the last iteration end. */
    public int lastIterationCount() {
        return lastBeyondRadius + lastSameStop;
    }

    /** {@link Reason#BEYOND_RADIUS} count written at the last iteration end. */
    public int lastIterationBeyondRadius() {
        return lastBeyondRadius;
    }

    /** {@link Reason#SAME_STOP} count written at the last iteration end. */
    public int lastIterationSameStop() {
        return lastSameStop;
    }

    @Override
    public void notifyIterationEnds(IterationEndsEvent event) {
        int beyond = beyondSinceLastIteration.getAndSet(0);
        int same = sameStopSinceLastIteration.getAndSet(0);
        lastBeyondRadius = beyond;
        lastSameStop = same;
        Path file = Path.of(event.getServices().getControlerIO().getOutputFilename(FILE_NAME));
        try {
            if (!Files.exists(file)) {
                Files.writeString(file, HEADER + "\n", StandardCharsets.UTF_8);
            }
            Files.writeString(file, event.getIteration() + ";" + beyond + ";" + same + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
        if (beyond + same > 0) {
            LOG.warn("drtStops=virtual: iteration {}: {} passenger drt requests without a virtual stop within"
                    + " drtPaxMaxWalkM, {} with the same stop at both ends - both got the walk fallback",
                    event.getIteration(), beyond, same);
        }
    }
}
