package hagrid.lausitz.drt;

import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.core.router.RoutingModule;
import org.matsim.core.router.RoutingRequest;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.facilities.Facility;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import java.util.List;

/**
 * Routing half of the window for drt as a rail FEEDER (spec 2026-11-17 section 7.2): when one end of
 * the request is a transit stop - SwissRailRaptor asking for intermodal access or egress - a trip
 * whose drt leg would depart outside the window gets no route ({@code null}); Raptor then skips drt
 * for that stop (native {@code DefaultRaptorStopFinder}: "could not find a route, skip"), so the feeder
 * is simply not offered. Raptor routes an EGRESS leg with the trip's start time (native limitation);
 * a late egress therefore still gets a route and is rejected at departure by
 * {@link ServiceWindowRequestValidator}.
 *
 * <p>A main-mode drt trip (activity to activity) is routed as natively: a {@code null} there would make
 * {@code TripRouter} insert a walk leg that keeps routing mode drt - a silent walk fallback: the plan
 * still says drt, but {@code output_trips} labels the trip main_mode walk, so it hides among the walk
 * trips (the KPI layer counts it apart as {@code pax_walk_fallback_trips}). Mode choice keeps main-mode
 * drt inside the window instead
 * ({@link ServiceWindowPlanStrategy}).
 */
public final class ServiceWindowRoutingModule implements RoutingModule {

    private final RoutingModule delegate;
    private final ServiceWindow window;
    private final String mode;

    public ServiceWindowRoutingModule(RoutingModule delegate, ServiceWindow window, String mode) {
        this.delegate = delegate;
        this.window = window;
        this.mode = mode;
    }

    @Override
    public List<? extends PlanElement> calcRoute(RoutingRequest request) {
        if (!isFeederCall(request)) {
            return delegate.calcRoute(request);
        }
        if (request.getDepartureTime() > window.lastPickup()) {
            return null;   // the drt leg cannot depart before the trip does
        }
        List<? extends PlanElement> trip = delegate.calcRoute(request);
        if (trip == null) {
            return null;
        }
        for (Leg leg : TripStructureUtils.getLegs(trip)) {
            if (mode.equals(leg.getMode()) && leg.getDepartureTime().isDefined()
                    && !window.admits(leg.getDepartureTime().seconds())) {
                return null;
            }
        }
        return trip;
    }

    /** Raptor's intermodal calls have a transit stop at one end (its private ChangedLinkFacility wraps one). */
    public static boolean isFeederCall(RoutingRequest request) {
        return isTransitStop(request.getFromFacility()) || isTransitStop(request.getToFacility());
    }

    private static boolean isTransitStop(Facility f) {
        return f instanceof TransitStopFacility || (f != null && "ChangedLinkFacility".equals(f.getClass().getSimpleName()));
    }
}
