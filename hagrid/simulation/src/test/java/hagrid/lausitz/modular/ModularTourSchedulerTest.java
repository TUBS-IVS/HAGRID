package hagrid.lausitz.modular;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.drt.schedule.DrtDriveTask;
import org.matsim.contrib.drt.schedule.DrtStayTask;
import org.matsim.contrib.drt.schedule.DrtTaskFactory;
import org.matsim.contrib.drt.schedule.DrtTaskFactoryImpl;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleImpl;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.contrib.dvrp.path.VrpPaths;
import org.matsim.contrib.dvrp.router.TimeAsTravelDisutility;
import org.matsim.contrib.dvrp.schedule.Task;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.trafficmonitoring.FreeSpeedTravelTime;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

@DisplayName("ModularTourScheduler")
class ModularTourSchedulerTest {

    /**
     * 4-node line network, all links drt-routable: n1 --start--> n2 --depot--> n3 --stop1--> n4
     * --stop2--> n3, plus a "depotRev" (n3 -> n2) link closing the loop back so the return leg
     * from stop2 to the depot has a real (non-trivial, 2-link) path to route. Every link length
     * is distinct so the excursionKmSplit test's expected metres cannot pass by an accidental
     * symmetry if deadhead/service were exchanged. Hand-computed distances (per
     * VrpPaths.calcDistance's "includes the to-link, not the from-link" convention, confirmed to
     * exist verbatim in dvrp 2025.0 - see report):
     * approach (start -> depot, adjacent at n2)   = length(depot)              = 800
     * return   (stop2 -> depot, via depotRev)     = length(depotRev)+length(depot) = 900+800=1700
     * deadhead total                                                          = 2500
     * stop1 leg (depot -> stop1, adjacent at n3)  = length(stop1)              = 600
     * stop2 leg (stop1 -> stop2, adjacent at n4)  = length(stop2)              = 700
     * service total                                                           = 1300
     */
    private Network network;
    private Id<Link> depotLink;
    private Id<Link> stopLink1;
    private Id<Link> stopLink2;
    private DvrpVehicle vehicle;
    private ModularTourScheduler scheduler;
    private DvrpLoadType loadType;

    @BeforeEach
    void setUp() {
        network = buildNetwork();
        depotLink = Id.createLinkId("depot");
        stopLink1 = Id.createLinkId("stop1");
        stopLink2 = Id.createLinkId("stop2");
        loadType = new IntegerLoadType("passengers");
        DrtTaskFactory taskFactory = new DrtTaskFactoryImpl();
        TravelTime travelTime = new FreeSpeedTravelTime();
        TravelDisutility travelDisutility = new TimeAsTravelDisutility(travelTime);
        scheduler = new ModularTourScheduler(network, travelTime, travelDisutility, taskFactory, loadType);
        vehicle = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")));
    }

