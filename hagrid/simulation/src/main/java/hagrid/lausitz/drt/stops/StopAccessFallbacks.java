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
 * Focus 4): a main-mode drt trip whose start or end lies beyond {@code drtPaxMaxWalkM} from every
 * virtual stop gets no route from the native {@code DvrpRoutingModule}, and MATSim's {@code TripRouter}
 * then puts a walk leg with routing mode drt in its place - silently, the trip statistics count it as a
 * drt trip. {@link PersonTypeDrtRoutingModule} reports every such call here; the count is written per
 * iteration to {@value #FILE_NAME} ({@code iteration;passenger_walk_fallbacks}, the calls since the
 * previous iteration end, i.e. the routing of this iteration's replanning and PrepareForSim) and
 * logged as a warning when above 0. Rail-feeder calls (Raptor intermodal access/egress) are not
 * counted: there a missing route just means drt is not offered at that rail stop.
 */
public final class StopAccessFallbacks implements IterationEndsListener {

    private static final Logger LOG = LogManager.getLogger(StopAccessFallbacks.class);

    /** Output file in the run's output directory. */
    public static final String FILE_NAME = "drt_stop_access_fallbacks.csv";
    private static final int LOGGED_EXAMPLES = 10;

    private final AtomicInteger sinceLastIteration = new AtomicInteger();
    private final AtomicInteger examplesLogged = new AtomicInteger();
    private volatile int lastIterationCount = 0;

    /** One main-mode passenger request without a route (thread-safe: routing runs in parallel). */
    void record(RoutingRequest request) {
        sinceLastIteration.incrementAndGet();
        if (examplesLogged.getAndIncrement() < LOGGED_EXAMPLES) {
            Person p = request.getPerson();
            LOG.warn("drtStops=virtual: no virtual stop within drtPaxMaxWalkM for person {} ({} -> {}): MATSim's walk"
                            + " fallback (counted in {}; only the first {} are logged)",
                    p == null ? "?" : p.getId(), request.getFromFacility().getCoord(),
                    request.getToFacility().getCoord(), FILE_NAME, LOGGED_EXAMPLES);
        }
    }

    /** The count written at the last iteration end. */
    public int lastIterationCount() {
        return lastIterationCount;
    }

    @Override
    public void notifyIterationEnds(IterationEndsEvent event) {
        int n = sinceLastIteration.getAndSet(0);
        lastIterationCount = n;
        Path file = Path.of(event.getServices().getControlerIO().getOutputFilename(FILE_NAME));
        try {
            if (!Files.exists(file)) {
                Files.writeString(file, "iteration;passenger_walk_fallbacks\n", StandardCharsets.UTF_8);
            }
            Files.writeString(file, event.getIteration() + ";" + n + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
        if (n > 0) {
            LOG.warn("drtStops=virtual: {} passenger drt requests in iteration {} had no virtual stop within"
                    + " drtPaxMaxWalkM and got the walk fallback", n, event.getIteration());
        }
    }
}
