package hagrid.lausitz.shareduse;

import hagrid.lausitz.drt.PaxStopTimes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.drt.passenger.AcceptedDrtRequest;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.schedule.DefaultDrtStopTask;
import org.matsim.contrib.drt.schedule.DrtStopTask;
import org.matsim.contrib.drt.stops.MinimumStopDurationAdapter;
import org.matsim.contrib.drt.stops.PassengerStopDurationProvider;
import org.matsim.contrib.drt.stops.StopTimeCalculator;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.core.network.NetworkUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec 2026-11-17 section 4.4: one parcel stop floor ({@link SharedUse#PARCEL_STOP_FLOOR_S}) that
 * only stops WITH a parcel get. Two layers are tested: the calculator itself, and the 1c chain
 * {@link SharedUseModule} builds per {@code paxStopTimes} (provider + calculator), so a module that
 * kept the old all-stops floor under harmann fails here.
 */
@DisplayName("ParcelFloorStopTimeCalculator / 1c stop times")
class ParcelFloorStopTimeCalculatorTest {

    private static final String PARCEL_1 = "parcel_dhl_1_B2C";   // 1 parcel: raw depot load 30 s, door dwell 120 s
    private static final String PAX = "p42";
    private static final Link LINK = link();

    private static final Map<Id<org.matsim.api.core.v01.population.Person>, Integer> LOADS =
            Map.of(Id.createPersonId(PARCEL_1), 1);
    private static final Map<Id<org.matsim.api.core.v01.population.Person>, Double> DWELLS =
            Map.of(Id.createPersonId(PARCEL_1), SharedUse.segmentDwellSeconds(1));

    private static Link link() {
        Network n = NetworkUtils.createNetwork();
        Node a = n.getFactory().createNode(Id.createNodeId("a"), new Coord(0, 0));
        Node b = n.getFactory().createNode(Id.createNodeId("b"), new Coord(100, 0));
        n.addNode(a);
        n.addNode(b);
        Link l = n.getFactory().createLink(Id.createLinkId("l"), a, b);
        n.addLink(l);
        return l;
    }

    private static DrtRequest request(String id, String personId) {
        return DrtRequest.newBuilder().id(Id.create(id, Request.class))
                .passengerIds(List.of(Id.createPersonId(personId))).mode("drt").build();
    }

    /** The 1c stop-time chain {@link SharedUseModule} builds for {@code variant}. */
    private static StopTimeCalculator chain(PaxStopTimes variant) {
        DrtConfigGroup drtCfg = new DrtConfigGroup();
        drtCfg.setStopDuration(variant == PaxStopTimes.HARMANN ? PaxStopTimes.BOARDING_S : 60.0);
        SharedUseModule module = new SharedUseModule(drtCfg, 600.0, variant);
        PassengerStopDurationProvider provider = module.stopDurationProvider(LOADS, DWELLS);
        return module.stopTimeCalculator(provider);
    }

    /** A stop opened at t=0 by {@code first} (pickup), as the scheduler builds it. */
    private static DrtStopTask pickupStop(StopTimeCalculator calc, DrtRequest first) {
        double end = calc.initEndTimeForPickup(null, 0.0, first);
        DrtStopTask stop = new DefaultDrtStopTask(0.0, end, LINK);
        stop.addPickupRequest(AcceptedDrtRequest.createFromOriginalRequest(first));
        return stop;
    }

    // ---- 1c chain under harmann ------------------------------------------------------

    @Test
    @DisplayName("harmann 1c: single-parcel depot pickup (raw 30 s) is lifted to the 60 s floor")
    void singleParcelPickupGetsTheFloor() {
        StopTimeCalculator calc = chain(PaxStopTimes.HARMANN);
        assertThat(calc).isInstanceOf(ParcelFloorStopTimeCalculator.class);
        assertThat(calc.initEndTimeForPickup(null, 0.0, request("r1", PARCEL_1))).isEqualTo(60.0);
        assertThat(calc.initEndTimeForDropoff(null, 0.0, request("r1", PARCEL_1)))
                .as("door dwell 120 s is above the floor").isEqualTo(120.0);
    }

    @Test
    @DisplayName("harmann 1c: a passenger alone boards in 28 s and alights in 18 s (no 60 s floor)")
    void passengerAloneHasNoFloor() {
        StopTimeCalculator calc = chain(PaxStopTimes.HARMANN);
        assertThat(calc.initEndTimeForPickup(null, 0.0, request("r2", PAX))).isEqualTo(28.0);
        assertThat(calc.initEndTimeForDropoff(null, 0.0, request("r2", PAX))).isEqualTo(18.0);
        DrtStopTask stop = pickupStop(calc, request("r2", PAX));
        assertThat(calc.updateEndTimeForDropoff(null, stop, 0.0, request("r3", PAX)))
                .as("pickup + dropoff of passengers in parallel").isEqualTo(28.0);
        assertThat(calc.shiftEndTime(null, stop, 100.0)).as("shift keeps the 28 s").isEqualTo(128.0);
    }

    @Test
    @DisplayName("harmann 1c: mixed stop passenger + parcel at the same link = max(28, parcel time, 60)")
    void mixedStopTakesTheMaximum() {
        StopTimeCalculator calc = chain(PaxStopTimes.HARMANN);
        // passenger opens the stop (28 s), a single-parcel pickup (raw 30 s) joins: floor 60 wins
        DrtStopTask paxStop = pickupStop(calc, request("r2", PAX));
        assertThat(calc.updateEndTimeForPickup(null, paxStop, 0.0, request("r1", PARCEL_1))).isEqualTo(60.0);
        // a parcel door delivery (120 s) joins the passenger stop: the parcel time wins
        assertThat(calc.updateEndTimeForDropoff(null, paxStop, 0.0, request("r1", PARCEL_1))).isEqualTo(120.0);
        // parcel opens the stop (60), a passenger joins: the stop keeps the parcel's floor
        DrtStopTask parcelStop = pickupStop(calc, request("r1", PARCEL_1));
        assertThat(parcelStop.getEndTime()).isEqualTo(60.0);
        assertThat(calc.updateEndTimeForPickup(null, parcelStop, 0.0, request("r2", PAX))).isEqualTo(60.0);
        assertThat(calc.updateEndTimeForDropoff(null, parcelStop, 50.0, request("r2", PAX)))
                .as("dropoff at t=50 into a parcel stop: floored from the insertion time like the adapter")
                .isEqualTo(110.0);
        assertThat(calc.shiftEndTime(null, parcelStop, 100.0)).isEqualTo(160.0);
    }

    // ---- legacy chain = the state before the key -------------------------------------

    @Test
    @DisplayName("legacy 1c: MinimumStopDurationAdapter at 60 s on every stop, passenger dropoff 0 s raw")
    void legacyChainIsUnchanged() {
        StopTimeCalculator calc = chain(PaxStopTimes.LEGACY);
        assertThat(calc).isInstanceOf(MinimumStopDurationAdapter.class);
        assertThat(calc.initEndTimeForPickup(null, 0.0, request("r2", PAX))).isEqualTo(60.0);
        assertThat(calc.initEndTimeForDropoff(null, 0.0, request("r2", PAX))).isEqualTo(60.0);
        assertThat(calc.initEndTimeForPickup(null, 0.0, request("r1", PARCEL_1))).isEqualTo(60.0);
        assertThat(calc.initEndTimeForDropoff(null, 0.0, request("r1", PARCEL_1))).isEqualTo(120.0);
    }

    // ---- the calculator on its own ---------------------------------------------------

    @Test
    @DisplayName("the floor is the constructor argument and only applies where a parcel is involved")
    void floorOnlyWithParcel() {
        PassengerStopDurationProvider flat = new PassengerStopDurationProvider() {
            @Override
            public double calcPickupDuration(org.matsim.contrib.dvrp.fleet.DvrpVehicle v, DrtRequest r) {
                return 10.0;
            }

            @Override
            public double calcDropoffDuration(org.matsim.contrib.dvrp.fleet.DvrpVehicle v, DrtRequest r) {
                return 5.0;
            }
        };
        StopTimeCalculator calc = new ParcelFloorStopTimeCalculator(
                new org.matsim.contrib.drt.stops.ParallelStopTimeCalculator(flat), 45.0);
        assertThat(calc.initEndTimeForPickup(null, 0.0, request("r2", PAX))).isEqualTo(10.0);
        assertThat(calc.initEndTimeForDropoff(null, 0.0, request("r2", PAX))).isEqualTo(5.0);
        assertThat(calc.initEndTimeForPickup(null, 0.0, request("r1", PARCEL_1))).isEqualTo(45.0);
        assertThat(calc.initEndTimeForDropoff(null, 0.0, request("r1", PARCEL_1))).isEqualTo(45.0);
        assertThat(SharedUse.PARCEL_STOP_FLOOR_S).as("the one parcel floor of section 4.4").isEqualTo(60.0);
    }
}