    @Test
    @DisplayName("splices the full excursion chain and keeps the spike §2 invariants")
    void splicesFullChain() {
        ModularFreightTour tour = tour(depotLink, /*latestEnd*/ 21 * 3600.0,
                stop(stopLink1, 240.0, 2), stop(stopLink2, 360.0, 3));

        Optional<ModularTourScheduler.ScheduledExcursion> result =
                scheduler.schedule(vehicle, tour, /*now*/ 8 * 3600.0);

        assertThat(result).isPresent();
        List<? extends Task> tasks = vehicle.getSchedule().getTasks();
        // review Minor 11: pin the task COUNT too, so an extra spliced task between the asserted
        // indices would not silently pass. 10 tasks: [0] truncated stay, [1] approach drive,
        // [2] swap-out, [3] drive, [4] stop1, [5] drive, [6] stop2, [7] drive, [8] swap-back,
        // [9] trailing stay.
        assertThat(tasks).hasSize(10);
        // [0] initial STAY truncated to now (invariant: currently-executing trailing STAY is
        //     truncated, not removed)
        assertThat(tasks.get(0).getEndTime()).isEqualTo(8 * 3600.0);
        // chain: drive - swapOut - drive - stop1 - drive - stop2 - drive - swapBack - STAY
        assertThat(tasks.get(1).getTaskType()).isEqualTo(Modular.FREIGHT_DRIVE_TASK_TYPE);
        assertThat(tasks.get(2)).isInstanceOf(ModularCapacityChangeTask.class);
        assertThat(((ModularCapacityChangeTask) tasks.get(2)).isSwapBack()).isFalse();
        assertThat(((ModularCapacityChangeTask) tasks.get(2)).getChangedCapacity())
                .isEqualTo(loadType.getEmptyLoad());              // 0 seats during cargo phase
        assertThat(tasks.get(3).getTaskType()).isEqualTo(Modular.FREIGHT_DRIVE_TASK_TYPE);
        assertThat(tasks.get(4)).isInstanceOf(ModularFreightStopTask.class);
        assertThat(((ModularFreightStopTask) tasks.get(4)).getParcels()).isEqualTo(2);
        // review Minor 11: both stops' stopIndex, not just stop1's parcel count.
        assertThat(((ModularFreightStopTask) tasks.get(4)).getStopIndex()).isEqualTo(0);
        assertThat(tasks.get(6)).isInstanceOf(ModularFreightStopTask.class);
        assertThat(((ModularFreightStopTask) tasks.get(6)).getParcels()).isEqualTo(3);
        assertThat(((ModularFreightStopTask) tasks.get(6)).getStopIndex()).isEqualTo(1);
        assertThat(tasks.get(7).getTaskType()).isEqualTo(Modular.FREIGHT_DRIVE_TASK_TYPE);
        ModularCapacityChangeTask swapBack = (ModularCapacityChangeTask) tasks.get(8);
        assertThat(swapBack.isSwapBack()).isTrue();
        assertThat(swapBack.getChangedCapacity()).isEqualTo(vehicle.getCapacity()); // 10 seats restored
        // invariant: schedule ends with STAY reaching serviceEndTime
        Task last = tasks.get(tasks.size() - 1);
        assertThat(last).isInstanceOf(DrtStayTask.class);
        assertThat(last.getEndTime()).isEqualTo(vehicle.getServiceEndTime());
        // swap durations
        assertThat(tasks.get(2).getEndTime() - tasks.get(2).getBeginTime())
                .isEqualTo(Modular.RETOOLING_S);
        // stop dwell = jsprit service duration
        assertThat(tasks.get(4).getEndTime() - tasks.get(4).getBeginTime()).isEqualTo(240.0);
        // commitment predicate flips
        assertThat(Modular.hasUnperformedFreightTask(vehicle.getSchedule())).isTrue();
    }

    @Test
    @DisplayName("REJECTS (returns empty, schedule untouched) when completion would overrun the envelope")
    void rejectsOverrun() {
        // latestEnd barely after now -> even immediate dispatch cannot finish
        ModularFreightTour tour = tour(depotLink, /*latestEnd*/ 8 * 3600.0 + 60.0,
                stop(stopLink1, 240.0, 2));
        int before = vehicle.getSchedule().getTaskCount();

        assertThat(scheduler.schedule(vehicle, tour, 8 * 3600.0)).isEmpty();
        // NOT the native silent-drop: the schedule must be COMPLETELY unmodified
        assertThat(vehicle.getSchedule().getTaskCount()).isEqualTo(before);
        assertThat(vehicle.getSchedule().getTasks().get(0).getEndTime())
                .isEqualTo(vehicle.getServiceEndTime());
        assertThat(Modular.hasUnperformedFreightTask(vehicle.getSchedule())).isFalse();
    }

    @Test
    @DisplayName("vehicle already at the depot link: no zero-length approach drive is inserted")
    void vehicleAlreadyAtDepot() {
        // Same network/Network instance, so the vehicle's start link IS (by reference, not just
        // by id) the same object the scheduler resolves tour.depotLink() to - the realistic
        // "today" case the brief's defect note describes. A genuinely cross-Network-instance
        // fixture is not constructible here: MATSim's own ScheduleImpl.addTask enforces link
        // continuity via REFERENCE equality, so mutating the schedule with a foreign-but-same-id
        // link would make the framework itself throw, not the code under test - seeing this
        // through Optional/task-shape assertions is the mechanism available at this layer.
        Link atDepot = network.getLinks().get(depotLink);
        DvrpVehicle atDepotVehicle = fixtureVehicle(atDepot, "drt_2");

        ModularFreightTour tour = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        Optional<ModularTourScheduler.ScheduledExcursion> result =
                scheduler.schedule(atDepotVehicle, tour, 8 * 3600.0);

        assertThat(result).isPresent();
        List<? extends Task> tasks = atDepotVehicle.getSchedule().getTasks();
        // truncated stay, then DIRECTLY the swap-out - no FREIGHT_DRIVE approach leg in between.
        assertThat(tasks).hasSize(7);
        assertThat(tasks.get(0).getEndTime()).isEqualTo(8 * 3600.0);
        assertThat(tasks.get(1)).isInstanceOf(ModularCapacityChangeTask.class);
        assertThat(((ModularCapacityChangeTask) tasks.get(1)).isSwapBack()).isFalse();
        assertThat(tasks.get(1).getBeginTime()).isEqualTo(8 * 3600.0);
        // still holds: trailing invariants
        Task last = tasks.get(tasks.size() - 1);
        assertThat(last).isInstanceOf(DrtStayTask.class);
        assertThat(last.getEndTime()).isEqualTo(atDepotVehicle.getServiceEndTime());
    }

