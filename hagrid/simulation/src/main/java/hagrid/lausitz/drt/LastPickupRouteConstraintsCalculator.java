package hagrid.lausitz.drt;

import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.drt.optimizer.constraints.DrtRouteConstraints;
import org.matsim.contrib.drt.routing.DrtRouteConstraintsCalculator;
import org.matsim.utils.objectattributes.attributable.Attributes;

/**
 * Routing half of the last pickup (spec 2026-11-17 section 7.2): the constraints of the chosen set
 * (the delegate holds the modal {@code ConstraintSetChooser}, e.g. the passenger set of
 * {@link PersonTypeConstraintSetChooser}) stay exactly as they are, except that the wait a route
 * offers ends at the last pickup: {@code maxWaitTime = min(set's, max(0, lastPickup - departure))}.
 * Window off: the delegate's constraints unchanged.
 *
 * <p>Not enough on its own: MATSim builds the request at the ACTUAL departure as {@code now +
 * maxWaitTime} ({@code DrtRequestCreator}); a route computed at 22:50 and used at 22:55 would offer a
 * pickup until 23:05. {@link ServiceWindowRequestCreator} caps at departure time. Known side effect of
 * the cap here: a route computed within {@code maxWaitTime} of the last pickup and used EARLIER than
 * computed keeps the shorter wait (the leg's departure moved, the stored wait did not).
 */
public final class LastPickupRouteConstraintsCalculator implements DrtRouteConstraintsCalculator {

    private final DrtRouteConstraintsCalculator delegate;
    private final ServiceWindow window;

    public LastPickupRouteConstraintsCalculator(DrtRouteConstraintsCalculator delegate, ServiceWindow window) {
        this.delegate = delegate;
        this.window = window;
    }

    @Override
    public DrtRouteConstraints calculateRouteConstraints(double departureTime, Link accessActLink, Link egressActLink,
                                                         Person person, Attributes tripAttributes,
                                                         double unsharedRideTime, double unsharedDistance) {
        DrtRouteConstraints c = delegate.calculateRouteConstraints(departureTime, accessActLink, egressActLink,
                person, tripAttributes, unsharedRideTime, unsharedDistance);
        if (!window.isOn()) {
            return c;
        }
        double untilLastPickup = Math.max(0.0, window.lastPickup() - departureTime);
        if (c.maxWaitTime() <= untilLastPickup) {
            return c;
        }
        return new DrtRouteConstraints(c.maxTravelTime(), c.maxRideTime(), untilLastPickup, c.maxPickupDelay(),
                c.lateDiversionThreshold());
    }
}
