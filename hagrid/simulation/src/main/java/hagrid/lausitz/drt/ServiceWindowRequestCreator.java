package hagrid.lausitz.drt;

import com.google.common.base.Preconditions;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Route;
import org.matsim.contrib.drt.optimizer.constraints.DrtRouteConstraints;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.dvrp.load.DvrpLoad;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerRequestCreator;
import org.matsim.core.api.experimental.events.EventsManager;

import java.util.List;

/**
 * Departure half of the last pickup (spec 2026-11-17 section 7.2): the native {@code DrtRequestCreator}
 * of drt 2025.0, line for line, except that the latest pickup is capped at the last pickup:
 * {@code latestStart = min(departure + maxWaitTime, lastPickup)}. The cap is applied before the
 * {@link DrtRequestSubmittedEvent}, so the event states the deadline the optimizer works with.
 *
 * <p>A departure after the last pickup (or before the opening) is not refused here - a creator has no
 * rejection channel and must never return {@code null}; {@link ServiceWindowRequestValidator} rejects
 * it on the native path right after. For such a request the cap degenerates to the departure.
 */
public final class ServiceWindowRequestCreator implements PassengerRequestCreator {

    private final String mode;
    private final EventsManager eventsManager;
    private final DvrpLoadType dvrpLoadType;
    private final DvrpLoad emptyLoad;
    private final ServiceWindow window;

    public ServiceWindowRequestCreator(String mode, EventsManager eventsManager, DvrpLoadType loadType,
                                       ServiceWindow window) {
        this.mode = mode;
        this.eventsManager = eventsManager;
        this.dvrpLoadType = loadType;
        this.emptyLoad = loadType.getEmptyLoad();
        this.window = window;
    }

    @Override
    public DrtRequest createRequest(Id<Request> id, List<Id<Person>> passengerIds, List<Route> routes, Link fromLink,
                                    Link toLink, double departureTime, double submissionTime) {
        double latestDepartureTime = Double.POSITIVE_INFINITY;
        double latestArrivalTime = Double.POSITIVE_INFINITY;
        double maxRideDuration = Double.POSITIVE_INFINITY;
        double maxPickupDelay = Double.POSITIVE_INFINITY;
        double lateDiversionThreshold = 0;
        DvrpLoad load = emptyLoad;

        Preconditions.checkArgument(!passengerIds.isEmpty());
        for (Route route : routes) {
            DrtRoute drtRoute = (DrtRoute) route;
            DrtRouteConstraints constraints = drtRoute.getConstraints();
            latestDepartureTime = Math.min(latestDepartureTime, departureTime + constraints.maxWaitTime());
            latestArrivalTime = Math.min(latestArrivalTime, departureTime + constraints.maxTravelTime());
            maxRideDuration = Math.min(maxRideDuration, constraints.maxRideTime());
            maxPickupDelay = Math.min(maxPickupDelay, constraints.maxPickupDelay());
            lateDiversionThreshold = Math.max(lateDiversionThreshold, constraints.lateDiversionThreshold());
            load = load.add(drtRoute.getLoad(dvrpLoadType));
        }
        // the window: no pickup planned after the last pickup (the departure itself when already later)
        latestDepartureTime = Math.min(latestDepartureTime, Math.max(departureTime, window.lastPickup()));

        DrtRoute drtRoute = (DrtRoute) routes.get(0);
        String serializedLoad = dvrpLoadType.serialize(load);
        eventsManager.processEvent(new DrtRequestSubmittedEvent(submissionTime, mode, id, passengerIds,
                fromLink.getId(), toLink.getId(), drtRoute.getDirectRideTime(), drtRoute.getDistance(),
                departureTime, latestDepartureTime, latestArrivalTime, maxRideDuration, load, serializedLoad));

        return DrtRequest.newBuilder()
                .id(id)
                .passengerIds(passengerIds)
                .mode(mode)
                .fromLink(fromLink)
                .toLink(toLink)
                .earliestStartTime(departureTime)
                .latestStartTime(latestDepartureTime)
                .latestArrivalTime(latestArrivalTime)
                .maxRideDuration(maxRideDuration)
                .maxPickupDelay(maxPickupDelay)
                .lateDiversionThreshold(lateDiversionThreshold)
                .submissionTime(submissionTime)
                .load(load)
                .build();
    }
}
