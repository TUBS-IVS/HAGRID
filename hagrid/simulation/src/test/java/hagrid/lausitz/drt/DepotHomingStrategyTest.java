package hagrid.lausitz.drt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingStrategy;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingStrategy.Relocation;
import org.matsim.contrib.drt.schedule.DrtDriveTask;
import org.matsim.contrib.drt.schedule.DrtStayTask;
import org.matsim.contrib.drt.scheduler.EmptyVehicleRelocator;
import org.matsim.contrib.dvrp.path.VrpPathWithTravelData;
import org.matsim.contrib.dvrp.path.VrpPaths;
import org.matsim.core.router.speedy.SpeedyALTFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleImpl;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.core.router.costcalculators.OnlyTimeDependentTravelDisutility;
import org.matsim.core.router.util.TravelTime;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static hagrid.lausitz.drt.ServiceWindowFixtures.id;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DepotHomingStrategy} on the directed mini network: the worst case the reserve is built for
 * (last trip using its whole journey bound, ending at the link farthest from the depot, just after a
 * rebalancing tick) still gets its relocation home, which MATSim accepts only with an arrival strictly
 * before the vehicle's service end.
 */
@DisplayName("DepotHomingStrategy: own depot from homingStart, arrival strictly before the service end")
class DepotHomingStrategyTest {

    private static final double INTERVAL = DrtConfigComposer.REBALANCE_INTERVAL_S;
    private static final Map<Id<Link>, Id<Link>> OWN_DEPOT = Map.of(id("dep"), id("dep"));

    private final Network net = ServiceWindowFixtures.asymmetric();
    private final TravelTime ff = ReturnReserveCalculator.freeFlow();

    /** The production window on the mini network; {@code margin == 0} only to show why the margin exists. */
    private ServiceWindow window(double intervalInReserve, double margin) {
        double bound = ReturnReserveCalculator.maxJourneyBoundS(
                ReturnReserveCalculator.maxDirectRideTimeS(net, null, ff),
                DrtConfigComposer.MAX_TRAVEL_TIME_ALPHA, DrtConfigComposer.MAX_TRAVEL_TIME_BETA_S);
        // reserveSeconds insists on a positive margin; the zero-margin variant is built from it
        double reserve = ReturnReserveCalculator.reserveSeconds(net, null, OWN_DEPOT, ff, intervalInReserve,
                ReturnReserveCalculator.MARGIN_S) - ReturnReserveCalculator.MARGIN_S + margin;
        return ServiceWindow.of(ServiceWindow.V2_REQUEST_OPEN_S, ServiceWindow.V2_LAST_PICKUP_S, bound, reserve);
    }

    private DepotHomingStrategy strategy(ServiceWindow w, RebalancingStrategy daytime) {
        return new DepotHomingStrategy(daytime, w.homingStart(), net, ff, new OnlyTimeDependentTravelDisutility(ff));
    }

