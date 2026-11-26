package hagrid.lausitz.drt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Route;
import org.matsim.contrib.drt.optimizer.constraints.DrtRouteConstraints;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEventHandler;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.DefaultPassengerRequestValidator;
import org.matsim.contrib.dvrp.passenger.PassengerRequest;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.DefaultRoutingRequest;
import org.matsim.core.router.RoutingModule;
import org.matsim.core.router.RoutingRequest;
import org.matsim.facilities.FacilitiesUtils;
import org.matsim.facilities.Facility;
import org.matsim.pt.transitSchedule.TransitScheduleFactoryImpl;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import java.util.ArrayList;
import java.util.List;

import static hagrid.lausitz.drt.ServiceWindowFixtures.id;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The request side of the window: route constraints at routing time, the request creator at
 * departure time (a route alone is not enough: MATSim sets the latest pickup from the CURRENT time
 * plus the stored wait), the validator's native rejection path, and the feeder routing guard.
 */
@DisplayName("service window: route cap, request creator, validator, feeder routing guard")
class ServiceWindowRequestTest {

    private static final double MAX_WAIT = 1200.0;
    private static final ServiceWindow W = ServiceWindow.of(ServiceWindow.V2_REQUEST_OPEN_S,
            ServiceWindow.V2_LAST_PICKUP_S, 3000, 2500);
    private static final double T_0459 = 4 * 3600 + 59 * 60;
    private static final double T_2250 = 22 * 3600 + 50 * 60;
    private static final double T_2255 = 22 * 3600 + 55 * 60;
    private static final double T_2258 = 22 * 3600 + 58 * 60;
    private static final double T_2259 = 22 * 3600 + 59 * 60;
    private static final double T_2301 = 23 * 3600 + 60;

    private final Network net = ServiceWindowFixtures.asymmetric();
    private final IntegerLoadType loadType = new IntegerLoadType("passengers");

    // ---- routing: constraints ------------------------------------------------------------

    @Test
    @DisplayName("route constraints: the chosen set's values stay, the window only caps the wait to the last pickup")
    void routeConstraintsCapOnlyTheWait() {
        DrtRouteConstraints chosen = new DrtRouteConstraints(2000, 1500, MAX_WAIT, 300, 7);
        LastPickupRouteConstraintsCalculator calc = new LastPickupRouteConstraintsCalculator(
                (dep, from, to, person, attrs, ride, dist) -> chosen, W);
        assertThat(calc.calculateRouteConstraints(T_2250, null, null, null, null, 500, 5000))
                .isEqualTo(new DrtRouteConstraints(2000, 1500, 600, 300, 7));
        assertThat(calc.calculateRouteConstraints(10 * 3600, null, null, null, null, 500, 5000))
                .as("far from the last pickup: untouched").isSameAs(chosen);
        assertThat(calc.calculateRouteConstraints(T_2301, null, null, null, null, 500, 5000).maxWaitTime())
                .as("after the last pickup: no wait left").isEqualTo(0.0);
        LastPickupRouteConstraintsCalculator off = new LastPickupRouteConstraintsCalculator(
                (dep, from, to, person, attrs, ride, dist) -> chosen, ServiceWindow.OFF);
        assertThat(off.calculateRouteConstraints(86000, null, null, null, null, 500, 5000)).isSameAs(chosen);
    }

    // ---- departure: request creator ------------------------------------------------------

    @Test
    @DisplayName("route computed at 22:50, request at 22:55: latest pickup 23:00, not 22:55 + wait")
    void lateDepartureStillCappedAtLastPickup() {
        Recorder rec = new Recorder();
        DrtRequest r = creator(rec).createRequest(Id.create("r", Request.class), List.of(Id.createPersonId("p")),
                List.of(route(MAX_WAIT)), link("dep"), link("go"), T_2255, T_2255);
        assertThat(r.getLatestStartTime()).isEqualTo(W.lastPickup());
        assertThat(rec.submitted).singleElement()
                .satisfies(e -> assertThat(e.getLatestPickupTime()).as("the event says the same").isEqualTo(W.lastPickup()));
    }

    @Test
    @DisplayName("a feeder leg at 22:58 is created like any other drt leg: latest pickup 23:00")
    void feederAt2258CappedAtLastPickup() {
        DrtRequest r = creator(new Recorder()).createRequest(Id.create("f", Request.class),
                List.of(Id.createPersonId("p")), List.of(route(MAX_WAIT)), link("dep"), link("go"), T_2258, T_2258);
        assertThat(r.getLatestStartTime()).isEqualTo(W.lastPickup());
    }

