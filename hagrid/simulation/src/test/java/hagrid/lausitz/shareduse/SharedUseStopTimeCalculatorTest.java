package hagrid.lausitz.shareduse;

import hagrid.lausitz.drt.PaxStopTimes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.drt.optimizer.VehicleEntry;
import org.matsim.contrib.drt.optimizer.Waypoint;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DetourTimeInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionGenerator.Insertion;
import org.matsim.contrib.drt.optimizer.insertion.InsertionWithDetourData.InsertionDetourData;
import org.matsim.contrib.drt.passenger.AcceptedDrtRequest;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.schedule.DefaultDrtStopTask;
import org.matsim.contrib.drt.schedule.DrtStayTask;
import org.matsim.contrib.drt.schedule.DrtStayTaskEndTimeCalculator;
import org.matsim.contrib.drt.schedule.DrtStopTask;
import org.matsim.contrib.drt.stops.MinimumStopDurationAdapter;
import org.matsim.contrib.drt.stops.ParallelStopTimeCalculator;
import org.matsim.contrib.drt.stops.PassengerStopDurationProvider;
import org.matsim.contrib.drt.stops.StopTimeCalculator;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleImpl;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.load.IntegersLoadType;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.path.OneToManyPathSearch.PathData;
import org.matsim.contrib.dvrp.schedule.DriveTaskUpdater;
import org.matsim.contrib.dvrp.schedule.Schedule;
import org.matsim.contrib.dvrp.schedule.ScheduleTimingUpdater;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.util.LeastCostPathCalculator;

