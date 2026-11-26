package hagrid.lausitz.drt;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.path.VrpPath;
import org.matsim.contrib.dvrp.path.VrpPathWithTravelData;
import org.matsim.contrib.dvrp.path.VrpPaths;
import org.matsim.contrib.dvrp.schedule.DriveTask;
import org.matsim.contrib.dvrp.schedule.Schedule;
import org.matsim.contrib.dvrp.schedule.StayTask;
import org.matsim.contrib.dvrp.schedule.Task;
import org.matsim.contrib.dvrp.schedule.Tasks;
import org.matsim.contrib.dvrp.tracker.OnlineDriveTaskTracker;
import org.matsim.contrib.dvrp.tracker.TaskTracker;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.speedy.SpeedyALTFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelTime;
import org.matsim.contrib.dvrp.router.TimeAsTravelDisutility;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The homing residual (spec 2026-11-17 section 7.2, task B6 "Restweg"): where each DRT vehicle actually
 * is when the mobsim ends and how far it still is from its OWN depot - the network path a vehicle would
 * still have to drive home, so the evaluation can add it to vehicle-km, emissions, driving time and cost.
 *
 * <p><b>Own depot</b> = the vehicle's start link: every production fleet comes from
 * {@link DrtFleetGenerator#writeFromDepots} (the only fleet writer), whose vehicles start on their depot's
 * link - the same link {@link DepotHomingStrategy} sends them home to.
 *
 * <p><b>Actual position</b>, from the schedule's CURRENT task, never from its last one: a depot stay
 * planned at the end of the schedule (e.g. {@code ModularTourScheduler}'s trailing stay after the drive
 * back) does not mean the vehicle got there.
 * <ul>
 *   <li>stay-like task (stay, stop, capsule swap, freight stop): its link; residual = path from there;</li>
 *   <li>drive: the current link of its {@link OnlineDriveTaskTracker} and the time still needed on it, plus
 *       the rest of the drive's path; if the drive does not end on the own depot link, plus the path from its
 *       destination home. A drive that already heads home has {@code s} &gt; 0 until it arrives (and
 *       {@code km} &gt; 0 while links remain that it has not entered yet);</li>
 *   <li>schedule not started: the start link (residual 0); completed: the end link of its last task.</li>
 * </ul>
 *
 * <p><b>Travel time</b>: {@link ReturnReserveCalculator#V2_CONSERVATIVE} (the single free-flow source of the
 * service window), capped at the vehicle type's maximum speed ({@link #capped}). Paths follow the DVRP
 * convention ({@link VrpPaths}: from the END of the from-link through the WHOLE to-link; distance without
 * the from-link). The time still needed on the current link is its free-flow time minus the time already
 * spent on it (0 for a vehicle held in a queue past that time). No straight-line estimate anywhere.
 *
 * <p><b>km / s convention (CSV columns).</b> {@code km} = distance NOT yet counted by link-enter accounting:
 * every km consumer (MATSim's {@code DrtVehicleDistanceStats} behind {@code drt_vehicle_km}, the Python
 * per-link path reconstruction behind the emissions) books a link's FULL length when the vehicle enters it,
 * so the link a vehicle is on contributes 0 km here; every further link of the running drive and of the
 * onward path home contributes its full length. {@code s} = driving time still owed: the rest of the current
 * link's free-flow time plus the further links. Both are free flow: a lower bound under congestion.
 */
public final class HomingResidual {

    public static final String FILE_NAME = "drt_homing_residual.csv";
    public static final String HEADER = "vehicle;link;km;s";

    /** One vehicle: its end-of-mobsim link and the residual way home. */
    public record Row(Id<DvrpVehicle> vehicle, Id<Link> link, double km, double s) {
        String csv() {
            return String.format(Locale.ROOT, "%s;%s;%.3f;%.1f", vehicle, link, km, s);
        }
    }

    private final LeastCostPathCalculator router;
    private final TravelTime travelTime;

    /**
     * @param drtNet       the DRT mode's network (the one the vehicles drive on)
     * @param maxSpeedMps  the DRT vehicle type's maximum speed (m/s; infinite = links only)
     */
    public HomingResidual(Network drtNet, double maxSpeedMps) {
        this.travelTime = capped(ReturnReserveCalculator.V2_CONSERVATIVE.create(), maxSpeedMps);
        this.router = new SpeedyALTFactory().createPathCalculator(drtNet, new TimeAsTravelDisutility(travelTime),
                travelTime);
    }

    /**
     * {@code base} with every link slower than its free speed where the vehicle cannot go faster: a link whose
     * free speed exceeds {@code maxSpeedMps} is timed as the same link at {@code maxSpeedMps} (what the QSim
     * does with a vehicle's maximum velocity). Infinite or NaN max speed: {@code base} unchanged.
     */
    static TravelTime capped(TravelTime base, double maxSpeedMps) {
        if (!(maxSpeedMps > 0.0) || Double.isInfinite(maxSpeedMps)) {
            return base;
        }
        NetworkFactory factory = NetworkUtils.createNetwork().getFactory();
        return (link, time, person, vehicle) -> {
            if (link.getFreespeed(time) <= maxSpeedMps) {
                return base.getLinkTravelTime(link, time, person, vehicle);
            }
            Link slow = factory.createLink(link.getId(), link.getFromNode(), link.getToNode());
            slow.setLength(link.getLength());
            slow.setFreespeed(maxSpeedMps);
            slow.setCapacity(link.getCapacity());
            slow.setNumberOfLanes(link.getNumberOfLanes());
            return base.getLinkTravelTime(slow, time, person, vehicle);
        };
    }

    /** The residual of {@code vehicle} at simulation time {@code now}. */
    public Row of(DvrpVehicle vehicle, double now) {
        Link home = vehicle.getStartLink();
        Schedule schedule = vehicle.getSchedule();
        switch (schedule.getStatus()) {
            case UNPLANNED, PLANNED:
                return new Row(vehicle.getId(), home.getId(), 0.0, 0.0);
            case COMPLETED: {
                List<? extends Task> tasks = schedule.getTasks();
                return fromLink(vehicle, Tasks.getEndLink(tasks.get(tasks.size() - 1)), now);
            }
            case STARTED:
            default: {
                Task current = schedule.getCurrentTask();
                if (current instanceof DriveTask drive) {
                    return fromDrive(vehicle, drive, now);
                }
                if (current instanceof StayTask stay) {
                    return fromLink(vehicle, stay.getLink(), now);
                }
                throw new IllegalStateException("vehicle " + vehicle.getId() + ": current task " + current
                        + " is neither a drive nor a stay - no position known for the homing residual");
            }
        }
    }

    private Row fromLink(DvrpVehicle vehicle, Link at, double now) {
        double[] path = pathHome(vehicle, at, now);
        return new Row(vehicle.getId(), at.getId(), path[0] / 1000.0, path[1]);
    }

    private Row fromDrive(DvrpVehicle vehicle, DriveTask drive, double now) {
        TaskTracker tracker = drive.getTaskTracker();
        if (!(tracker instanceof OnlineDriveTaskTracker online)) {
            throw new IllegalStateException("vehicle " + vehicle.getId() + ": running drive " + drive
                    + " has no online tracker - its current position is unknown");
        }
        VrpPath path = online.getPath();
        int i = online.getCurrentLinkIdx();
        int n = path.getLinkCount();
        double meters = 0.0;
        double seconds = 0.0;
        if (n > 1) {
            double enter = online.getCurrentLinkEnterTime();
            if (i == 0) {
                // still at the end of the from-link, about to cross its to-node (VrpPaths.FIRST_LINK_TT)
                seconds = Math.max(0.0, enter + VrpPaths.FIRST_LINK_TT - now);
            } else {
                // km: none - this link was counted in full when entered (link-enter accounting);
                // s: the part of its free-flow time not yet spent on it
                Link current = path.getLink(i);
                double tt = travelTime.getLinkTravelTime(current, now, null, null);
                double driven = tt > 0.0 ? Math.min(1.0, Math.max(0.0, (now - enter) / tt)) : 1.0;
                seconds = tt * (1.0 - driven);
            }
            for (int j = i + 1; j < n; j++) {
                Link l = path.getLink(j);
                meters += l.getLength();
                seconds += travelTime.getLinkTravelTime(l, now, null, null);
            }
            // the drive ends at the end of its last link, without crossing a further node (VrpPaths)
            seconds = Math.max(0.0, seconds - VrpPaths.NODE_TRANSITION_TIME);
        }
        double[] onward = pathHome(vehicle, path.getToLink(), now + seconds);
        return new Row(vehicle.getId(), path.getLink(i).getId(), (meters + onward[0]) / 1000.0,
                seconds + onward[1]);
    }

    /** {meters, seconds} of the DVRP path from the end of {@code at} to the vehicle's own depot link. */
    private double[] pathHome(DvrpVehicle vehicle, Link at, double departure) {
        Link home = vehicle.getStartLink();
        if (at == home || at.getId().equals(home.getId())) {
            return new double[]{0.0, 0.0};
        }
        LeastCostPathCalculator.Path p = router.calcLeastCostPath(at, home, departure + VrpPaths.FIRST_LINK_TT,
                null, null);
        if (p == null) {
            throw new IllegalStateException("vehicle " + vehicle.getId() + ": no DRT path from link " + at.getId()
                    + " to its depot link " + home.getId());
        }
        VrpPathWithTravelData route = VrpPaths.createPath(at, home, departure, p, travelTime);
        return new double[]{VrpPaths.calcDistance(route), route.getTravelTime()};
    }

    /** Writes {@link #HEADER} and one row per vehicle, sorted by vehicle id. */
    public static void write(List<Row> rows, Path file) {
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
        rows.stream().sorted(Comparator.comparing(r -> r.vehicle().toString()))
                .forEach(r -> sb.append(r.csv()).append('\n'));
        try {
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }
}
