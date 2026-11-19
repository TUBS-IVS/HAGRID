package hagrid.lausitz.drt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.drt.schedule.DrtTaskBaseType;
import org.matsim.contrib.drt.schedule.DrtTaskType;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleImpl;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.contrib.dvrp.path.VrpPath;
import org.matsim.contrib.dvrp.path.VrpPathWithTravelData;
import org.matsim.contrib.dvrp.path.VrpPaths;
import org.matsim.contrib.dvrp.router.TimeAsTravelDisutility;
import org.matsim.contrib.dvrp.schedule.DefaultDriveTask;
import org.matsim.contrib.dvrp.schedule.DefaultStayTask;
import org.matsim.contrib.dvrp.schedule.DriveTask;
import org.matsim.contrib.dvrp.schedule.Schedule;
import org.matsim.contrib.dvrp.schedule.StayTask;
import org.matsim.contrib.dvrp.tracker.OnlineDriveTaskTracker;
import org.matsim.contrib.dvrp.util.LinkTimePair;
import org.matsim.core.router.speedy.SpeedyALTFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelTime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static hagrid.lausitz.drt.ServiceWindowFixtures.id;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * {@link HomingResidual} on {@link ServiceWindowFixtures#asymmetric()}: depot link {@code dep} (S -> A,
 * 100 m, 11 s), {@code go} (A -> B, 6000 m, 301 s), {@code ret} (B -> A, 6000 m, 1201 s). One vehicle of
 * depot {@code dep}, schedule: stay at dep [0,100], drive dep->go [100,402], stay at go [402,1000],
 * drive go->ret->dep_r->dep [1000,2224], planned stay at dep [2224,86400]. Expected values by hand from the DVRP
 * path convention (from the end of the from-link through the whole to-link, 2 s first link, -1 s at the end).
 * {@code km} counts only links NOT yet entered (the link a vehicle is on was counted in full by link-enter
 * accounting); {@code s} includes the rest of the current link.
 */
@DisplayName("Homing residual: actual end position and network path to the own depot")
class HomingResidualTest {

    private static final double EPS = 1e-9;

    private final Network net = ServiceWindowFixtures.asymmetric();
    private final TravelTime freeFlow = ReturnReserveCalculator.V2_CONSERVATIVE.create();
    private final LeastCostPathCalculator router =
            new SpeedyALTFactory().createPathCalculator(net, new TimeAsTravelDisutility(freeFlow), freeFlow);
    private final HomingResidual residual = new HomingResidual(net, Double.POSITIVE_INFINITY);

    private Link l(String id) {
        return net.getLinks().get(id(id));
    }