import com.google.common.collect.ImmutableList;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec 2026-11-17 section 4.13 SU-03, decision 7.5 e: depot loading is ADDITIVE over the parcel
 * segments of one stop ({@code depotLoading=additive}), stateless. A new segment loads from
 * {@code max(previous stop end, insertion time)} for {@link SharedUse#depotPickupSeconds(int)}; the stop
 * end is the maximum of that, the passenger end from the provider and stop begin + parcel floor.
 * MATSim calls the stop-time calculator for every evaluated candidate, at commit and when shifting
 * stops, so the calculator must not keep state - the "stateless" block below pins that down through
 * MATSim's own {@link InsertionDetourTimeCalculator} and {@link ScheduleTimingUpdater}.
 */
@DisplayName("SharedUseStopTimeCalculator / depotLoading")
class SharedUseStopTimeCalculatorTest {

    private static final DvrpLoadType LOAD_TYPE = new IntegersLoadType("passengers", "parcels");
    private static final Network NET = network();
    private static final Link DEPOT = NET.getLinks().get(Id.createLinkId("depot"));
    private static final Link DOOR = NET.getLinks().get(Id.createLinkId("door"));
    private static final Link ELSEWHERE = NET.getLinks().get(Id.createLinkId("x"));

    /** Parcel segments by person id: n parcels each (ids must carry the parcel_ prefix). */
    private static final Map<String, Integer> SEGMENTS = Map.of(
            "parcel_s8", 8, "parcel_s12", 12,
            "parcel_a5", 5, "parcel_b5", 5, "parcel_c5", 5,
            "parcel_a1", 1, "parcel_b1", 1);

    private static final Map<Id<Person>, Integer> LOADS = loads();
    private static final Map<Id<Person>, Double> DWELLS = dwells();

    private static Map<Id<Person>, Integer> loads() {
        Map<Id<Person>, Integer> m = new java.util.HashMap<>();
        SEGMENTS.forEach((id, n) -> m.put(Id.createPersonId(id), n));
        return m;
    }

    private static Map<Id<Person>, Double> dwells() {
        Map<Id<Person>, Double> m = new java.util.HashMap<>();
        SEGMENTS.forEach((id, n) -> m.put(Id.createPersonId(id), SharedUse.segmentDwellSeconds(n)));
        return m;
    }

    private static Network network() {
        Network n = NetworkUtils.createNetwork();
        Node a = n.getFactory().createNode(Id.createNodeId("a"), new Coord(0, 0));
        Node b = n.getFactory().createNode(Id.createNodeId("b"), new Coord(1000, 0));
        Node c = n.getFactory().createNode(Id.createNodeId("c"), new Coord(1000, 1000));
        Node d = n.getFactory().createNode(Id.createNodeId("d"), new Coord(0, 1000));
        for (Node node : List.of(a, b, c, d)) {
            n.addNode(node);
        }
        n.addLink(n.getFactory().createLink(Id.createLinkId("depot"), a, b));
        n.addLink(n.getFactory().createLink(Id.createLinkId("door"), b, c));
        n.addLink(n.getFactory().createLink(Id.createLinkId("x"), c, d));
        return n;
    }

    /** A parcel segment request depot -> door with its parcels in the DvrpLoad (as DrtRequestCreator builds it). */
    private static DrtRequest parcel(String personId) {
        return DrtRequest.newBuilder().id(Id.create("r_" + personId, Request.class))
                .passengerIds(List.of(Id.createPersonId(personId))).mode("drt")
                .fromLink(DEPOT).toLink(DOOR)
                .load(DvrpLoadType.fromArray(LOAD_TYPE, 0, SEGMENTS.get(personId))).build();
    }

    private static DrtRequest pax(String personId) {
        return DrtRequest.newBuilder().id(Id.create("r_" + personId, Request.class))
                .passengerIds(List.of(Id.createPersonId(personId))).mode("drt")
                .fromLink(DEPOT).toLink(DOOR)
                .load(DvrpLoadType.fromArray(LOAD_TYPE, 1, 0)).build();
    }

    /** The 1c chain {@link SharedUseModule} builds for the two keys (production wiring). */
    private static StopTimeCalculator chain(PaxStopTimes pax, DepotLoading loading) {
        DrtConfigGroup drtCfg = new DrtConfigGroup();
        drtCfg.setStopDuration(pax == PaxStopTimes.HARMANN ? PaxStopTimes.BOARDING_S : 60.0);
        SharedUseModule module = new SharedUseModule(drtCfg, 600.0, pax, ChiGateForm.LEGS, loading);
        return module.stopTimeCalculator(module.stopDurationProvider(LOADS, DWELLS));
    }

    private static StopTimeCalculator additive() {
        return chain(PaxStopTimes.HARMANN, DepotLoading.ADDITIVE);
    }

    private static StopTimeCalculator parallel() {
        return chain(PaxStopTimes.HARMANN, DepotLoading.PARALLEL);
    }

    /** A depot stop opened at {@code begin} by {@code first}, as the scheduler builds it (init + add). */
    private static DrtStopTask openPickupStop(StopTimeCalculator calc, double begin, DrtRequest first) {
        DrtStopTask stop = new DefaultDrtStopTask(begin, calc.initEndTimeForPickup(null, begin, first), DEPOT);
        stop.addPickupRequest(AcceptedDrtRequest.createFromOriginalRequest(first));
        return stop;
    }

    /**
     * Commit of a pickup into an existing stop exactly as {@code DefaultRequestInsertionScheduler}
     * (drt 2025.0, lines 251-255) does it: add the request, then set the end time from
     * {@code updateEndTimeForPickup(vehicle, stop, now, request)}.
     */
    private static void commitPickup(StopTimeCalculator calc, DrtStopTask stop, double now, DrtRequest request) {
        stop.addPickupRequest(AcceptedDrtRequest.createFromOriginalRequest(request));
        stop.setEndTime(calc.updateEndTimeForPickup(null, stop, now, request));
    }

    // ---- additive vs parallel ------------------------------------------------------------

    @Test
    @DisplayName("two segments 8 + 12 at one depot stop: 600 s additive, 360 s parallel")
    void twoSegments() {
        for (PaxStopTimes pax : PaxStopTimes.values()) {
            StopTimeCalculator add = chain(pax, DepotLoading.ADDITIVE);
            DrtStopTask a = openPickupStop(add, 0.0, parcel("parcel_s8"));
            commitPickup(add, a, 0.0, parcel("parcel_s12"));
            assertThat(a.getEndTime()).as(pax + " additive: 240 + 360").isEqualTo(600.0);

            StopTimeCalculator par = chain(pax, DepotLoading.PARALLEL);
            DrtStopTask p = openPickupStop(par, 0.0, parcel("parcel_s8"));
            commitPickup(par, p, 0.0, parcel("parcel_s12"));
            assertThat(p.getEndTime()).as(pax + " parallel: max(240, 360)").isEqualTo(360.0);
        }
    }

    @Test
    @DisplayName("three segments of 5 parcels: 450 s additive, 150 s parallel")
    void threeSegments() {
        DrtStopTask a = openPickupStop(additive(), 0.0, parcel("parcel_a5"));
        commitPickup(additive(), a, 0.0, parcel("parcel_b5"));
        commitPickup(additive(), a, 0.0, parcel("parcel_c5"));
        assertThat(a.getEndTime()).isEqualTo(450.0);

        DrtStopTask p = openPickupStop(parallel(), 0.0, parcel("parcel_a5"));
        commitPickup(parallel(), p, 0.0, parcel("parcel_b5"));
        commitPickup(parallel(), p, 0.0, parcel("parcel_c5"));
        assertThat(p.getEndTime()).isEqualTo(150.0);
    }

    @Test
    @DisplayName("a passenger boarding at the depot stop: duration = max(passenger time, sum of loads)")
    void passengerRunsInParallelToTheLoading() {
        StopTimeCalculator calc = additive();
        DrtStopTask stop = openPickupStop(calc, 0.0, parcel("parcel_s8"));
        commitPickup(calc, stop, 0.0, parcel("parcel_s12"));
        // 28 s boarding < 600 s of loading: the stop keeps the sum
        assertThat(calc.updateEndTimeForPickup(null, stop, 0.0, pax("p1"))).isEqualTo(600.0);
        // a passenger time ABOVE the sum wins (provider with a 700 s boarding time)
        SharedUseStopTimeCalculator slowBoarding = new SharedUseStopTimeCalculator(
                new SharedUseStopDurationProvider(700.0, 0.0, LOADS, DWELLS), SharedUse.PARCEL_STOP_FLOOR_S, true);
        assertThat(slowBoarding.updateEndTimeForPickup(null, stop, 0.0, pax("p1"))).isEqualTo(700.0);
    }

    @Test
    @DisplayName("running stop: 1 parcel from 0 s (floor -> 60 s), a second 1-parcel segment at 55 s ends at 90 s")
    void runningStopLoadsAfterThePreviousEnd() {
        StopTimeCalculator calc = additive();
        DrtStopTask stop = openPickupStop(calc, 0.0, parcel("parcel_a1"));
        assertThat(stop.getEndTime()).as("30 s raw load lifted to the 60 s floor").isEqualTo(60.0);
        commitPickup(calc, stop, 55.0, parcel("parcel_b1"));
        assertThat(stop.getEndTime()).as("loads from max(60, 55) for 30 s - not 60 s").isEqualTo(90.0);
    }

    @Test
    @DisplayName("passenger first, then a segment: the loading runs parallel to the boarding (240 s, not 268 / 300 s)")
    void passengerFirstStopLoadsInParallel() {
        // spec SU-03: "Fahrgast-Ein- und -Ausstieg laufen weiter parallel". Without another parcel pickup
        // at the stop the segment loads from max(stop begin, insertion time), not from the passenger's end.
        for (PaxStopTimes pax : PaxStopTimes.values()) {
            StopTimeCalculator calc = chain(pax, DepotLoading.ADDITIVE);
            DrtStopTask stop = openPickupStop(calc, 0.0, pax("p1"));   // harmann 0..28, legacy 0..60 (floor)
            commitPickup(calc, stop, 0.0, parcel("parcel_s8"));
            assertThat(stop.getEndTime()).as(pax + ": max(28 | 60, 0 + 240)").isEqualTo(240.0);
            // a second segment at the same stop queues behind the first (other parcel pickup present)
            commitPickup(calc, stop, 0.0, parcel("parcel_s12"));
            assertThat(stop.getEndTime()).as(pax + ": 240 + 360").isEqualTo(600.0);
        }
    }

    @Test
    @DisplayName("stop with parcel drop-offs only: a joining segment takes the stop-begin branch (loads parallel)")
    void dropoffOnlyStopLoadsFromTheStopBegin() {
        // spec SU-03 reading (final review B9): a parcel DROP-OFF is not "another parcel pickup", so the
        // segment loads from max(stop begin, insertion time), not after the drop-off stop's end.
        for (PaxStopTimes pax : PaxStopTimes.values()) {
            StopTimeCalculator calc = chain(pax, DepotLoading.ADDITIVE);
            DrtRequest dropped = parcel("parcel_a1");
            DrtStopTask stop = new DefaultDrtStopTask(0.0, calc.initEndTimeForDropoff(null, 0.0, dropped), DOOR);
            stop.addDropoffRequest(AcceptedDrtRequest.createFromOriginalRequest(dropped));
            assertThat(stop.getEndTime()).as(pax + ": 1-parcel door dwell").isEqualTo(120.0);
            commitPickup(calc, stop, 0.0, parcel("parcel_s8"));
            assertThat(stop.getEndTime()).as(pax + ": max(120, 0 + 240), not 120 + 240").isEqualTo(240.0);
        }
    }

    @Test
    @DisplayName("passenger first: evaluate, then commit - the segment is counted exactly once (match by request id)")
    void passengerFirstEvaluateThenCommitCountsOnce() {
        StopTimeCalculator calc = additive();
        DrtStopTask stop = openPickupStop(calc, 100.0, pax("p1"));   // 100 .. 128
        VehicleEntry entry = entryWithPlannedDepotStop(stop);
        DetourTimeInfo evaluated = evaluateDocking(calc, entry, parcel("parcel_s8"));
        assertThat(evaluated.pickupDetourInfo.departureTime).as("loads 100 .. 340").isEqualTo(340.0);
        assertThat(stop.getEndTime()).as("evaluation leaves the plan alone").isEqualTo(128.0);
        // at commit the request is already in the stop; it is not "another" parcel pickup
        commitPickup(calc, stop, 40.0, parcel("parcel_s8"));
        assertThat(stop.getEndTime()).isEqualTo(340.0).isEqualTo(evaluated.pickupDetourInfo.departureTime);
    }

    @Test
    @DisplayName("shifting a stop by 120 s shifts its end by 120 s and keeps the accumulated duration")
    void shiftKeepsTheDuration() {
        StopTimeCalculator calc = additive();
        DrtStopTask stop = openPickupStop(calc, 0.0, parcel("parcel_s8"));
        commitPickup(calc, stop, 0.0, parcel("parcel_s12"));
        assertThat(calc.shiftEndTime(null, stop, 120.0)).isEqualTo(720.0);
    }

    // ---- passengers: additive alone changes no passenger time ----------------------------

    @Test
    @DisplayName("paxStopTimes x depotLoading on pure passenger stops: depotLoading changes no passenger time")
    void crossTableOnPassengerStops() {
        Map<PaxStopTimes, double[]> expected = Map.of(
                PaxStopTimes.LEGACY, new double[]{60, 60, 60, 60, 160},   // every stop floored at 60 s
                PaxStopTimes.HARMANN, new double[]{28, 18, 28, 28, 128}); // 28 s / 18 s, no floor
        for (PaxStopTimes pax : PaxStopTimes.values()) {
            for (DepotLoading loading : DepotLoading.values()) {
                StopTimeCalculator calc = chain(pax, loading);
                DrtStopTask stop = openPickupStop(calc, 0.0, pax("p1"));
                double[] got = {
                        calc.initEndTimeForPickup(null, 0.0, pax("p2")),
                        calc.initEndTimeForDropoff(null, 0.0, pax("p2")),
                        calc.updateEndTimeForPickup(null, stop, 0.0, pax("p2")),
                        calc.updateEndTimeForDropoff(null, stop, 0.0, pax("p2")),
                        calc.shiftEndTime(null, stop, 100.0)};
                assertThat(got).as(pax + " x " + loading).containsExactly(expected.get(pax));
            }
        }
    }

    // ---- parallel = B4 ------------------------------------------------------------------

    @Test
    @DisplayName("additive=false is the B4 calculator: all five methods equal ParcelFloor(Parallel) on a grid")
    void parallelIsTheB4Calculator() {
        PassengerStopDurationProvider provider = new SharedUseStopDurationProvider(
                PaxStopTimes.BOARDING_S, PaxStopTimes.ALIGHTING_S, LOADS, DWELLS);
        StopTimeCalculator b4 = new ParcelFloorStopTimeCalculator(new ParallelStopTimeCalculator(provider),
                SharedUse.PARCEL_STOP_FLOOR_S);
        StopTimeCalculator su = new SharedUseStopTimeCalculator(provider, SharedUse.PARCEL_STOP_FLOOR_S, false);
        List<DrtRequest> requests = List.of(pax("p1"), parcel("parcel_a1"), parcel("parcel_s8"), parcel("parcel_s12"));
        double[] times = {0.0, 10.0, 55.0, 300.0, 1000.0};
        for (DrtRequest opener : requests) {
            for (DrtRequest joiner : requests) {
                for (double t : times) {
                    DrtStopTask s1 = openPickupStop(b4, 0.0, opener);
                    DrtStopTask s2 = openPickupStop(su, 0.0, opener);
                    String as = opener.getId() + " + " + joiner.getId() + " @" + t;
                    assertThat(s2.getEndTime()).as(as).isEqualTo(s1.getEndTime());
                    assertThat(su.initEndTimeForPickup(null, t, joiner)).as(as)
                            .isEqualTo(b4.initEndTimeForPickup(null, t, joiner));
                    assertThat(su.initEndTimeForDropoff(null, t, joiner)).as(as)
                            .isEqualTo(b4.initEndTimeForDropoff(null, t, joiner));
                    assertThat(su.updateEndTimeForPickup(null, s2, t, joiner)).as(as)
                            .isEqualTo(b4.updateEndTimeForPickup(null, s1, t, joiner));
                    assertThat(su.updateEndTimeForDropoff(null, s2, t, joiner)).as(as)
                            .isEqualTo(b4.updateEndTimeForDropoff(null, s1, t, joiner));
                    assertThat(su.shiftEndTime(null, s2, t)).as(as).isEqualTo(b4.shiftEndTime(null, s1, t));
                }
            }
        }
    }

    @Test
    @DisplayName("module wiring: parallel keeps the B4 object graph, additive installs SharedUseStopTimeCalculator")
    void moduleWiring() {
        assertThat(chain(PaxStopTimes.HARMANN, DepotLoading.PARALLEL)).isInstanceOf(ParcelFloorStopTimeCalculator.class);
        assertThat(chain(PaxStopTimes.LEGACY, DepotLoading.PARALLEL)).isInstanceOf(MinimumStopDurationAdapter.class);
        assertThat(chain(PaxStopTimes.HARMANN, DepotLoading.ADDITIVE)).isInstanceOf(SharedUseStopTimeCalculator.class);
        // legacy floors EVERY stop (the native adapter) around the additive calculator
        assertThat(chain(PaxStopTimes.LEGACY, DepotLoading.ADDITIVE)).isInstanceOf(MinimumStopDurationAdapter.class);
    }

    // ---- stateless: MATSim's evaluation, commit and shift paths --------------------------

    /** A vehicle entry: start somewhere else, then the depot stop (index 1), then nothing. */
    private static VehicleEntry entryWithPlannedDepotStop(DrtStopTask depotStop) {
        Waypoint.Start start = new Waypoint.Start(null, ELSEWHERE, 0.0, LOAD_TYPE.getEmptyLoad());
        Waypoint.Stop stop = new Waypoint.Stop(depotStop, LOAD_TYPE.getEmptyLoad(), LOAD_TYPE);
        return new VehicleEntry(null, start, ImmutableList.of(stop), null, List.of(0.0), 0.0);
    }

    private static PathData path(double tt) {
        return new PathData(new LeastCostPathCalculator.Path(null, Collections.emptyList(), tt, tt), 0.0);
    }

    /** Evaluates docking {@code request} at the planned depot stop (pickup index 1) via MATSim's calculator. */
    private static DetourTimeInfo evaluateDocking(StopTimeCalculator calc, VehicleEntry entry, DrtRequest request) {
        Insertion insertion = new Insertion(request, entry, 1, 1);
        InsertionDetourData data = new InsertionDetourData(path(0.0), path(500.0), path(500.0), path(0.0));
        return new InsertionDetourTimeCalculator(calc, null).calculateDetourTimeInfo(insertion, data, request);
    }

    @Test
    @DisplayName("stateless: the same evaluation twice gives the same result and leaves the plan unchanged")
    void evaluationIsRepeatable() {
        StopTimeCalculator calc = additive();
        DrtStopTask stop = openPickupStop(calc, 100.0, parcel("parcel_a1"));   // 100 .. 160
        VehicleEntry entry = entryWithPlannedDepotStop(stop);

        DetourTimeInfo first = evaluateDocking(calc, entry, parcel("parcel_b1"));
        DetourTimeInfo second = evaluateDocking(calc, entry, parcel("parcel_b1"));
        assertThat(first.pickupDetourInfo.departureTime).as("loads 160 .. 190").isEqualTo(190.0);
        assertThat(second.pickupDetourInfo.departureTime).isEqualTo(first.pickupDetourInfo.departureTime);
        assertThat(second.getTotalTimeLoss()).isEqualTo(first.getTotalTimeLoss());
        assertThat(stop.getEndTime()).as("an evaluation never writes the plan").isEqualTo(160.0);
        assertThat(stop.getPickupRequests()).hasSize(1);
    }

    @Test
    @DisplayName("stateless: an evaluated but rejected candidate leaves the stop end of the plan unchanged")
    void rejectedCandidateLeavesNoTrace() {
        StopTimeCalculator calc = additive();
        DrtStopTask stop = openPickupStop(calc, 100.0, parcel("parcel_a1"));
        VehicleEntry entry = entryWithPlannedDepotStop(stop);
        evaluateDocking(calc, entry, parcel("parcel_s12"));   // evaluated, then another candidate wins
        assertThat(stop.getEndTime()).isEqualTo(160.0);
        // the next candidate is priced as if the rejected one had never been looked at
        assertThat(evaluateDocking(calc, entry, parcel("parcel_b1")).pickupDetourInfo.departureTime).isEqualTo(190.0);
    }

    @Test
    @DisplayName("stateless: evaluate, then commit - the segment is counted exactly once")
    void evaluateThenCommitCountsOnce() {
        StopTimeCalculator calc = additive();
        DrtStopTask stop = openPickupStop(calc, 100.0, parcel("parcel_a1"));
        VehicleEntry entry = entryWithPlannedDepotStop(stop);
        DetourTimeInfo evaluated = evaluateDocking(calc, entry, parcel("parcel_b1"));
        commitPickup(calc, stop, 40.0, parcel("parcel_b1"));   // committed at now = 40 s, before the stop begins
        assertThat(stop.getEndTime()).as("160 + 30 once, as evaluated").isEqualTo(190.0)
                .isEqualTo(evaluated.pickupDetourInfo.departureTime);
    }

    @Test
    @DisplayName("stateless: a future stop 1000..1090 (two single-parcel segments) shifted by ScheduleTimingUpdater keeps 90 s")
    void scheduleTimingUpdaterKeepsTheDuration() {
        StopTimeCalculator calc = additive();
        DvrpVehicle vehicle = new DvrpVehicleImpl(ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create("v1", DvrpVehicle.class)).startLinkId(DEPOT.getId())
                .capacity(DvrpLoadType.fromArray(LOAD_TYPE, 8, 20)).serviceBeginTime(0.0).serviceEndTime(86_400.0).build(), DEPOT);
        Schedule schedule = vehicle.getSchedule();
        DrtStopTask stop = openPickupStop(calc, 1000.0, parcel("parcel_a1"));   // 1000 .. 1060
        commitPickup(calc, stop, 500.0, parcel("parcel_b1"));                  // committed at 500 s
        assertThat(stop.getEndTime()).isEqualTo(1090.0);
        schedule.addTask(new DrtStayTask(0.0, 1000.0, DEPOT));
        schedule.addTask(stop);
        schedule.addTask(new DrtStayTask(1090.0, 86_400.0, DEPOT));

        new ScheduleTimingUpdater(null, new DrtStayTaskEndTimeCalculator(calc), DriveTaskUpdater.NOOP)
                .updateTimingsStartingFromTaskIdx(vehicle, 1, 1300.0);

        assertThat(stop.getBeginTime()).isEqualTo(1300.0);
        assertThat(stop.getEndTime() - stop.getBeginTime()).as("not rebuilt from the raw 30 + 30 s").isEqualTo(90.0);
    }
}