    /**
     * A vehicle of the depot at {@code startLink} that is idle on {@code link} since {@code idleSince}:
     * its schedule drives there from its start link and stays (DVRP requires the first task to begin
     * on the start link).
     */
    private DvrpVehicle idleVehicle(String vehicleId, String startLink, String link, double idleSince, ServiceWindow w) {
        Link start = net.getLinks().get(id(startLink));
        Link at = net.getLinks().get(id(link));
        DvrpVehicle v = new DvrpVehicleImpl(ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create(vehicleId, DvrpVehicle.class))
                .startLinkId(id(startLink))
                .capacity(8)
                .serviceBeginTime(w.requestOpen())
                .serviceEndTime(w.vehicleServiceEnd())
                .build(), start);
        if (at != start) {
            LeastCostPathCalculator router = new SpeedyALTFactory().createPathCalculator(net,
                    new OnlyTimeDependentTravelDisutility(ff), ff);
            double tt = VrpPaths.calcAndCreatePath(start, at, 0.0, router, ff).getTravelTime();
            VrpPathWithTravelData path = VrpPaths.calcAndCreatePath(start, at, idleSince - tt, router, ff);
            v.getSchedule().addTask(new DrtDriveTask(path, EmptyVehicleRelocator.RELOCATE_VEHICLE_TASK_TYPE));
        }
        v.getSchedule().addTask(new DrtStayTask(idleSince, w.vehicleServiceEnd(), at));
        v.getSchedule().nextTask();
        if (at != start) {
            v.getSchedule().nextTask();
        }
        return v;
    }

    @Test
    @DisplayName("before homingStart: the daytime strategy decides")
    void beforeHomingStartDelegates() {
        ServiceWindow w = window(INTERVAL, ReturnReserveCalculator.MARGIN_S);
        DvrpVehicle v = idleVehicle("v", "dep", "go", 70000, w);
        Relocation marker = new Relocation(v, net.getLinks().get(id("ret")));
        DepotHomingStrategy s = strategy(w, (vehicles, time) -> List.of(marker));
        assertThat(s.calcRelocations(Stream.of(v), w.homingStart() - INTERVAL)).containsExactly(marker);
    }

    @Test
    @DisplayName("from homingStart: every idle vehicle goes to the start link of ITS depot; one at home stays")
    void fromHomingStartOwnDepot() {
        ServiceWindow w = window(INTERVAL, ReturnReserveCalculator.MARGIN_S);
        // v2 started at the B end (a second depot there); it stands next to depot dep - it still goes to B
        DvrpVehicle away = idleVehicle("away", "dep", "go", w.homingStart(), w);
        DvrpVehicle otherDepot = idleVehicle("other", "go", "dep_r", w.homingStart(), w);
        DvrpVehicle home = idleVehicle("home", "dep", "dep", w.homingStart(), w);
        DepotHomingStrategy s = strategy(w, (vehicles, time) -> {
            throw new AssertionError("daytime strategy must not be asked from homingStart on");
        });
        List<Relocation> r = s.calcRelocations(Stream.of(away, otherDepot, home), w.homingStart());
        assertThat(r).hasSize(2);
        assertThat(r).anySatisfy(x -> {
            assertThat(x.vehicle).isSameAs(away);
            assertThat(x.link.getId()).isEqualTo(id("dep"));
        });
        assertThat(r).anySatisfy(x -> {
            assertThat(x.vehicle).isSameAs(otherDepot);
            assertThat(x.link.getId()).as("own depot, not the nearest").isEqualTo(id("go"));
        });
    }

    @Test
    @DisplayName("worst case: whole journey bound used, farthest drop-off, idle just after a tick -> still sent home")
    void worstCaseJustAfterATickStillReachesTheDepot() {
        ServiceWindow w = window(INTERVAL, ReturnReserveCalculator.MARGIN_S);
        double bound = bound();
        double idle = w.lastPickup() + bound + ReturnReserveCalculator.MAX_RESIDUAL_STOP_S;
        double nextTick = idle + INTERVAL;     // idle one second after a tick waits (almost) a full interval
        DvrpVehicle v = idleVehicle("v", "dep", "go", idle, w);
        List<Relocation> r = strategy(w, (vs, t) -> List.of()).calcRelocations(Stream.of(v), nextTick);
        assertThat(r).as("relocation home planned").singleElement()
                .satisfies(x -> assertThat(x.link.getId()).isEqualTo(id("dep")));
        // the arrival the native relocator will compute: exactly the margin before the service end
        assertThat(nextTick + 1224.0).isEqualTo(w.vehicleServiceEnd() - ReturnReserveCalculator.MARGIN_S);
    }

    @Test
    @DisplayName("equality case: trip time + way home hit the service end exactly -> refused (strict), so the margin is needed")
    void equalityCaseIsRefusedWithoutMargin() {
        ServiceWindow w = window(INTERVAL, 0.0);
        double idle = w.lastPickup() + bound() + ReturnReserveCalculator.MAX_RESIDUAL_STOP_S;
        DvrpVehicle v = idleVehicle("v", "dep", "go", idle, w);
        assertThat(nextTickArrival(idle)).isEqualTo(w.vehicleServiceEnd());
        assertThat(strategy(w, (vs, t) -> List.of()).calcRelocations(Stream.of(v), idle + INTERVAL)).isEmpty();
    }

    @Test
    @DisplayName("a vehicle that cannot reach its depot before its service end is not relocated")
    void unreachableBeforeServiceEndIsNotRelocated() {
        ServiceWindow w = window(INTERVAL, ReturnReserveCalculator.MARGIN_S);
        DvrpVehicle v = idleVehicle("v", "dep", "go", w.vehicleServiceEnd() - 100, w);
        assertThat(strategy(w, (vs, t) -> List.of()).calcRelocations(Stream.of(v), w.vehicleServiceEnd() - 100)).isEmpty();
    }

    private double bound() {
        return ReturnReserveCalculator.maxJourneyBoundS(ReturnReserveCalculator.maxDirectRideTimeS(net, null, ff),
                DrtConfigComposer.MAX_TRAVEL_TIME_ALPHA, DrtConfigComposer.MAX_TRAVEL_TIME_BETA_S);
    }

    private static double nextTickArrival(double idle) {
        return idle + INTERVAL + 1224.0;
    }
}
