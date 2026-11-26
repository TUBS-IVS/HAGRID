package hagrid.lausitz.freight;

import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.freight.carriers.Tour;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Canonical, order-stable text form of a carrier's selected plan (test helper): assigned and
 * unassigned service ids, and per tour the vehicle id, departure, the ordered stops with expected
 * arrival times and the route link lists. Two plans are the same plan iff this text is equal, so a
 * comparison catches what tour count and jsprit score cannot (reordered stops, swapped vehicles,
 * shifted times, different routes).
 */
final class CanonicalPlan {

    private CanonicalPlan() {}

    static String of(Carrier carrier) {
        CarrierPlan plan = carrier.getSelectedPlan();
        List<String> tourLines = new ArrayList<>();
        TreeSet<String> assigned = new TreeSet<>();
        for (ScheduledTour st : plan.getScheduledTours()) {
            StringBuilder sb = new StringBuilder();
            sb.append("tour vehicle=").append(st.getVehicle().getId())
                    .append(" departure=").append(st.getDeparture());
            for (Tour.TourElement e : st.getTour().getTourElements()) {
                if (e instanceof Tour.ServiceActivity sa) {
                    assigned.add(sa.getService().getId().toString());
                    sb.append("\n  stop ").append(sa.getService().getId())
                            .append(" arrival=").append(sa.getExpectedArrival());
                } else if (e instanceof Tour.Leg leg) {
                    sb.append("\n  leg departure=").append(leg.getExpectedDepartureTime())
                            .append(" travel=").append(leg.getExpectedTransportTime())
                            .append(" links=").append(links(leg));
                } else if (e instanceof Tour.TourActivity ta) {
                    sb.append("\n  act ").append(ta.getActivityType()).append('@')
                            .append(ta.getLocation()).append(" arrival=").append(ta.getExpectedArrival());
                }
            }
            tourLines.add(sb.toString());
        }
        // Tour order inside a plan is a set (jsprit gives no meaning to it); stop order is kept.
        tourLines.sort(null);
        TreeSet<String> all = carrier.getServices().values().stream()
                .map(CarrierService::getId).map(Object::toString)
                .collect(Collectors.toCollection(TreeSet::new));
        TreeSet<String> unassigned = new TreeSet<>(all);
        unassigned.removeAll(assigned);
        return "assigned=" + assigned + "\nunassigned=" + unassigned + "\n" + String.join("\n", tourLines);
    }

    private static String links(Tour.Leg leg) {
        if (!(leg.getRoute() instanceof org.matsim.core.population.routes.NetworkRoute nr)) {
            return Objects.toString(leg.getRoute());
        }
        List<String> ids = new ArrayList<>();
        ids.add(nr.getStartLinkId().toString());
        for (var id : nr.getLinkIds()) {
            ids.add(id.toString());
        }
        ids.add(nr.getEndLinkId().toString());
        return ids.toString();
    }

}