    /**
     * Drift guard for the copied creator: for an in-window request far from the last pickup it must
     * produce what the native drt 2025.0 {@code DrtRequestCreator} produces - every request field and
     * the submitted event's attributes. A MATSim upgrade that changes the native creator turns this red.
     */
    @Test
    @DisplayName("differential: in-window request far from 23:00 equals the native DrtRequestCreator (request + event)")
    void creatorEqualsNativeAwayFromTheLastPickup() {
        DrtRouteConstraints c = new DrtRouteConstraints(2000, 1500, MAX_WAIT, 300, 42);
        Recorder mineEvents = new Recorder();
        Recorder nativeEvents = new Recorder();
        EventsManager nativeManager = EventsUtils.createEventsManager();
        nativeManager.addHandler(nativeEvents);
        nativeManager.initProcessing();
        org.matsim.contrib.drt.passenger.DrtRequestCreator nativeCreator =
                new org.matsim.contrib.drt.passenger.DrtRequestCreator(TransportMode.drt, nativeManager, loadType);
        List<Id<org.matsim.api.core.v01.population.Person>> pax =
                List.of(Id.createPersonId("p1"), Id.createPersonId("p2"));
        List<Route> routes = List.of(route(c), route(new DrtRouteConstraints(2500, 1400, 900, 600, 10)));

        DrtRequest mine = creator(mineEvents).createRequest(Id.create("d", Request.class), pax, routes,
                link("dep"), link("go"), 36000, 35990);
        DrtRequest nat = nativeCreator.createRequest(Id.create("d", Request.class), pax, routes,
                link("dep"), link("go"), 36000, 35990);

        assertThat(mine.toString()).isEqualTo(nat.toString());
        assertThat(mine.getId()).isEqualTo(nat.getId());
        assertThat(mine.getPassengerIds()).isEqualTo(nat.getPassengerIds());
        assertThat(mine.getMode()).isEqualTo(nat.getMode());
        assertThat(mine.getFromLink()).isSameAs(nat.getFromLink());
        assertThat(mine.getToLink()).isSameAs(nat.getToLink());
        assertThat(mine.getSubmissionTime()).isEqualTo(nat.getSubmissionTime());
        assertThat(mine.getEarliestStartTime()).isEqualTo(nat.getEarliestStartTime());
        assertThat(mine.getLatestStartTime()).isEqualTo(nat.getLatestStartTime());
        assertThat(mine.getLatestArrivalTime()).isEqualTo(nat.getLatestArrivalTime());
        assertThat(mine.getMaxRideDuration()).isEqualTo(nat.getMaxRideDuration());
        assertThat(mine.getMaxPickupDelay()).isEqualTo(nat.getMaxPickupDelay());
        assertThat(mine.getLateDiversionThreshold()).isEqualTo(nat.getLateDiversionThreshold());
        assertThat(mine.getLoad()).isEqualTo(nat.getLoad());
        assertThat(mineEvents.submitted).singleElement().satisfies(e ->
                assertThat(e.getAttributes()).isEqualTo(nativeEvents.submitted.get(0).getAttributes()));
    }

    @Test
    @DisplayName("creator otherwise native: earliest = departure, latest arrival, ride bound and load carried")
    void creatorOtherwiseNative() {
        DrtRequest r = creator(new Recorder()).createRequest(Id.create("n", Request.class),
                List.of(Id.createPersonId("p")), List.of(route(MAX_WAIT)), link("dep"), link("go"), 36000, 36000);
        assertThat(r.getEarliestStartTime()).isEqualTo(36000);
        assertThat(r.getLatestStartTime()).isEqualTo(36000 + MAX_WAIT);
        assertThat(r.getLatestArrivalTime()).isEqualTo(36000 + 2000);
        assertThat(r.getMaxRideDuration()).isEqualTo(1500);
        assertThat(r.getMaxPickupDelay()).isEqualTo(300);
        assertThat(r.getLoad()).isEqualTo(loadType.fromInt(1));
    }

    // ---- departure: validator ------------------------------------------------------------

    @Test
    @DisplayName("validator: 04:59 and 23:01 rejected with the window cause; 05:00, 22:59, 23:00 pass")
    void validatorRejectsOutsideTheWindow() {
        ServiceWindowRequestValidator v = new ServiceWindowRequestValidator(new DefaultPassengerRequestValidator(), W);
        assertThat(v.validateRequest(request("dep", "go", T_0459)))
                .containsExactly(ServiceWindowRequestValidator.OUTSIDE_WINDOW_CAUSE);
        assertThat(v.validateRequest(request("dep", "go", T_2301)))
                .containsExactly(ServiceWindowRequestValidator.OUTSIDE_WINDOW_CAUSE);
        assertThat(v.validateRequest(request("dep", "go", 5 * 3600))).isEmpty();
        assertThat(v.validateRequest(request("dep", "go", T_2259))).isEmpty();
        assertThat(v.validateRequest(request("dep", "go", 23 * 3600))).isEmpty();
        assertThat(v.validateRequest(request("dep", "dep", T_2301))).as("native causes kept")
                .containsExactlyInAnyOrder(ServiceWindowRequestValidator.OUTSIDE_WINDOW_CAUSE,
                        DefaultPassengerRequestValidator.EQUAL_FROM_LINK_AND_TO_LINK_CAUSE);
    }

    // ---- routing: feeder guard ------------------------------------------------------------