    @Test
    @DisplayName("returned excursion carries the planned km split (deadhead vs service)")
    void excursionKmSplit() {
        ModularFreightTour tour = tour(depotLink, 21 * 3600.0,
                stop(stopLink1, 240.0, 2), stop(stopLink2, 360.0, 3));

        Optional<ModularTourScheduler.ScheduledExcursion> result =
                scheduler.schedule(vehicle, tour, 8 * 3600.0);

        assertThat(result).isPresent();
        ModularTourScheduler.ScheduledExcursion excursion = result.get();
        // hand-computed from the fixture's link lengths (see class javadoc): swapping the two
        // accumulators would turn 2500.0<->1300.0, so this is NOT a >0 sanity check.
        assertThat(excursion.deadheadMeters()).isEqualTo(2500.0);
        assertThat(excursion.serviceMeters()).isEqualTo(1300.0);

        List<? extends Task> tasks = vehicle.getSchedule().getTasks();
        Task swapBack = tasks.get(tasks.size() - 2); // one before the trailing stay
        assertThat(swapBack).isInstanceOf(ModularCapacityChangeTask.class);
        assertThat(((ModularCapacityChangeTask) swapBack).isSwapBack()).isTrue();
        assertThat(excursion.plannedCompletion()).isEqualTo(swapBack.getEndTime());
    }

    @Test
    @DisplayName("envelope boundary: latestEnd == completion is ACCEPTED, latestEnd == completion - 1 "
            + "is REJECTED (review finding 3, the > vs >= boundary)")
    void envelopeBoundary() {
        // Discover the exact completion time this fixture produces for a fixed tour shape by
        // scheduling once on a scratch vehicle with a generous envelope, then re-derive the exact
        // boundary against that MEASURED value rather than a hand-guessed number.
        DvrpVehicle probe = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_probe");
        ModularFreightTour probeTour = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        double completion = scheduler.schedule(probe, probeTour, 8 * 3600.0).orElseThrow().plannedCompletion();

        DvrpVehicle justUnder = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_under");
        ModularFreightTour justUnderTour = tour(depotLink, completion - 1.0, stop(stopLink1, 240.0, 2));
        assertThat(scheduler.schedule(justUnder, justUnderTour, 8 * 3600.0)).isEmpty();

        DvrpVehicle exact = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_exact");
        ModularFreightTour exactTour = tour(depotLink, completion, stop(stopLink1, 240.0, 2));
        assertThat(scheduler.schedule(exact, exactTour, 8 * 3600.0)).isPresent();
    }

