package hagrid.lausitz.drt;

import com.google.common.collect.ImmutableList;
import hagrid.lausitz.shareduse.SharedUse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.drt.optimizer.VehicleEntry;
import org.matsim.contrib.drt.optimizer.Waypoint;
import org.matsim.contrib.drt.optimizer.insertion.CostCalculationStrategy;
import org.matsim.contrib.drt.optimizer.insertion.InsertionCostCalculator;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DetourTimeInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DropoffDetourInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.PickupDetourInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionGenerator.Insertion;
import org.matsim.contrib.drt.passenger.AcceptedDrtRequest;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.schedule.DefaultDrtStopTask;
import org.matsim.contrib.drt.schedule.DrtStopTask;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleImpl;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.schedule.Task;
import org.matsim.core.network.NetworkUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runner key {@code drtEnforceRideCap} (task DC): the ride-cap check of {@link RideCapVehicleEntry} on hand-built
 * vehicle entries, with the detour times given directly (the QSim side is {@code RideCapEndToEndTest}).
 *
 * <p>Stop indices follow MATSim's {@code InsertionGenerator}: insertion point {@code i} lies after waypoint {@code i}
 * (0 = the vehicle's start, {@code i} = stop {@code i - 1}). A ride is the planned arrival at the dropoff stop minus
 * the planned departure of the pickup stop, the convention of the native check for the request being inserted.
 */
@DisplayName("drtEnforceRideCap: ride-cap check on hand-built vehicle entries")
class RideCapVehicleEntryTest {

    private static final IntegerLoadType LOAD = new IntegerLoadType("passengers");
    private final Network net = network();
    private final Link l1 = net.getLinks().get(Id.createLinkId("l1"));
    private final Link l2 = net.getLinks().get(Id.createLinkId("l2"));
    private final Link l3 = net.getLinks().get(Id.createLinkId("l3"));
    private final Link l4 = net.getLinks().get(Id.createLinkId("l4"));
    private final DvrpVehicle vehicle = vehicle(l4);

    // ============================================================== scheduled passenger (pickup stop in the entry)

    /** S0 = pickup A at l1 (100..160), S1 = dropoff A at l2 (860..878): planned ride 700 s. */
    private VehicleEntry scheduledA(double maxRide, String person) {
        AcceptedDrtRequest a = accepted("A", person, l1, l2, maxRide);
        DefaultDrtStopTask s0 = stop(100, 160, l1);
        s0.addPickupRequest(a);
        DefaultDrtStopTask s1 = stop(860, 878, l2);
        s1.addDropoffRequest(a);
        return entry(null, l4, 50, List.of(s0, s1));
    }

    @Test
    @DisplayName("scheduled passenger: a detour between its pickup and dropoff beyond its budget is infeasible")
    void scheduledDetourBeyondBudget() {
        RideCapVehicleEntry e = RideCapVehicleEntry.of(scheduledA(800, "pax_a"));   // budget 100 s
        assertThat(e.cappedRequests()).isEqualTo(1);
        DrtRequest b = request("B", "pax_b", l3, l3);
        // B picked up and dropped between S0 and S1: A's ride grows by the whole loss
        assertThat(e.violatesRideCap(new Insertion(b, e, 1, 1), info(400, 150, 500, 0))).isTrue();
        assertThat(e.violatesRideCap(new Insertion(b, e, 1, 1), info(400, 60, 500, 40))).isFalse();
        assertThat(e.violatesRideCap(new Insertion(b, e, 1, 1), info(400, 60, 500, 41))).isTrue();
        // B's dropoff after S1: only the pickup loss falls inside A's ride
        assertThat(e.violatesRideCap(new Insertion(b, e, 1, 2), info(400, 100, 1500, 900))).isFalse();
        assertThat(e.violatesRideCap(new Insertion(b, e, 1, 2), info(400, 101, 1500, 900))).isTrue();
        // B entirely after A's dropoff: A unaffected whatever the loss
        assertThat(e.violatesRideCap(new Insertion(b, e, 2, 2), info(1000, 5000, 2000, 5000))).isFalse();
        // B entirely before A's pickup: A's pickup and dropoff shift alike, its ride does not grow
        assertThat(e.violatesRideCap(new Insertion(b, e, 0, 0), info(60, 3000, 90, 3000))).isFalse();
    }

    @Test
    @DisplayName("a pickup merged into the pickup stop delays that stop's departure as much as everything after it")
    void pickupMergedIntoPickupStop() {
        // budget 0 s: any growth of A's ride is infeasible
        RideCapVehicleEntry e = RideCapVehicleEntry.of(scheduledA(700, "pax_a"));
        DrtRequest b = request("B", "pax_b", l1, l3);   // B boards at S0's link
        // S0 departs 30 s later (190 instead of 160), every later stop too: A's ride is unchanged
        assertThat(e.violatesRideCap(new Insertion(b, e, 1, 2), info(190, 30, 1200, 300))).isFalse();
        // the same loss without the merge (B boards on another link) stretches A's ride
        DrtRequest c = request("C", "pax_c", l3, l3);
        assertThat(e.violatesRideCap(new Insertion(c, e, 1, 2), info(230, 30, 1200, 300))).isTrue();
    }

    @Test
    @DisplayName("a dropoff merged into a stop delays that stop's departure by the dropoff loss too")
    void dropoffMergedIntoStop() {
        // S0 pickup A (l1, 100..160), S1 dropoff A + pickup C (l2, 860..878), S2 dropoff C (l3, 1500..1518)
        AcceptedDrtRequest a = accepted("A", "pax_a", l1, l2, 760);     // planned 700, budget 60
        AcceptedDrtRequest c = accepted("C", "pax_c", l2, l3, 622);     // planned 1500 - 878 = 622, budget 0
        DefaultDrtStopTask s0 = stop(100, 160, l1);
        s0.addPickupRequest(a);
        DefaultDrtStopTask s1 = stop(860, 878, l2);
        s1.addDropoffRequest(a);
        s1.addPickupRequest(c);
        DefaultDrtStopTask s2 = stop(1500, 1518, l3);
        s2.addDropoffRequest(c);
        RideCapVehicleEntry e = RideCapVehicleEntry.of(entry(null, l4, 50, List.of(s0, s1, s2)));
        assertThat(e.cappedRequests()).isEqualTo(2);
        // B boards between S0 and S1 (+50 s for every later stop) and alights AT S1 (+20 s there, extending S1)
        DrtRequest b = request("B", "pax_b", l4, l2);
        // A: +50 at S1 <= 60; C: S1 departs +70, S2 arrives +70, ride unchanged
        assertThat(e.violatesRideCap(new Insertion(b, e, 1, 2), info(400, 50, 910, 20))).isFalse();
        // A: +61 > 60
        assertThat(e.violatesRideCap(new Insertion(b, e, 1, 2), info(400, 61, 921, 20))).isTrue();
    }

    @Test
    @DisplayName("passenger in the ongoing pickup stop: a pickup merged into that stop does not stretch its ride")
    void passengerInStartedStop() {
        AcceptedDrtRequest a = accepted("A", "pax_a", l1, l2, 700);     // budget 0
        DefaultDrtStopTask start = stop(100, 160, l1);
        start.addPickupRequest(a);
        DefaultDrtStopTask s0 = stop(860, 878, l2);
        s0.addDropoffRequest(a);
        RideCapVehicleEntry e = RideCapVehicleEntry.of(entry(start, l1, 160, List.of(s0)));
        assertThat(e.cappedRequests()).isEqualTo(1);
        // B boards at the ongoing stop: it ends 30 s later, everything after it too
        DrtRequest b = request("B", "pax_b", l1, l3);
        assertThat(e.violatesRideCap(new Insertion(b, e, 0, 1), info(190, 30, 1200, 300))).isFalse();
        // B boards elsewhere first: A's ride grows by the pickup loss
        DrtRequest c = request("C", "pax_c", l3, l3);
        assertThat(e.violatesRideCap(new Insertion(c, e, 0, 1), info(300, 30, 1200, 300))).isTrue();
    }

    @Test
    @DisplayName("a passenger already over its cap: no further growth, but an insertion that adds nothing is fine")
    void alreadyOverCap() {
        RideCapVehicleEntry e = RideCapVehicleEntry.of(scheduledA(650, "pax_a"));   // planned 700 > 650
        DrtRequest b = request("B", "pax_b", l3, l3);
        assertThat(e.violatesRideCap(new Insertion(b, e, 2, 2), info(1000, 500, 1100, 50))).isFalse();
        assertThat(e.violatesRideCap(new Insertion(b, e, 1, 2), info(400, 1, 1500, 0))).isTrue();
    }

    // ============================================================== scope

    @Test
    @DisplayName("parcels (parcel_ persons) and requests without a cap are not capped")
    void parcelsAndUncappedRequestsExcluded() {
        RideCapVehicleEntry parcel = RideCapVehicleEntry.of(scheduledA(700, SharedUse.PARCEL_PERSON_PREFIX + "x"));
        RideCapVehicleEntry uncapped = RideCapVehicleEntry.of(scheduledA(Double.POSITIVE_INFINITY, "pax_a"));
        DrtRequest b = request("B", "pax_b", l3, l3);
        for (RideCapVehicleEntry e : List.of(parcel, uncapped)) {
            assertThat(e.cappedRequests()).isZero();
            assertThat(e.violatesRideCap(new Insertion(b, e, 1, 1), info(400, 5000, 900, 5000))).isFalse();
        }
        // positive control: the same entry with a passenger is capped
        RideCapVehicleEntry pax = RideCapVehicleEntry.of(scheduledA(700, "pax_a"));
        assertThat(pax.violatesRideCap(new Insertion(b, pax, 1, 1), info(400, 5000, 900, 5000))).isTrue();
    }

    @Test
    @DisplayName("the entry keeps the native content (start, stops, slack, stays)")
    void entryContentUnchanged() {
        VehicleEntry native0 = scheduledA(800, "pax_a");
        RideCapVehicleEntry e = RideCapVehicleEntry.of(native0);
        assertThat(e.vehicle).isSameAs(native0.vehicle);
        assertThat(e.start).isSameAs(native0.start);
        assertThat(e.stops).isSameAs(native0.stops);
        assertThat(e.createTime).isEqualTo(native0.createTime);
        for (int i = -1; i <= native0.stops.size(); i++) {
            assertThat(e.getSlackTime(i)).isEqualTo(native0.getSlackTime(i));
        }
        assertThat(e.getPrecedingStayTime(1)).isEqualTo(native0.getPrecedingStayTime(1));
    }

    // ============================================================== strategy

    @Test
    @DisplayName("strategy: native verdict first; a cap violation makes a feasible insertion infeasible; native cost kept")
    void strategy() {
        RideCapCostCalculationStrategy s = new RideCapCostCalculationStrategy((r, i, d) -> 123.0);
        RideCapVehicleEntry e = RideCapVehicleEntry.of(scheduledA(800, "pax_a"));
        DrtRequest b = request("B", "pax_b", l3, l3);
        assertThat(s.calcCost(b, new Insertion(b, e, 1, 1), info(400, 50, 500, 0))).isEqualTo(123.0);
        assertThat(s.calcCost(b, new Insertion(b, e, 1, 1), info(400, 150, 500, 0)))
                .isEqualTo(InsertionCostCalculator.INFEASIBLE_SOLUTION_COST);
        CostCalculationStrategy infeasible = (r, i, d) -> InsertionCostCalculator.INFEASIBLE_SOLUTION_COST;
        assertThat(new RideCapCostCalculationStrategy(infeasible).calcCost(b, new Insertion(b, e, 1, 1),
                info(400, 50, 500, 0))).isEqualTo(InsertionCostCalculator.INFEASIBLE_SOLUTION_COST);
        assertThat(s.calcCost(b, null, info(400, 5000, 500, 0))).isEqualTo(123.0);
    }

    @Test
    @DisplayName("strategy: an entry that did not come from RideCapEntryFactory fails loudly")
    void strategyRejectsForeignEntry() {
        RideCapCostCalculationStrategy s = new RideCapCostCalculationStrategy((r, i, d) -> 1.0);
        VehicleEntry nativeEntry = scheduledA(800, "pax_a");
        DrtRequest b = request("B", "pax_b", l3, l3);
        assertThatThrownBy(() -> s.calcCost(b, new Insertion(b, nativeEntry, 1, 1), info(400, 50, 500, 0)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("RideCapVehicleEntry");
    }

    // ============================================================== micro benchmark

    /**
     * Cost of the check on a full 8-seat vehicle: 8 passengers in the schedule (4 on board, i.e. picked up in the
     * started stop, 4 scheduled), 12 stops, every pickup/dropoff index pair (91 insertions). Reports ns per call of the
     * check alone and the per-entry precomputation; asserts only the result, not the time.
     */
    @Test
    @DisplayName("micro benchmark: O(stops) per insertion, reported in the log")
    void microBenchmark() {
        DefaultDrtStopTask start = stop(0, 30, l1);
        List<DrtStopTask> stops = new ArrayList<>();
        List<AcceptedDrtRequest> scheduled = new ArrayList<>();
        double t = 100;
        for (int i = 0; i < 4; i++) {
            AcceptedDrtRequest onboard = accepted("on" + i, "pax_on" + i, l1, l2, 4000);
            start.addPickupRequest(onboard);
            AcceptedDrtRequest s = accepted("s" + i, "pax_s" + i, l3, l2, 4000);
            scheduled.add(s);
            DefaultDrtStopTask p = stop(t, t + 28, i % 2 == 0 ? l3 : l4);
            p.addPickupRequest(s);
            stops.add(p);
            t += 300;
            DefaultDrtStopTask d = stop(t, t + 18, l2);
            d.addDropoffRequest(onboard);
            stops.add(d);
            t += 300;
        }
        for (AcceptedDrtRequest s : scheduled) {
            DefaultDrtStopTask d = stop(t, t + 18, s.getToLink());
            d.addDropoffRequest(s);
            stops.add(d);
            t += 300;
        }
        VehicleEntry nativeEntry = entry(start, l1, 30, stops);
        RideCapVehicleEntry e = RideCapVehicleEntry.of(nativeEntry);
        assertThat(e.cappedRequests()).isEqualTo(8);
        DrtRequest b = request("B", "pax_b", l4, l3);
        List<Insertion> insertions = new ArrayList<>();
        int n = stops.size();
        for (int p = 0; p <= n; p++) {
            for (int q = p; q <= n; q++) {
                insertions.add(new Insertion(b, e, p, q));
            }
        }
        DetourTimeInfo small = info(500, 60, 900, 30);
        int violating = 0;
        for (Insertion ins : insertions) {
            violating += e.violatesRideCap(ins, small) ? 1 : 0;
        }
        assertThat(violating).as("budgets of >= 1500 s are not exhausted by 90 s").isZero();

        int rounds = 20_000;
        long sink = 0;
        long t0 = System.nanoTime();
        for (int r = 0; r < rounds; r++) {
            for (Insertion ins : insertions) {
                sink += e.violatesRideCap(ins, small) ? 1 : 0;
            }
        }
        long checkNs = System.nanoTime() - t0;
        long t1 = System.nanoTime();
        for (int r = 0; r < rounds; r++) {
            sink += RideCapVehicleEntry.of(nativeEntry).cappedRequests();
        }
        long entryNs = System.nanoTime() - t1;
        // for scale: the native strategy's own work on the same insertions
        CostCalculationStrategy nativeStrategy = new CostCalculationStrategy.RejectSoftConstraintViolations();
        long t2 = System.nanoTime();
        double costSink = 0;
        for (int r = 0; r < rounds; r++) {
            for (Insertion ins : insertions) {
                costSink += nativeStrategy.calcCost(b, ins, small);
            }
        }
        long nativeNs = System.nanoTime() - t2;
        System.out.printf("RIDECAP_BENCH stops=%d insertions=%d check_ns_per_insertion=%.1f"
                        + " native_strategy_ns_per_insertion=%.1f precompute_ns_per_entry=%.1f (sink %d %.0f)%n",
                n, insertions.size(), (double) checkNs / ((long) rounds * insertions.size()),
                (double) nativeNs / ((long) rounds * insertions.size()), (double) entryNs / rounds, sink, costSink);
    }

    // ============================================================== fixture

    private static DetourTimeInfo info(double pickupDeparture, double pickupLoss, double dropoffArrival,
                                       double dropoffLoss) {
        return new DetourTimeInfo(new PickupDetourInfo(pickupDeparture, pickupLoss),
                new DropoffDetourInfo(dropoffArrival, dropoffLoss));
    }

    private static DefaultDrtStopTask stop(double begin, double end, Link link) {
        return new DefaultDrtStopTask(begin, end, link);
    }

    private VehicleEntry entry(DrtStopTask startTask, Link startLink, double startTime, List<? extends DrtStopTask> tasks) {
        List<Waypoint.Stop> stops = new ArrayList<>();
        for (DrtStopTask task : tasks) {
            stops.add(new Waypoint.Stop(task, LOAD.getEmptyLoad(), LOAD));
        }
        double[] slack = new double[stops.size() + 2];
        List<Double> stays = new ArrayList<>(Collections.nCopies(stops.size(), 0.0));
        Task start = startTask;
        return new VehicleEntry(vehicle, new Waypoint.Start(start, startLink, startTime, LOAD.getEmptyLoad()),
                ImmutableList.copyOf(stops), slack, stays, startTime);
    }

    private static DrtRequest request(String id, String person, Link from, Link to) {
        return request(id, person, from, to, Double.POSITIVE_INFINITY);
    }

    private static DrtRequest request(String id, String person, Link from, Link to, double maxRide) {
        return DrtRequest.newBuilder()
                .id(Id.create(id, Request.class))
                .passengerIds(List.of(Id.createPersonId(person)))
                .mode(TransportMode.drt)
                .fromLink(from)
                .toLink(to)
                .submissionTime(0)
                .earliestStartTime(0)
                .latestStartTime(100_000)
                .latestArrivalTime(100_000)
                .maxRideDuration(maxRide)
                .load(LOAD.fromInt(1))
                .build();
    }

    private static AcceptedDrtRequest accepted(String id, String person, Link from, Link to, double maxRide) {
        return AcceptedDrtRequest.createFromOriginalRequest(request(id, person, from, to, maxRide));
    }

    private static DvrpVehicle vehicle(Link start) {
        return new DvrpVehicleImpl(ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create("v", DvrpVehicle.class))
                .startLinkId(start.getId())
                .capacity(8)
                .serviceBeginTime(0)
                .serviceEndTime(100_000)
                .build(), start);
    }

    private static Network network() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node a = node(n, f, "a", 0, 0);
        Node b = node(n, f, "b", 1000, 0);
        Node c = node(n, f, "c", 2000, 0);
        Node d = node(n, f, "d", 3000, 0);
        Node e = node(n, f, "e", 4000, 0);
        link(n, f, "l1", a, b);
        link(n, f, "l2", b, c);
        link(n, f, "l3", c, d);
        link(n, f, "l4", d, e);
        return n;
    }

    private static Node node(Network n, NetworkFactory f, String id, double x, double y) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, y));
        n.addNode(node);
        return node;
    }

    private static void link(Network n, NetworkFactory f, String id, Node a, Node b) {
        Link l = f.createLink(Id.createLinkId(id), a, b);
        l.setLength(1000);
        l.setFreespeed(10);
        l.setCapacity(1800);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car, TransportMode.drt));
        n.addLink(l);
    }
}
