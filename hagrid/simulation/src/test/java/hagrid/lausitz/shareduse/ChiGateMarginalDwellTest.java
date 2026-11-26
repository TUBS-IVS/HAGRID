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
import org.matsim.contrib.drt.optimizer.insertion.InsertionCostCalculator;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator;
import org.matsim.contrib.drt.optimizer.insertion.InsertionDetourTimeCalculator.DetourTimeInfo;
import org.matsim.contrib.drt.optimizer.insertion.InsertionGenerator.Insertion;
import org.matsim.contrib.drt.optimizer.insertion.InsertionWithDetourData.InsertionDetourData;
import org.matsim.contrib.drt.passenger.AcceptedDrtRequest;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.schedule.DefaultDrtStopTask;
import org.matsim.contrib.drt.schedule.DrtStopTask;
import org.matsim.contrib.drt.stops.StopTimeCalculator;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.load.IntegersLoadType;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.path.OneToManyPathSearch.PathData;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.util.LeastCostPathCalculator;

import com.google.common.collect.ImmutableList;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec 2026-11-17 section 4.13 SU-01: under {@code chiGateForm=marginal} the χ-gate takes the added
 * time of the WHOLE insertion and subtracts the ACTUAL change of the stop durations - computed with
 * the same stop-time calculator as the simulation, from the stops' contents before and after - not
 * the parcel's nominal dwell. Every case is built through MATSim's own
 * {@link InsertionDetourTimeCalculator} on a {@link VehicleEntry}, not through a hand-set
 * {@link DetourTimeInfo}: a hand-set info cannot show which branch MATSim takes (docked, running,
 * new stop, "dropoff directly after pickup").
 */
@DisplayName("chi-gate marginal form: actual dwell change (SU-01)")
class ChiGateMarginalDwellTest {

    private static final DvrpLoadType LOAD_TYPE = new IntegersLoadType("passengers", "parcels");
    private static final double CHI = 600.0;
    private static final double KEPT = 7.0;

    private static final Network NET = network();
    private static final Link DEPOT = link("depot");
    private static final Link DOOR = link("door");
    private static final Link X = link("x");
    private static final Link Y = link("y");

    private static final Map<String, Integer> SEGMENTS = Map.of("parcel_new1", 1, "parcel_old1", 1,
            "parcel_old12", 12);

    private static Network network() {
        Network n = NetworkUtils.createNetwork();
        Node[] nodes = new Node[5];
        for (int i = 0; i < nodes.length; i++) {
            nodes[i] = n.getFactory().createNode(Id.createNodeId("n" + i), new Coord(i * 1000, 0));
            n.addNode(nodes[i]);
        }
        String[] ids = {"depot", "door", "x", "y"};
        for (int i = 0; i < ids.length; i++) {
            n.addLink(n.getFactory().createLink(Id.createLinkId(ids[i]), nodes[i], nodes[i + 1]));
        }
        return n;
    }

    private static Link link(String id) {
        return NET.getLinks().get(Id.createLinkId(id));
    }

    private static StopTimeCalculator stopTimes(DepotLoading loading) {
        return stopTimes(PaxStopTimes.HARMANN, loading);
    }

    /** The production 1c chain; legacy = MinimumStopDurationAdapter around it (every stop floored). */
    private static StopTimeCalculator stopTimes(PaxStopTimes pax, DepotLoading loading) {
        Map<Id<Person>, Integer> loads = new HashMap<>();
        Map<Id<Person>, Double> dwells = new HashMap<>();
        SEGMENTS.forEach((id, n) -> {
            loads.put(Id.createPersonId(id), n);
            dwells.put(Id.createPersonId(id), SharedUse.segmentDwellSeconds(n));
        });
        DrtConfigGroup drtCfg = new DrtConfigGroup();
        drtCfg.setStopDuration(pax == PaxStopTimes.HARMANN ? PaxStopTimes.BOARDING_S : 60.0);
        SharedUseModule module = new SharedUseModule(drtCfg, CHI, pax, ChiGateForm.MARGINAL, loading);
        return module.stopTimeCalculator(module.stopDurationProvider(loads, dwells));
    }

    private static DrtRequest parcel(String personId) {
        return DrtRequest.newBuilder().id(Id.create("r_" + personId, Request.class))
                .passengerIds(List.of(Id.createPersonId(personId))).mode("drt")
                .fromLink(DEPOT).toLink(DOOR)
                .load(DvrpLoadType.fromArray(LOAD_TYPE, 0, SEGMENTS.get(personId))).build();
    }