    @Test
    @DisplayName("feeder (one end a transit stop): no drt route at 04:59 or 23:01, a route at 05:00 and 22:58")
    void feederGuard() {
        RoutingModule guard = new ServiceWindowRoutingModule(drtLegAtDeparture(), W, TransportMode.drt);
        Facility home = FacilitiesUtils.wrapLinkAndCoord(link("dep"), new Coord(-50, 0));
        TransitStopFacility stop = new TransitScheduleFactoryImpl().createTransitStopFacility(
                Id.create("rail", TransitStopFacility.class), new Coord(6000, 0), false);
        stop.setLinkId(id("go"));
        assertThat(guard.calcRoute(DefaultRoutingRequest.withoutAttributes(home, stop, T_0459, null))).isNull();
        assertThat(guard.calcRoute(DefaultRoutingRequest.withoutAttributes(stop, home, T_2301, null))).isNull();
        assertThat(guard.calcRoute(DefaultRoutingRequest.withoutAttributes(home, stop, 5 * 3600, null))).isNotNull();
        assertThat(guard.calcRoute(DefaultRoutingRequest.withoutAttributes(home, stop, T_2258, null))).isNotNull();
    }

    @Test
    @DisplayName("feeder whose drt leg starts after the last pickup (access walk) gets no route either")
    void feederGuardChecksTheDrtLegItself() {
        RoutingModule walkThenDrt = request -> {
            Leg walk = PopulationUtils.createLeg(TransportMode.walk);
            walk.setDepartureTime(request.getDepartureTime());
            walk.setTravelTime(300);
            Leg drt = PopulationUtils.createLeg(TransportMode.drt);
            drt.setDepartureTime(request.getDepartureTime() + 300);
            return List.of(walk, drt);
        };
        RoutingModule guard = new ServiceWindowRoutingModule(walkThenDrt, W, TransportMode.drt);
        TransitStopFacility stop = new TransitScheduleFactoryImpl().createTransitStopFacility(
                Id.create("rail", TransitStopFacility.class), new Coord(6000, 0), false);
        stop.setLinkId(id("go"));
        Facility home = FacilitiesUtils.wrapLinkAndCoord(link("dep"), new Coord(-50, 0));
        assertThat(guard.calcRoute(DefaultRoutingRequest.withoutAttributes(home, stop, T_2259, null))).isNull();
    }

    @Test
    @DisplayName("main-mode trip (activity to activity) is routed even at 04:59: the mode-choice guard decides")
    void mainModeIsNotNulled() {
        RoutingModule guard = new ServiceWindowRoutingModule(drtLegAtDeparture(), W, TransportMode.drt);
        Facility a = FacilitiesUtils.wrapLinkAndCoord(link("dep"), new Coord(-50, 0));
        Facility b = FacilitiesUtils.wrapLinkAndCoord(link("go"), new Coord(6000, 0));
        assertThat(guard.calcRoute(DefaultRoutingRequest.withoutAttributes(a, b, T_0459, null)))
                .as("a null here becomes a silent walk fallback (routing mode drt, main_mode walk in output_trips)").isNotNull();
    }

    // ---- fixtures ---------------------------------------------------------------------------

    private static RoutingModule drtLegAtDeparture() {
        return (RoutingRequest request) -> {
            Leg drt = PopulationUtils.createLeg(TransportMode.drt);
            drt.setDepartureTime(request.getDepartureTime());
            List<PlanElement> trip = new ArrayList<>();
            trip.add(drt);
            return trip;
        };
    }

    private ServiceWindowRequestCreator creator(Recorder rec) {
        EventsManager events = EventsUtils.createEventsManager();
        events.addHandler(rec);
        events.initProcessing();
        return new ServiceWindowRequestCreator(TransportMode.drt, events, loadType, W);
    }

    private Route route(double maxWait) {
        return route(new DrtRouteConstraints(2000, 1500, maxWait, 300, 0));
    }

    private Route route(DrtRouteConstraints constraints) {
        DrtRoute r = new DrtRoute(id("dep"), id("go"));
        r.setDirectRideTime(302);
        r.setDistance(6000);
        r.setConstraints(constraints);
        r.setLoad(loadType.fromInt(1), loadType);
        return r;
    }

    private Link link(String id) {
        return net.getLinks().get(id(id));
    }

    private PassengerRequest request(String from, String to, double departure) {
        return DrtRequest.newBuilder()
                .id(Id.create("q", Request.class))
                .passengerIds(List.of(Id.createPersonId("p")))
                .mode(TransportMode.drt)
                .fromLink(link(from))
                .toLink(link(to))
                .earliestStartTime(departure)
                .latestStartTime(departure + MAX_WAIT)
                .latestArrivalTime(departure + 2000)
                .submissionTime(departure)
                .load(loadType.fromInt(1))
                .build();
    }

    private static final class Recorder implements DrtRequestSubmittedEventHandler {
        final List<DrtRequestSubmittedEvent> submitted = new ArrayList<>();

        @Override
        public void handleEvent(DrtRequestSubmittedEvent event) {
            submitted.add(event);
        }
    }
}