    @Test
    @DisplayName("envelope: vehicle.getServiceEndTime() can be the binding term of Math.min, not only "
            + "tour.latestEnd() (review finding 3)")
    void envelopeBindingOnVehicleServiceEndTime() {
        DvrpVehicle probe = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_probe2");
        ModularFreightTour probeTour = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        double completion = scheduler.schedule(probe, probeTour, 8 * 3600.0).orElseThrow().plannedCompletion();

        // latestEnd is generous; the vehicle's OWN serviceEndTime is the tighter, binding term.
        DvrpVehicle tight = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_tight",
                completion - 1.0);
        ModularFreightTour tourWithGenerousLatestEnd = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        assertThat(scheduler.schedule(tight, tourWithGenerousLatestEnd, 8 * 3600.0)).isEmpty();
    }

    @Test
    @DisplayName("precondition: schedule must end with STAY, or IllegalStateException (review finding 4)")
    void rejectsScheduleNotEndingInStay() {
        Link startLink = network.getLinks().get(Id.createLinkId("start"));
        DvrpVehicle badVehicle = new DvrpVehicleImpl(ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create("drt_bad", DvrpVehicle.class))
                .startLinkId(startLink.getId())
                .capacity(10)
                .serviceBeginTime(0.0)
                .serviceEndTime(86400.0)
                .build(), startLink);
        badVehicle.getSchedule().addTask(new DrtStayTask(0.0, 100.0, startLink));
        // ends with a plain DriveTask, not a StayTask - a zero-length same-link "drive" is enough
        // to trigger the check, no router needed.
        badVehicle.getSchedule().addTask(new DrtDriveTask(
                VrpPaths.createZeroLengthPath(startLink, 100.0, false), DrtDriveTask.TYPE));

        ModularFreightTour tour = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        assertThatThrownBy(() -> scheduler.schedule(badVehicle, tour, 8 * 3600.0))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DRT schedule must end with STAY");
    }

    @Test
    @DisplayName("precondition: non-idle (not-STARTED) vehicle throws the intended diagnostic instead "
            + "of crashing on schedule.getCurrentTask() itself (review finding 4)")
    void rejectsUnstartedSchedule() {
        Link startLink = network.getLinks().get(Id.createLinkId("start"));
        DvrpVehicle notStarted = new DvrpVehicleImpl(ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create("drt_unstarted", DvrpVehicle.class))
                .startLinkId(startLink.getId())
                .capacity(10)
                .serviceBeginTime(0.0)
                .serviceEndTime(86400.0)
                .build(), startLink);
        notStarted.getSchedule().addTask(new DrtStayTask(0.0, 86400.0, startLink));
        // deliberately never call nextTask() -> schedule.getStatus() stays PLANNED. Before the
        // fix, schedule.getCurrentTask() was called unconditionally here and itself threw a bare,
        // message-less IllegalStateException (ScheduleImpl.failIfNotStarted()) - this is exactly
        // that branch.

        ModularFreightTour tour = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        assertThatThrownBy(() -> scheduler.schedule(notStarted, tour, 8 * 3600.0))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Modular dispatch expects an idle vehicle")
                .hasMessageContaining("status=PLANNED");
    }

    @Test
    @DisplayName("unresolved depot link throws explicitly, naming the link and the tour "
            + "(review finding 5: a Task 10 wiring bug, not Optional.empty())")
    void rejectsUnresolvableDepotLink() {
        ModularFreightTour tour = tour(Id.createLinkId("no_such_depot"), 21 * 3600.0,
                stop(stopLink1, 240.0, 2));
        assertThatThrownBy(() -> scheduler.schedule(vehicle, tour, 8 * 3600.0))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no_such_depot")
                .hasMessageContaining("dhl_t0");
    }

    @Test
    @DisplayName("unresolved stop link throws explicitly, naming the link and the tour "
            + "(review finding 5)")
    void rejectsUnresolvableStopLink() {
        ModularFreightTour tour = tour(depotLink, 21 * 3600.0,
                stop(Id.createLinkId("no_such_stop"), 240.0, 2));
        assertThatThrownBy(() -> scheduler.schedule(vehicle, tour, 8 * 3600.0))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no_such_stop")
                .hasMessageContaining("dhl_t0");
    }

    @Test
    @DisplayName("sameLink: id equality, not reference equality (review Minor 9, the seam for finding 1)")
    void sameLinkIsIdBasedNotReferenceBased() {
        // Two DIFFERENT Link objects, from two SEPARATE Network instances, sharing the same id -
        // exactly the "from and depot being different Link objects with the same id" scenario
        // review finding 1 is about. A live Schedule can't force this apart (ScheduleImpl.addTask
        // itself enforces REFERENCE equality on link continuity, so feeding it a foreign-but-
        // same-id link throws for an unrelated reason before this decision ever gets exercised
        // twice) - this is the one granularity where `==` and id-equality CAN be forced to
        // disagree and observed directly.
        Network otherNetwork = NetworkUtils.createNetwork();
        NetworkFactory f = otherNetwork.getFactory();
        Node x = f.createNode(Id.createNodeId("x"), new Coord(0, 0));
        Node y = f.createNode(Id.createNodeId("y"), new Coord(100, 0));
        otherNetwork.addNode(x);
        otherNetwork.addNode(y);
        Link foreignDepot = f.createLink(depotLink, x, y); // SAME id ("depot") as the main network's
        otherNetwork.addLink(foreignDepot);

        Link realDepot = network.getLinks().get(depotLink);
        assertThat(foreignDepot).isNotSameAs(realDepot);   // a `!=` check would say "different"
        assertThat(ModularTourScheduler.sameLink(foreignDepot, realDepot)).isTrue(); // id-based: same

        Link stop1 = network.getLinks().get(stopLink1);
        assertThat(ModularTourScheduler.sameLink(realDepot, stop1)).isFalse(); // genuinely different ids
    }

    // --- minimumChainDurationS: the no-routing short-circuit for re-offered tours -------------

    /**
     * A {@link TravelTime} that counts lookups, so a test can assert that the production chain
     * routing did NOT happen. Only the INJECTED travel time is wrapped - the free-flow twin
     * {@link ModularTourScheduler#minimumChainDurationS} builds for itself is internal and
     * deliberately not counted, which is exactly the distinction under test ("the bound was
     * computed, the chain was not routed").
     */
    private static final class CountingTravelTime implements TravelTime {
        private final TravelTime delegate = new FreeSpeedTravelTime();
        private int lookups;

        @Override
        public double getLinkTravelTime(Link link, double time, org.matsim.api.core.v01.population.Person person,
                                        org.matsim.vehicles.Vehicle vehicle) {
            lookups++;
            return delegate.getLinkTravelTime(link, time, person, vehicle);
        }
    }

    private ModularTourScheduler schedulerWith(CountingTravelTime counting) {
        return new ModularTourScheduler(network, counting, new TimeAsTravelDisutility(counting),
                new DrtTaskFactoryImpl(), loadType);
    }

    @Test
    @DisplayName("bound is a LOWER bound: strictly below the routed completion of a feasible tour")
    void boundStaysBelowTheRoutedDuration() {
        ModularFreightTour tour = tour(depotLink, 21 * 3600.0,
                stop(stopLink1, 240.0, 2), stop(stopLink2, 360.0, 3));

        double routed = scheduler.schedule(vehicle, tour, 8 * 3600.0).orElseThrow().routedDurationS();

        // This fixture's travel time IS free-flow, so the bound differs from the routed duration
        // by exactly the one term it drops - the approach leg. That makes this the tightest case
        // available here, i.e. the one where an off-by-a-term bound would show up.
        assertThat(scheduler.minimumChainDurationS(tour)).isLessThan(routed);
    }

    @Test
    @DisplayName("bound never vetoes a tour the routing accepts, not even at the envelope boundary")
    void boundDoesNotVetoAtTheEnvelopeBoundary() {
        // Same construction as envelopeBoundary(): latestEnd == the exact routed completion must
        // still be ACCEPTED. Step 0 runs before the routing, so a bound that overshot by even one
        // second would turn this acceptance into a rejection - which is why this case is repeated
        // here rather than left to that test alone.
        DvrpVehicle probe = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_b1");
        ModularFreightTour probeTour = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        double completion = scheduler.schedule(probe, probeTour, 8 * 3600.0)
                .orElseThrow().plannedCompletion();

        DvrpVehicle exact = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_b2");
        ModularFreightTour exactTour = tour(depotLink, completion, stop(stopLink1, 240.0, 2));

        assertThat(scheduler.schedule(exact, exactTour, 8 * 3600.0)).isPresent();
    }

    @Test
    @DisplayName("bound accounts for both capsule swaps and every stop's service duration")
    void boundContainsTheTimeIndependentTerms() {
        ModularFreightTour tour = tour(depotLink, 21 * 3600.0,
                stop(stopLink1, 240.0, 2), stop(stopLink2, 360.0, 3));

        // The two swaps and the dwell times are the part of the chain that no routing can shorten;
        // a bound built from travel alone would let a hopeless tour be re-routed for another
        // 2*420 + 600 seconds of simulated time before it finally expired.
        assertThat(scheduler.minimumChainDurationS(tour))
                .isGreaterThan(2 * Modular.RETOOLING_S + 240.0 + 360.0);
    }

    @Test
    @DisplayName("a re-offered hopeless tour is rejected WITHOUT routing the chain again")
    void reOfferedHopelessTourIsNotReRouted() {
        CountingTravelTime counting = new CountingTravelTime();
        ModularTourScheduler counted = schedulerWith(counting);
        // latestEnd sits inside the bound (two swaps alone are 840 s), so no departure can ever fit.
        ModularFreightTour hopeless = tour(depotLink, 8 * 3600.0 + 300.0,
                stop(stopLink1, 240.0, 2), stop(stopLink2, 360.0, 3));

        DvrpVehicle first = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_c1");
        assertThat(counted.schedule(first, hopeless, 8 * 3600.0)).isEmpty();
        counting.lookups = 0;

        // The dispatcher's re-offers: same tour, later simsteps, whichever vehicle is nearest.
        for (int step = 1; step <= 20; step++) {
            DvrpVehicle again = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")),
                    "drt_c1_" + step);
            assertThat(counted.schedule(again, hopeless, 8 * 3600.0 + step)).isEmpty();
            assertThat(again.getSchedule().getTaskCount()).isEqualTo(1);   // untouched
        }

        assertThat(counting.lookups)
                .as("20 re-offers must cost zero chain-routing travel-time lookups")
                .isZero();
    }

    @Test
    @DisplayName("the short-circuit reaches the SAME verdict as the full routing, tour by tour")
    void shortCircuitAgreesWithTheFullRouting() {
        // Differential check across the whole feasible/infeasible transition: for every latestEnd
        // in a window that straddles the fixture's routed completion, "bound says impossible" must
        // never disagree with "routing rejected it". A bound that was too aggressive anywhere in
        // this range would show up as a veto on an accepted latestEnd.
        DvrpVehicle probe = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_d0");
        ModularFreightTour probeTour = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        double completion = scheduler.schedule(probe, probeTour, 8 * 3600.0)
                .orElseThrow().plannedCompletion();

        for (int offset = -400; offset <= 400; offset += 20) {
            double latestEnd = completion + offset;
            DvrpVehicle v = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")),
                    "drt_d_" + offset);
            ModularFreightTour t = new ModularFreightTour("dhl_t_" + offset, "dhl", 0, depotLink,
                    8 * 3600.0, 0.0, latestEnd, List.of(stop(stopLink1, 240.0, 2)));

            boolean boundSaysImpossible = 8 * 3600.0 + scheduler.minimumChainDurationS(t) > latestEnd;
            boolean routingRejected = scheduler.schedule(v, t, 8 * 3600.0).isEmpty();

            if (boundSaysImpossible) {
                assertThat(routingRejected)
                        .as("bound vetoed latestEnd=%s but the routing would have accepted it",
                                latestEnd)
                        .isTrue();
            }
        }
    }

    @Test
    @DisplayName("bound is STABLE across queries and across departure times (the veto must not flicker)")
    void boundIsStableAcrossQueries() {
        ModularFreightTour tour = tour(depotLink, 21 * 3600.0,
                stop(stopLink1, 240.0, 2), stop(stopLink2, 360.0, 3));

        // Time-independence is the property the short-circuit rests on (see the method's javadoc,
        // point 3): the same tour must yield the same bound however often and whenever it is asked,
        // or a re-offer could be vetoed at one simstep and routed at the next.
        double first = scheduler.minimumChainDurationS(tour);
        assertThat(scheduler.minimumChainDurationS(tour)).isEqualTo(first);
        assertThat(new ModularTourScheduler(network, new FreeSpeedTravelTime(),
                new TimeAsTravelDisutility(new FreeSpeedTravelTime()), new DrtTaskFactoryImpl(),
                loadType).minimumChainDurationS(tour)).isEqualTo(first);
        // NOTE: that the repeat is served from the per-tour cache rather than recomputed is not
        // observable at this seam (the bound's router is internal by design). Its cost effect is
        // what reOfferedHopelessTourIsNotReRouted pins.
    }

    // --- B10: approach() / trySchedule() (modularDispatch=v2) ---

    @Test
    @DisplayName("trySchedule: accepted chain reports approach and core, which add up to routedDurationS")
    void tryScheduleSplitsApproachAndCore() {
        ModularFreightTour tour = tour(depotLink, 21 * 3600.0,
                stop(stopLink1, 240.0, 2), stop(stopLink2, 360.0, 3));
        double now = 8 * 3600.0;
        ModularTourScheduler.Approach a = scheduler.approach(vehicle, tour, now);
        ModularTourScheduler.Attempt r = scheduler.trySchedule(vehicle, tour, now, a);

        assertThat(r.accepted()).isTrue();
        assertThat(r.rejection()).isNull();
        assertThat(r.approachS().getAsDouble()).isEqualTo(a.approachS()).isPositive();
        assertThat(r.approachS().getAsDouble() + r.routedChainS().getAsDouble())
                .isCloseTo(r.excursion().routedDurationS(), within(1e-9));
        Task swapOut = vehicle.getSchedule().getTasks().get(2);
        assertThat(swapOut).isInstanceOf(ModularCapacityChangeTask.class);
        assertThat(swapOut.getBeginTime()).as("the core starts where the approach ends").isEqualTo(a.arrival());
        assertThat(r.routedChainS().getAsDouble())
                .isEqualTo(r.excursion().plannedCompletion() - swapOut.getBeginTime());
    }

    @Test
    @DisplayName("trySchedule: a ROUTED refusal carries the measured core and approach, schedule untouched")
    void tryScheduleRoutedRejectionCarriesMeasurements() {
        TravelTime slowTt = (link, time, person, veh) -> 2.0 * link.getLength() / link.getFreespeed();
        ModularTourScheduler slow = new ModularTourScheduler(network, slowTt,
                new TimeAsTravelDisutility(slowTt), new DrtTaskFactoryImpl(), loadType);
        double now = 8 * 3600.0;
        ModularFreightTour generous = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        DvrpVehicle twin = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_t");
        double core = slow.trySchedule(twin, generous, now, slow.approach(twin, generous, now))
                .routedChainS().getAsDouble();
        double bound = slow.minimumChainDurationS(generous);
        assertThat(core).as("fixture: congested core above the free-flow bound").isGreaterThan(bound + 10.0);

        ModularTourScheduler.Approach a = slow.approach(vehicle, generous, now);
        ModularFreightTour tight = tour(depotLink, a.arrival() + (bound + core) / 2.0, stop(stopLink1, 240.0, 2));
        int before = vehicle.getSchedule().getTaskCount();
        ModularTourScheduler.Attempt r = slow.trySchedule(vehicle, tight, now, slow.approach(vehicle, tight, now));

        assertThat(r.accepted()).isFalse();
        assertThat(r.rejection()).isEqualTo(ModularTourScheduler.Rejection.ROUTED);
        assertThat(r.routedChainS().getAsDouble()).isEqualTo(core);
        assertThat(r.approachS().getAsDouble()).isEqualTo(a.approachS());
        assertThat(vehicle.getSchedule().getTaskCount()).isEqualTo(before);
        assertThat(vehicle.getSchedule().getTasks().get(0).getEndTime()).isEqualTo(vehicle.getServiceEndTime());
    }

    @Test
    @DisplayName("trySchedule: the early bound uses the known approach, refuses without routing the chain")
    void tryScheduleEarlyBoundUsesTheKnownApproach() {
        CountingTravelTime counting = new CountingTravelTime();
        ModularTourScheduler counted = schedulerWith(counting);
        double now = 8 * 3600.0;
        ModularFreightTour probe = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        ModularTourScheduler.Approach a = counted.approach(vehicle, probe, now);
        double bound = counted.minimumChainDurationS(probe);
        // departure + bound fits, arrival + bound does not
        ModularFreightTour t = tour(depotLink, now + bound + a.approachS() / 2.0, stop(stopLink1, 240.0, 2));
        ModularTourScheduler.Approach forT = counted.approach(vehicle, t, now);
        counting.lookups = 0;

        ModularTourScheduler.Attempt r = counted.trySchedule(vehicle, t, now, forT);

        assertThat(r.rejection()).isEqualTo(ModularTourScheduler.Rejection.EARLY_LOWER_BOUND);
        assertThat(r.routedChainS()).isEmpty();
        assertThat(r.approachS()).isEmpty();
        assertThat(counting.lookups).as("no chain routing").isZero();
        assertThat(vehicle.getSchedule().getTaskCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("trySchedule: an approach computed for another link is refused before any mutation")
    void staleApproachIsRefused() {
        ModularFreightTour tour = tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2));
        DvrpVehicle atDepot = fixtureVehicle(network.getLinks().get(depotLink), "drt_dep");
        ModularTourScheduler.Approach fromStart = scheduler.approach(vehicle, tour, 8 * 3600.0);

        assertThatThrownBy(() -> scheduler.trySchedule(atDepot, tour, 8 * 3600.0, fromStart))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("drt_dep");
        assertThat(atDepot.getSchedule().getTaskCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("schedule() and trySchedule(own approach) agree on verdict and completion (legacy path unchanged)")
    void scheduleAgreesWithTrySchedule() {
        double now = 8 * 3600.0;
        DvrpVehicle probe = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_p");
        double completion = scheduler.schedule(probe,
                tour(depotLink, 21 * 3600.0, stop(stopLink1, 240.0, 2)), now).orElseThrow().plannedCompletion();
        for (int offset = -1500; offset <= 200; offset += 25) {
            ModularFreightTour t = tour(depotLink, completion + offset, stop(stopLink1, 240.0, 2));
            DvrpVehicle v1 = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_l" + offset);
            DvrpVehicle v2 = fixtureVehicle(network.getLinks().get(Id.createLinkId("start")), "drt_v" + offset);
            Optional<ModularTourScheduler.ScheduledExcursion> legacy = scheduler.schedule(v1, t, now);
            ModularTourScheduler.Attempt v2r = scheduler.trySchedule(v2, t, now, scheduler.approach(v2, t, now));
            assertThat(v2r.accepted()).as("offset %s", offset).isEqualTo(legacy.isPresent());
            legacy.ifPresent(e -> assertThat(v2r.excursion()).isEqualTo(e));
            assertThat(v2.getSchedule().getTaskCount()).isEqualTo(v1.getSchedule().getTaskCount());
        }
    }

    // --- fixture helpers ---

    private ModularFreightTour tour(Id<Link> depotLink, double latestEnd, ModularFreightTour.Stop... stops) {
        return new ModularFreightTour("dhl_t0", "dhl", 0, depotLink,
                /*plannedStart*/ 8 * 3600.0, /*plannedDuration*/ 0.0, latestEnd, List.of(stops));
    }

    private ModularFreightTour.Stop stop(Id<Link> link, double serviceDuration, int parcels) {
        return new ModularFreightTour.Stop(link, serviceDuration, parcels);
    }

    /**
     * n1(0,0) --start(500m)--> n2 --depot(800m)--> n3 --stop1(600m)--> n4 --stop2(700m)--> n3,
     * plus n3 --depotRev(900m)--> n2 so the return leg (stop2 -> depot) has a real path.
     * Freespeed uniform (10 m/s) so travel times never dominate/underflow anything the tests
     * assert on (only distances and task structure are asserted exactly; travel time is not).
     */
    private Network buildNetwork() {
        Network net = NetworkUtils.createNetwork();
        NetworkFactory f = net.getFactory();
        Node n1 = f.createNode(Id.createNodeId("n1"), new Coord(0, 0));
        Node n2 = f.createNode(Id.createNodeId("n2"), new Coord(1000, 0));
        Node n3 = f.createNode(Id.createNodeId("n3"), new Coord(2000, 0));
        Node n4 = f.createNode(Id.createNodeId("n4"), new Coord(3000, 0));
        net.addNode(n1);
        net.addNode(n2);
        net.addNode(n3);
        net.addNode(n4);
        addLink(net, "start", n1, n2, 500);
        addLink(net, "depot", n2, n3, 800);
        addLink(net, "depotRev", n3, n2, 900);
        addLink(net, "stop1", n3, n4, 600);
        addLink(net, "stop2", n4, n3, 700);
        return net;
    }

    private void addLink(Network net, String id, Node from, Node to, double length) {
        NetworkFactory f = net.getFactory();
        Link link = f.createLink(Id.createLinkId(id), from, to);
        link.setLength(length);
        link.setFreespeed(10.0);
        link.setCapacity(1800);
        link.setNumberOfLanes(1);
        net.addLink(link);
    }

    /** Vehicle with an initial 0..86400 STAY on {@code link}, STARTED (current = that STAY) so
     *  the scheduler's C3 idle-vehicle precondition is satisfied; capacity 10 (passenger seats). */
    private DvrpVehicle fixtureVehicle(Link link) {
        return fixtureVehicle(link, "drt_1");
    }

    private DvrpVehicle fixtureVehicle(Link link, String id) {
        return fixtureVehicle(link, id, 86400.0);
    }

    /** As above, with an explicit {@code serviceEndTime} (review finding 3: lets a test make the
     *  vehicle's OWN service end time - not tour.latestEnd() - the binding term of the envelope). */
    private DvrpVehicle fixtureVehicle(Link link, String id, double serviceEndTime) {
        ImmutableDvrpVehicleSpecification spec = ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create(id, DvrpVehicle.class))
                .startLinkId(link.getId())
                .capacity(10)
                .serviceBeginTime(0.0)
                .serviceEndTime(serviceEndTime)
                .build();
        DvrpVehicle vehicle = new DvrpVehicleImpl(spec, link);
        vehicle.getSchedule().addTask(new DrtStayTask(0.0, serviceEndTime, link));
        vehicle.getSchedule().nextTask(); // PLANNED -> STARTED, current = the initial STAY
        return vehicle;
    }
}