    private static DrtRequest pax(String personId, Link from, Link to) {
        return DrtRequest.newBuilder().id(Id.create("r_" + personId, Request.class))
                .passengerIds(List.of(Id.createPersonId(personId))).mode("drt")
                .fromLink(from).toLink(to).load(DvrpLoadType.fromArray(LOAD_TYPE, 1, 0)).build();
    }

    /** A planned depot stop from {@code begin} holding {@code segment} (as the scheduler builds it). */
    private static DrtStopTask depotStop(StopTimeCalculator calc, double begin, String segment) {
        DrtStopTask stop = new DefaultDrtStopTask(begin, calc.initEndTimeForPickup(null, begin, parcel(segment)), DEPOT);
        stop.addPickupRequest(AcceptedDrtRequest.createFromOriginalRequest(parcel(segment)));
        return stop;
    }

    /** A planned passenger drop-off stop on {@code link} from {@code begin}. */
    private static DrtStopTask paxStop(StopTimeCalculator calc, double begin, Link link) {
        DrtRequest r = pax("p_" + link.getId(), X, link);
        DrtStopTask stop = new DefaultDrtStopTask(begin, calc.initEndTimeForDropoff(null, begin, r), link);
        stop.addDropoffRequest(AcceptedDrtRequest.createFromOriginalRequest(r));
        return stop;
    }

    private static VehicleEntry entry(Waypoint.Start start, DrtStopTask... stops) {
        ImmutableList.Builder<Waypoint.Stop> b = ImmutableList.builder();
        for (DrtStopTask s : stops) {
            b.add(new Waypoint.Stop(s, LOAD_TYPE.getEmptyLoad(), LOAD_TYPE));
        }
        return new VehicleEntry(null, start, b.build(), null, Collections.nCopies(stops.length, 0.0), 0.0);
    }

    private static Waypoint.Start startAt(Link link, double time) {
        return new Waypoint.Start(null, link, time, LOAD_TYPE.getEmptyLoad());
    }

    private static PathData path(double tt) {
        return new PathData(new LeastCostPathCalculator.Path(null, Collections.emptyList(), tt, tt), 0.0);
    }

    /** One candidate, priced by MATSim's own detour calculator with the production stop-time chain. */
    private record Candidate(DrtRequest request, Insertion insertion, DetourTimeInfo info) {
    }

    private static Candidate candidate(StopTimeCalculator calc, DrtRequest request, VehicleEntry entry,
                                       int pickupIdx, int dropoffIdx, double toPickup, double fromPickup,
                                       double toDropoff, double fromDropoff) {
        Insertion insertion = new Insertion(request, entry, pickupIdx, dropoffIdx);
        InsertionDetourData data = new InsertionDetourData(path(toPickup), path(fromPickup), path(toDropoff),
                path(fromDropoff));
        return new Candidate(request, insertion,
                new InsertionDetourTimeCalculator(calc, null).calculateDetourTimeInfo(insertion, data, request));
    }

    private static ChiGateInsertionCostCalculator gate(ChiGateForm form, StopTimeCalculator calc, ChiGateStats stats) {
        return new ChiGateInsertionCostCalculator((req, ins, detour) -> KEPT, CHI, LOAD_TYPE,
                SharedUse.PARCEL_STOP_FLOOR_S, stats, form, calc);
    }

    private static double decide(ChiGateForm form, StopTimeCalculator calc, Candidate c) {
        return gate(form, calc, ChiGateStats.NO_OP).calculate(c.request(), c.insertion(), c.info());
    }

    private static double marginal(StopTimeCalculator calc, Candidate c) {
        return gate(ChiGateForm.MARGINAL, calc, ChiGateStats.NO_OP).marginalSeconds(c.request(), c.insertion(), c.info());
    }

    /**
     * Start elsewhere, a planned depot stop 100 .. end holding {@code existing}, then a passenger stop at Y;
     * the new parcel docks at the depot stop (pickup index 1) and is delivered after Y (dropoff index 2,
     * a new stop at the end of the route) {@code driveToDoor} seconds away.
     */
    private static Candidate dockAtDepot(StopTimeCalculator calc, String existing, double driveToDoor) {
        DrtStopTask depot = depotStop(calc, 100.0, existing);
        DrtStopTask y = paxStop(calc, 1000.0, Y);
        VehicleEntry e = entry(startAt(X, 0.0), depot, y);
        return candidate(calc, parcel("parcel_new1"), e, 1, 2, 0.0, 0.0, driveToDoor, 0.0);
    }

