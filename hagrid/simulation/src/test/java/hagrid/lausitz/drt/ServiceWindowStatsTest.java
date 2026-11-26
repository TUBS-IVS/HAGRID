package hagrid.lausitz.drt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.DefaultPassengerRequestValidator;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ServiceWindowStats: what the window does is counted, not silent")
class ServiceWindowStatsTest {

    private static final ServiceWindow W = ServiceWindow.of(ServiceWindow.V2_REQUEST_OPEN_S,
            ServiceWindow.V2_LAST_PICKUP_S, 3000, 2500);

    @Test
    @DisplayName("a pickup pushed past 23:00 after acceptance is performed and counted with its delay")
    void latePickupsCounted() {
        ServiceWindowStats s = new ServiceWindowStats(W, TransportMode.drt);
        s.handleEvent(pickup(22 * 3600 + 59 * 60, TransportMode.drt));
        s.handleEvent(pickup(23 * 3600, TransportMode.drt));
        s.handleEvent(pickup(23 * 3600 + 95, TransportMode.drt));
        s.handleEvent(pickup(23 * 3600 + 40, TransportMode.drt));
        s.handleEvent(pickup(23 * 3600 + 500, "taxi"));
        assertThat(s.pickupsAfterLastPickup()).isEqualTo(2);
        assertThat(s.maxPickupDelayAfterLastPickupS()).isEqualTo(95.0);
    }

    @Test
    @DisplayName("window rejections counted by cause; other causes not")
    void windowRejectionsCounted() {
        ServiceWindowStats s = new ServiceWindowStats(W, TransportMode.drt);
        s.handleEvent(rejected(ServiceWindowRequestValidator.OUTSIDE_WINDOW_CAUSE));
        s.handleEvent(rejected(DefaultPassengerRequestValidator.EQUAL_FROM_LINK_AND_TO_LINK_CAUSE + ", "
                + ServiceWindowRequestValidator.OUTSIDE_WINDOW_CAUSE));
        s.handleEvent(rejected("no_insertion_found"));
        assertThat(s.requestsRejectedOutsideWindow()).isEqualTo(2);
        s.reset(1);
        assertThat(s.requestsRejectedOutsideWindow()).isZero();
        assertThat(s.pickupsAfterLastPickup()).isZero();
    }

    private static PassengerPickedUpEvent pickup(double t, String mode) {
        return new PassengerPickedUpEvent(t, mode, Id.create("r" + t, Request.class), Id.createPersonId("p"),
                Id.create("v", DvrpVehicle.class));
    }

    private static PassengerRequestRejectedEvent rejected(String cause) {
        return new PassengerRequestRejectedEvent(80000, TransportMode.drt, Id.create("r", Request.class),
                List.of(Id.createPersonId("p")), cause);
    }
}