    /** The five-task schedule of the class doc, advanced to task {@code current} (0-based). */
    private DvrpVehicle vehicle(int current) {
        DvrpVehicle v = new DvrpVehicleImpl(ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create("drt_0", DvrpVehicle.class)).startLinkId(id("dep")).capacity(8)
                .serviceBeginTime(0).serviceEndTime(86400).build(), l("dep"));
        Schedule s = v.getSchedule();
        s.addTask(new DefaultStayTask(new DrtTaskType(DrtTaskBaseType.STAY), 0, 100, l("dep")));
        VrpPathWithTravelData out = VrpPaths.calcAndCreatePath(l("dep"), l("go"), 100, router, freeFlow);
        assertThat(out.getArrivalTime()).isEqualTo(402.0);
        s.addTask(new DefaultDriveTask(new DrtTaskType(DrtTaskBaseType.DRIVE), out));
        s.addTask(new DefaultStayTask(new DrtTaskType(DrtTaskBaseType.STAY), 402, 1000, l("go")));
        VrpPathWithTravelData back = VrpPaths.calcAndCreatePath(l("go"), l("dep"), 1000, router, freeFlow);
        assertThat(back.getArrivalTime()).isEqualTo(2224.0);
        s.addTask(new DefaultDriveTask(new DrtTaskType(DrtTaskBaseType.DRIVE), back));
        s.addTask(new DefaultStayTask(new DrtTaskType(DrtTaskBaseType.STAY), 2224, 86400, l("dep")));
        for (int i = 0; i <= current; i++) {
            s.nextTask();
        }
        return v;
    }

    /** Puts the running drive on link {@code idx} of its path, entered at {@code enter}. */
    private static void onLink(DvrpVehicle v, int idx, double enter) {
        DriveTask drive = (DriveTask) v.getSchedule().getCurrentTask();
        drive.initTaskTracker(new FixedTracker(drive.getPath(), idx, enter));
    }

    @Test
    @DisplayName("idle two links before the depot: network path km and s (end of go -> ret -> dep_r -> dep)")
    void idleTwoLinksBeforeTheDepot() {
        HomingResidual.Row r = residual.of(vehicle(2), 1500);
        assertThat(r.vehicle()).hasToString("drt_0");
        assertThat(r.link()).isEqualTo(id("go"));
        assertThat(r.km()).isCloseTo((6000 + 100 + 100) / 1000.0, within(EPS));
        assertThat(r.s()).isCloseTo(VrpPaths.FIRST_LINK_TT + 1201 + 11 + 11 - VrpPaths.NODE_TRANSITION_TIME, within(EPS));
    }

    @Test
    @DisplayName("idle on its own depot link: 0 km, 0 s")
    void idleAtTheOwnDepot() {
        HomingResidual.Row r = residual.of(vehicle(0), 50);
        assertThat(r.link()).isEqualTo(id("dep"));
        assertThat(r.km()).isZero();
        assertThat(r.s()).isZero();
    }

    @Test
    @DisplayName("sim ends mid-drive home, destination already the depot link, depot stay planned after: residual > 0")
    void midDriveHomeDestinationAlreadyTheDepot() {
        DvrpVehicle v = vehicle(3);
        DriveTask drive = (DriveTask) v.getSchedule().getCurrentTask();
        assertThat(drive.getPath().getToLink()).as("the drive already heads to the own depot link").isSameAs(l("dep"));
        StayTask planned = (StayTask) v.getSchedule().getTasks().get(4);
        assertThat(planned.getLink()).as("a depot stay is planned at the end").isSameAs(l("dep"));
        onLink(v, 1, 1001);   // on ret, half of its 1201 s driven at 1601.5
        HomingResidual.Row r = residual.of(v, 1601.5);
        assertThat(r.link()).isEqualTo(id("ret"));
        // km: ret was counted in full when entered (link-enter accounting) -> only dep_r + dep, 2 x 100 m
        assertThat(r.km()).isCloseTo(0.1 + 0.1, within(EPS));
        assertThat(r.s()).isCloseTo(600.5 + 11 + 11 - VrpPaths.NODE_TRANSITION_TIME, within(EPS));
        assertThat(r.km()).isPositive();
    }

    @Test
    @DisplayName("sim ends half-way along the depot link itself: km 0 (every link already entered), s > 0")
    void midDriveOnTheDepotLinkItself() {
        DvrpVehicle v = vehicle(3);
        onLink(v, 3, 2213);   // on dep (11 s), entered 2213, half driven at 2218.5
        HomingResidual.Row r = residual.of(v, 2218.5);
        assertThat(r.link()).isEqualTo(id("dep"));
        assertThat(r.km()).as("dep was counted when entered").isZero();
        assertThat(r.s()).as("5.5 s of dep left, no node crossed at the end").isCloseTo(5.5 - 1.0, within(EPS));
    }

    @Test
    @DisplayName("drive just started home (still on its from-link): residual = the whole drive")
    void driveJustStartedEqualsTheWholeDrive() {
        DvrpVehicle v = vehicle(3);
        onLink(v, 0, 1000);
        HomingResidual.Row r = residual.of(v, 1000);
        assertThat(r.link()).isEqualTo(id("go"));
        assertThat(r.km()).isCloseTo(6.2, within(EPS));
        assertThat(r.s()).isCloseTo(2224.0 - 1000.0, within(EPS));
    }

    @Test
    @DisplayName("mid-drive AWAY from the depot: rest of the drive + path from its destination home")
    void midDriveAwayFromTheDepot() {
        DvrpVehicle v = vehicle(1);
        onLink(v, 1, 101);   // on go, half of its 301 s driven at 251.5
        HomingResidual.Row r = residual.of(v, 251.5);
        assertThat(r.link()).isEqualTo(id("go"));
        // km: go already entered (counted) -> 0 of it; then ret 6000 + dep_r 100 + dep 100 m
        assertThat(r.km()).isCloseTo(6.0 + 0.1 + 0.1, within(EPS));
        assertThat(r.s()).isCloseTo((150.5 - VrpPaths.NODE_TRANSITION_TIME) + 1224.0, within(EPS));
    }

    @Test
    @DisplayName("held in a queue past its link's free-flow time: at the link's end, no negative part")
    void queuedPastFreeFlowStandsAtTheLinkEnd() {
        DvrpVehicle v = vehicle(3);
        onLink(v, 1, 1001);
        HomingResidual.Row r = residual.of(v, 1001 + 5000);
        assertThat(r.km()).isCloseTo(0.2, within(EPS));
        assertThat(r.s()).isCloseTo(11 + 11 - VrpPaths.NODE_TRANSITION_TIME, within(EPS));
    }

    @Test
    @DisplayName("schedule completed: the end link of its last task (the depot here) -> 0")
    void completedScheduleUsesTheLastTaskEnd() {
        DvrpVehicle v = vehicle(4);
        v.getSchedule().nextTask();
        assertThat(v.getSchedule().getStatus()).isEqualTo(Schedule.ScheduleStatus.COMPLETED);
        HomingResidual.Row r = residual.of(v, 86400);
        assertThat(r.link()).isEqualTo(id("dep"));
        assertThat(r.km()).isZero();
        assertThat(r.s()).isZero();
    }

    @Test
    @DisplayName("vehicle maximum speed caps the free-flow time; infinite leaves it untouched")
    void vehicleMaxSpeedCapsTheFreeFlowTime() {
        TravelTime capped = HomingResidual.capped(freeFlow, 10.0);
        assertThat(capped.getLinkTravelTime(l("go"), 0, null, null)).as("6000 m at 10 instead of 20 m/s").isEqualTo(601.0);
        assertThat(capped.getLinkTravelTime(l("ret"), 0, null, null)).as("slower link unchanged").isEqualTo(1201.0);
        assertThat(HomingResidual.capped(freeFlow, Double.POSITIVE_INFINITY)).isSameAs(freeFlow);
        HomingResidual slow = new HomingResidual(net, 10.0);
        DvrpVehicle v = vehicle(1);
        onLink(v, 0, 100);
        assertThat(slow.of(v, 100).s()).as("drive out on go at 10 m/s, then home")
                .isCloseTo(2 + 601 - 1 + 1224.0, within(EPS));
    }

    @Test
    @DisplayName("CSV: header vehicle;link;km;s, ';'-separated, one row per vehicle sorted by id")
    void writesTheCsv(@TempDir Path dir) throws Exception {
        Path file = dir.resolve(HomingResidual.FILE_NAME);
        HomingResidual.write(List.of(
                new HomingResidual.Row(Id.create("drt_1", DvrpVehicle.class), id("go"), 6.1, 1213.0),
                new HomingResidual.Row(Id.create("drt_0", DvrpVehicle.class), id("dep"), 0.0, 0.0)), file);
        assertThat(Files.readAllLines(file)).containsExactly(
                "vehicle;link;km;s",
                "drt_0;dep;0.000;0.0",
                "drt_1;go;6.100;1213.0");
    }

    /** Tracker frozen on one link of the drive's path. */
    private record FixedTracker(VrpPath path, int idx, double enter) implements OnlineDriveTaskTracker {
        @Override
        public VrpPath getPath() {
            return path;
        }

        @Override
        public int getCurrentLinkIdx() {
            return idx;
        }

        @Override
        public double getCurrentLinkEnterTime() {
            return enter;
        }

        @Override
        public LinkTimePair getDiversionPoint() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void divertPath(VrpPathWithTravelData newSubPath) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void movedOverNode(Link nextLink) {
            throw new UnsupportedOperationException();
        }

        @Override
        public double predictEndTime() {
            throw new UnsupportedOperationException();
        }
    }
}