    // ---- the two examples of the spec (chi = 600, both must be blocked) -------------------

    @Test
    @DisplayName("parallel: 650 s drive detour, docking at a 360 s depot stop without dwell growth -> blocked")
    void parallelDockingWithoutDwellGrowthIsBlocked() {
        StopTimeCalculator calc = stopTimes(DepotLoading.PARALLEL);
        Candidate c = dockAtDepot(calc, "parcel_old12", 650.0);
        assertThat(c.info().pickupDetourInfo.pickupTimeLoss).as("precondition: docking adds 0 s").isEqualTo(0.0);
        assertThat(marginal(calc, c)).isEqualTo(650.0);
        assertThat(decide(ChiGateForm.MARGINAL, calc, c)).isEqualTo(InsertionCostCalculator.INFEASIBLE_SOLUTION_COST);
    }

    @Test
    @DisplayName("additive: 620 s drive detour + 30 s dwell growth = 650 s added; actual deduction leaves 620 -> blocked")
    void additiveDockingSubtractsTheActualGrowth() {
        StopTimeCalculator calc = stopTimes(DepotLoading.ADDITIVE);
        Candidate c = dockAtDepot(calc, "parcel_old1", 620.0);
        assertThat(c.info().pickupDetourInfo.pickupTimeLoss).as("precondition: the second segment adds 30 s")
                .isEqualTo(30.0);
        // added time without the new door stop's own 120 s: 620 + 30 = 650; minus the actual 30 s = 620.
        // A nominal 60 s deduction would read 590 and let it through at chi = 600.
        assertThat(marginal(calc, c)).isEqualTo(620.0);
        assertThat(decide(ChiGateForm.MARGINAL, calc, c)).isEqualTo(InsertionCostCalculator.INFEASIBLE_SOLUTION_COST);
    }

    // ---- "dropoff directly after pickup" --------------------------------------------------

    /**
     * Start at X, one planned passenger stop at Y 1200 s away. The parcel is picked up at the depot
     * (new stop, 300 s away), delivered right after (300 s on) and the vehicle reaches Y 660 s later:
     * 300 + 300 + 660 - 1200 = 60 s of true drive detour. MATSim books the whole replaced drive on the
     * pickup leg (300 + 60 + 300 - 1200 = -540) and the drive to Y on the dropoff leg (120 + 660).
     */
    private static Candidate directDropoff(StopTimeCalculator calc) {
        VehicleEntry e = entry(startAt(X, 0.0), paxStop(calc, 1200.0, Y));
        return candidate(calc, parcel("parcel_new1"), e, 0, 0, 300.0, 300.0, 0.0, 660.0);
    }

    @Test
    @DisplayName("dropoff directly after pickup: true detour 60 s is kept at chi = 600 (legs form reads 660 s)")
    void directDropoffReadsTheTrueDetour() {
        StopTimeCalculator calc = stopTimes(DepotLoading.ADDITIVE);
        Candidate c = directDropoff(calc);
        assertThat(c.info().pickupDetourInfo.pickupTimeLoss).as("precondition: MATSim's branch").isEqualTo(-540.0);
        assertThat(marginal(calc, c)).isEqualTo(60.0);
        assertThat(decide(ChiGateForm.MARGINAL, calc, c)).isEqualTo(KEPT);
        // today (legs): max(0, -540 - 60) + max(0, 780 - 120) = 660 -> blocked
        assertThat(gate(ChiGateForm.LEGS, calc, ChiGateStats.NO_OP).detourOnlySeconds(c.info(), 1)).isEqualTo(660.0);
        assertThat(decide(ChiGateForm.LEGS, calc, c)).isEqualTo(InsertionCostCalculator.INFEASIBLE_SOLUTION_COST);
    }

    // ---- one case each: docked, running and new stop -------------------------------------

