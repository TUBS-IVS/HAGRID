package hagrid.lausitz.drt;

import org.matsim.contrib.dvrp.passenger.PassengerRequest;
import org.matsim.contrib.dvrp.passenger.PassengerRequestValidator;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Rejects a DRT request whose departure lies outside the operating window ({@code requestOpen <=
 * departure <= lastPickup}) on MATSim's native path: {@code PassengerRequestRejectedEvent} with cause
 * {@link #OUTSIDE_WINDOW_CAUSE}, the agent is aborted, the simulation goes on. The native causes of
 * the delegate are kept. Reached only when the actual departure moved out of the window after
 * routing (a late previous leg, a feeder egress Raptor routed at the trip's start time); mode choice
 * keeps planned drt departures inside it ({@link ServiceWindowPlanStrategy}).
 */
public final class ServiceWindowRequestValidator implements PassengerRequestValidator {

    /** Rejection cause; counted per iteration in {@link ServiceWindowStats}. */
    public static final String OUTSIDE_WINDOW_CAUSE = "outside_drt_service_window";

    private final PassengerRequestValidator delegate;
    private final ServiceWindow window;

    public ServiceWindowRequestValidator(PassengerRequestValidator delegate, ServiceWindow window) {
        this.delegate = delegate;
        this.window = window;
    }

    @Override
    public Set<String> validateRequest(PassengerRequest request) {
        Set<String> causes = delegate.validateRequest(request);
        if (window.admits(request.getEarliestStartTime())) {
            return causes;
        }
        Set<String> all = new LinkedHashSet<>();
        all.add(OUTSIDE_WINDOW_CAUSE);
        all.addAll(causes);
        return all;
    }
}