    @Test
    @DisplayName("docked (planned) stop: the pickup leg contributes exactly its drive, i.e. 0")
    void dockedStop() {
        StopTimeCalculator calc = stopTimes(DepotLoading.ADDITIVE);
        Candidate c = dockAtDepot(calc, "parcel_old1", 250.0);
        assertThat(marginal(calc, c)).as("only the 250 s drive to the door").isEqualTo(250.0);
    }

    @Test
    @DisplayName("running stop: docking at the ongoing depot stop (MATSim case 3, insertion at createTime)")
    void runningStop() {
        StopTimeCalculator calc = stopTimes(DepotLoading.ADDITIVE);
        // vehicle is loading one segment at the depot 0 .. 60 (floor); now = 30
        DrtStopTask ongoing = depotStop(calc, 0.0, "parcel_old1");
        Waypoint.Start start = new Waypoint.Start(ongoing, DEPOT, ongoing.getEndTime(), LOAD_TYPE.getEmptyLoad());
        ImmutableList<Waypoint.Stop> stops = ImmutableList.of(
                new Waypoint.Stop(paxStop(calc, 500.0, Y), LOAD_TYPE.getEmptyLoad(), LOAD_TYPE));
        VehicleEntry e = new VehicleEntry(null, start, stops, null, List.of(0.0), 30.0);
        Candidate c = candidate(calc, parcel("parcel_new1"), e, 0, 1, 0.0, 440.0, 400.0, 0.0);
        assertThat(c.info().pickupDetourInfo.departureTime).as("loads from max(60, 30) for 30 s").isEqualTo(90.0);
        assertThat(marginal(calc, c)).as("30 s growth and 120 s door dwell netted, 400 s drive left")
                .isEqualTo(400.0);
        assertThat(ongoing.getEndTime()).as("evaluation leaves the running stop alone").isEqualTo(60.0);
    }

    @Test
    @DisplayName("new stops: both own durations netted, the drive detour 200 + 500 - 800 + 300 = 200 s left")
    void newStops() {
        StopTimeCalculator calc = stopTimes(DepotLoading.ADDITIVE);
        VehicleEntry e = entry(startAt(X, 0.0), paxStop(calc, 800.0, Y));
        Candidate c = candidate(calc, parcel("parcel_new1"), e, 0, 1, 200.0, 500.0, 300.0, 0.0);
        assertThat(marginal(calc, c)).isEqualTo(200.0);
        // legs: max(0, (200+60+500-800) - 60) + max(0, 300+120 - 120) = 0 + 300
        assertThat(gate(ChiGateForm.LEGS, calc, ChiGateStats.NO_OP).detourOnlySeconds(c.info(), 1)).isEqualTo(300.0);
    }

    @Test
    @DisplayName("docked dropoff: the delivery joins a planned stop on the door link - that leg contributes 0 s")
    void dockedDropoff() {
        StopTimeCalculator calc = stopTimes(DepotLoading.ADDITIVE);
        // start X, one planned passenger drop-off stop ON the door link 1000 .. 1018; the parcel is picked
        // up at a new depot stop (200 s away, 900 s on to the door) and delivered into that stop
        VehicleEntry e = entry(startAt(X, 0.0), paxStop(calc, 1000.0, DOOR));
        Candidate c = candidate(calc, parcel("parcel_new1"), e, 0, 1, 200.0, 900.0, 0.0, 0.0);
        assertThat(c.info().pickupDetourInfo.pickupTimeLoss).as("200 + 60 + 900 - 1000").isEqualTo(160.0);
        assertThat(c.info().dropoffDetourInfo.dropoffTimeLoss)
                .as("MATSim's same-link branch: shifted stop 1160 .. 1280 (door dwell 120 s) against 18 s before")
                .isEqualTo(102.0);
        assertThat(marginal(calc, c)).as("only the drive 200 + 900 - 1000").isEqualTo(100.0);
    }

    @Test
    @DisplayName("legacy x additive (every stop floored by MinimumStopDurationAdapter): new-stop dwell is init(t) - t too")
    void legacyAdditiveChain() {
        StopTimeCalculator calc = stopTimes(PaxStopTimes.LEGACY, DepotLoading.ADDITIVE);
        assertThat(calc).isInstanceOf(org.matsim.contrib.drt.stops.MinimumStopDurationAdapter.class);
        Candidate direct = directDropoff(calc);
        assertThat(direct.info().pickupDetourInfo.pickupTimeLoss).isEqualTo(-540.0);
        assertThat(marginal(calc, direct)).as("dropoff directly after pickup, true 60 s").isEqualTo(60.0);
        Candidate fresh = candidate(calc, parcel("parcel_new1"),
                entry(startAt(X, 0.0), paxStop(calc, 800.0, Y)), 0, 1, 200.0, 500.0, 300.0, 0.0);
        assertThat(marginal(calc, fresh)).as("new stops, 200 + 500 - 800 + 300").isEqualTo(200.0);
    }

    @Test
    @DisplayName("passenger-first depot stop (additive): the segment loads from the stop begin and marginal stays the drive")
    void passengerFirstDocking() {
        StopTimeCalculator calc = stopTimes(DepotLoading.ADDITIVE);
        DrtRequest boarding = pax("p_board", DEPOT, Y);
        DrtStopTask paxPickup = new DefaultDrtStopTask(100.0, calc.initEndTimeForPickup(null, 100.0, boarding), DEPOT);
        paxPickup.addPickupRequest(AcceptedDrtRequest.createFromOriginalRequest(boarding));   // 100 .. 128
        VehicleEntry e = entry(startAt(X, 0.0), paxPickup, paxStop(calc, 1000.0, Y));
        Candidate c = candidate(calc, parcel("parcel_old12"), e, 1, 2, 0.0, 0.0, 250.0, 0.0);
        assertThat(c.info().pickupDetourInfo.pickupTimeLoss).as("loads 100 .. 460, parallel to the 28 s boarding")
                .isEqualTo(332.0);
        assertThat(marginal(calc, c)).isEqualTo(250.0);
    }

    // ---- instrumentation -----------------------------------------------------------------

    @Test
    @DisplayName("chi_form_divergence_over_60s counts exact-stage evaluations where legs and marginal differ by > 60 s")
    void formDivergenceCounter() {
        StopTimeCalculator calc = stopTimes(DepotLoading.ADDITIVE);
        ChiGateStats stats = ChiGateStats.withFormDivergence();
        ChiGateInsertionCostCalculator g = gate(ChiGateForm.MARGINAL, calc, stats);
        Candidate direct = directDropoff(calc);                       // 660 vs 60  -> counted
        Candidate docked = dockAtDepot(calc, "parcel_old1", 250.0);   // 250 vs 250 -> not counted
        Candidate fresh = candidate(calc, parcel("parcel_new1"),
                entry(startAt(X, 0.0), paxStop(calc, 800.0, Y)), 0, 1, 200.0, 500.0, 300.0, 0.0); // 300 vs 200
        g.calculate(direct.request(), direct.insertion(), direct.info());
        g.calculate(docked.request(), docked.insertion(), docked.info());
        g.calculate(fresh.request(), fresh.insertion(), fresh.info());
        assertThat(stats.formDivergenceOver60s()).isEqualTo(2L);
        assertThat(stats.recordedEvaluations()).isEqualTo(3L);
        assertThat(stats.detourBySegment().get(Id.createPersonId("parcel_new1")).minDetourSeconds())
                .as("the recorded detour is the marginal value").isEqualTo(60.0);

        // the pre-filter records the blocked-segment fact only, never the divergence (SU-02)
        ChiGateInsertionCostCalculator pre = gate(ChiGateForm.MARGINAL, calc, stats.prefilterRecorder());
        pre.calculate(direct.request(), direct.insertion(), direct.info());
        assertThat(stats.formDivergenceOver60s()).isEqualTo(2L);
        assertThat(stats.recordedEvaluations()).isEqualTo(3L);

        stats.reset();
        assertThat(stats.formDivergenceOver60s()).isZero();
        assertThat(stats.tracksFormDivergence()).isTrue();
        assertThat(new ChiGateStats().tracksFormDivergence()).as("legs: the column is not written").isFalse();
    }

    @Test
    @DisplayName("passengers are never gated under marginal either")
    void passengersPassUntouched() {
        StopTimeCalculator calc = stopTimes(DepotLoading.ADDITIVE);
        VehicleEntry e = entry(startAt(X, 0.0), paxStop(calc, 800.0, Y));
        DrtRequest p = pax("p9", DEPOT, DOOR);
        Candidate c = candidate(calc, p, e, 0, 1, 5000.0, 5000.0, 5000.0, 0.0);
        assertThat(decide(ChiGateForm.MARGINAL, calc, c)).isEqualTo(KEPT);
    }
}
