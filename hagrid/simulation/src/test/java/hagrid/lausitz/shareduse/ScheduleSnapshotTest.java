package hagrid.lausitz.shareduse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.drt.passenger.AcceptedDrtRequest;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.schedule.DefaultDrtStopTask;
import org.matsim.contrib.drt.schedule.DrtStayTask;
import org.matsim.contrib.drt.schedule.DrtStopTask;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleImpl;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.schedule.Schedule;
import org.matsim.core.network.NetworkUtils;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What one accepted parcel insertion does to the people already in the vehicle's schedule:
 * the schedule before against the schedule after ({@link ScheduleSnapshot}).
 */
@DisplayName("ScheduleSnapshot: who is delayed by an insertion, and by how much")
class ScheduleSnapshotTest {

    private static AcceptedDrtRequest request(String id, String... persons) {
        List<Id<Person>> ids = new ArrayList<>();
        for (String p : persons) {
            ids.add(Id.createPersonId(p));
        }
        return AcceptedDrtRequest.createFromOriginalRequest(DrtRequest.newBuilder()
                .id(Id.create(id, Request.class)).passengerIds(ids).mode("drt").build());
    }

    private static DrtStopTask stop(double begin, double end) {
        return new DefaultDrtStopTask(begin, end, null);
    }

    private static final AcceptedDrtRequest ABOARD = request("aboard", "person_a");
    private static final AcceptedDrtRequest WAITING = request("waiting", "person_w");
    private static final AcceptedDrtRequest SEGMENT = request("segment", "parcel_x_1_B2C");
    private static final AcceptedDrtRequest NEW = request("new", "parcel_x_2_B2C");

    /**
     * Before: the vehicle stands at a stop where person_a boards; ahead of it the pickup of
     * person_w (1000), the dropoff of person_a (2000) and the dropoff of person_w together with
     * an earlier parcel segment (3000).
     */
    private static ScheduleSnapshot before() {
        DrtStopTask running = stop(100, 160);
        running.addPickupRequest(ABOARD);
        DrtStopTask pickupW = stop(1000, 1060);
        pickupW.addPickupRequest(WAITING);
        DrtStopTask dropA = stop(2000, 2060);
        dropA.addDropoffRequest(ABOARD);
        DrtStopTask dropW = stop(3000, 3360);
        dropW.addDropoffRequest(WAITING);
        dropW.addDropoffRequest(SEGMENT);
        return ScheduleSnapshot.of(running, List.of(pickupW, dropA, dropW));
    }

    /**
     * After: the new segment is loaded at a new stop before person_w's pickup (which moves by
     * {@code pickupShift}) and delivered before person_a's dropoff; everything behind moves by
     * {@code laterShift}.
     */
    private static ScheduleSnapshot after(double pickupShift, double laterShift) {
        DrtStopTask running = stop(100, 160);
        running.addPickupRequest(ABOARD);
        DrtStopTask load = stop(500, 590);
        load.addPickupRequest(NEW);
        DrtStopTask pickupW = stop(1000 + pickupShift, 1060 + pickupShift);
        pickupW.addPickupRequest(WAITING);
        DrtStopTask door = stop(1500, 1860);
        door.addDropoffRequest(NEW);
        DrtStopTask dropA = stop(2000 + laterShift, 2060 + laterShift);
        dropA.addDropoffRequest(ABOARD);
        DrtStopTask dropW = stop(3000 + laterShift, 3360 + laterShift);
        dropW.addDropoffRequest(WAITING);
        dropW.addDropoffRequest(SEGMENT);
        return ScheduleSnapshot.of(running, List.of(load, pickupW, door, dropA, dropW));
    }

    @Test
    @DisplayName("aboard, scheduled and other segments are told apart; delays are arrival shifts")
    void classifiesAndSumsDelays() {
        ScheduleSnapshot.Effect e = before().effectOf(after(120, 480), NEW.getId());

        assertThat(e.paxAboard()).as("person_a boards at the running stop").isEqualTo(1);
        assertThat(e.paxAboardDelay()).isEqualTo(480.0);
        assertThat(e.paxScheduled()).as("person_w is still to be picked up").isEqualTo(1);
        assertThat(e.paxScheduledDelay()).as("delay of the ARRIVAL, not of the pickup").isEqualTo(480.0);
        assertThat(e.paxScheduledWaitDelay()).as("the pickup moved by 120 s").isEqualTo(120.0);
        assertThat(e.segmentsOther()).as("the segment already aboard is no passenger").isEqualTo(1);
        assertThat(e.segmentsOtherDelay()).isEqualTo(480.0);
    }

    @Test
    @DisplayName("the stops ahead before the insertion are counted, the running one is not")
    void countsStopsAhead() {
        assertThat(before().stopsAhead()).isEqualTo(3);
        assertThat(ScheduleSnapshot.of(null, List.of()).stopsAhead()).isZero();
    }

    @Test
    @DisplayName("busy until: the end of the last stop ahead, of the running stop, or now")
    void busyUntil() {
        assertThat(before().busyUntil(50.0)).as("last stop ahead").isEqualTo(3360.0);
        assertThat(ScheduleSnapshot.of(stop(100, 160), List.of()).busyUntil(120.0))
                .as("only the running stop").isEqualTo(160.0);
        assertThat(ScheduleSnapshot.of(null, List.of()).busyUntil(777.0))
                .as("nothing planned: free now").isEqualTo(777.0);
    }

    /**
     * A vehicle on one link: stay, stop (person_a boards), stay, stop (person_w boards), stay,
     * stop (both get out) - with {@code started} tasks already begun.
     */
    private static DvrpVehicle vehicle(int started, double lastStopBegin) {
        Network net = NetworkUtils.createNetwork();
        Node a = net.getFactory().createNode(Id.createNodeId("a"), new Coord(0, 0));
        Node b = net.getFactory().createNode(Id.createNodeId("b"), new Coord(1000, 0));
        net.addNode(a);
        net.addNode(b);
        Link link = net.getFactory().createLink(Id.createLinkId("l"), a, b);
        net.addLink(link);
        DvrpVehicle vehicle = new DvrpVehicleImpl(ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create("drt_0", DvrpVehicle.class)).startLinkId(link.getId()).capacity(8)
                .serviceBeginTime(0).serviceEndTime(86400).build(), link);
        DrtStopTask board = new DefaultDrtStopTask(100, 160, link);
        board.addPickupRequest(ABOARD);
        DrtStopTask pickupW = new DefaultDrtStopTask(1000, 1060, link);
        pickupW.addPickupRequest(WAITING);
        DrtStopTask drop = new DefaultDrtStopTask(lastStopBegin, lastStopBegin + 60, link);
        drop.addDropoffRequest(ABOARD);
        drop.addDropoffRequest(WAITING);
        Schedule schedule = vehicle.getSchedule();
        schedule.addTask(new DrtStayTask(0, 100, link));
        schedule.addTask(board);
        schedule.addTask(new DrtStayTask(160, 1000, link));
        schedule.addTask(pickupW);
        schedule.addTask(new DrtStayTask(1060, lastStopBegin, link));
        schedule.addTask(drop);
        for (int i = 0; i < started; i++) {
            schedule.nextTask();
        }
        return vehicle;
    }

    @Test
    @DisplayName("from a vehicle: the stop it stands at is the running one, not one ahead")
    void readsTheRemainingScheduleOfAVehicle() {
        // two tasks begun: the vehicle stands at the stop where person_a boards
        ScheduleSnapshot atStop = ScheduleSnapshot.of(vehicle(2, 2000));
        assertThat(atStop.stopsAhead()).as("person_w's pickup and the dropoff").isEqualTo(2);
        ScheduleSnapshot.Effect e = atStop.effectOf(ScheduleSnapshot.of(vehicle(2, 2300)), NEW.getId());
        assertThat(e.paxAboard()).as("boarding at the running stop counts as aboard").isEqualTo(1);
        assertThat(e.paxScheduled()).isEqualTo(1);
        assertThat(e.paxAboardDelay() + e.paxScheduledDelay()).isEqualTo(600.0);

        // nothing begun: all three stops lie ahead and both passengers are still to be picked up
        ScheduleSnapshot planned = ScheduleSnapshot.of(vehicle(0, 2000));
        assertThat(planned.stopsAhead()).isEqualTo(3);
        assertThat(planned.effectOf(ScheduleSnapshot.of(vehicle(0, 2300)), NEW.getId()).paxScheduled())
                .isEqualTo(2);
        assertThat(planned.busyUntil(0.0)).isEqualTo(2060.0);
    }

    @Test
    @DisplayName("an idle vehicle has nobody to delay")
    void idleVehicle() {
        ScheduleSnapshot idle = ScheduleSnapshot.of(null, List.of());
        DrtStopTask load = stop(500, 590);
        load.addPickupRequest(NEW);
        DrtStopTask door = stop(900, 1260);
        door.addDropoffRequest(NEW);

        ScheduleSnapshot.Effect e = idle.effectOf(ScheduleSnapshot.of(null, List.of(load, door)), NEW.getId());

        assertThat(e).isEqualTo(new ScheduleSnapshot.Effect(0, 0.0, 0, 0.0, 0.0, 0, 0.0));
    }

    @Test
    @DisplayName("a request of two people counts twice, in number and in delay")
    void weighsByPersons() {
        AcceptedDrtRequest pair = request("pair", "person_1", "person_2");
        DrtStopTask dropBefore = stop(2000, 2060);
        dropBefore.addDropoffRequest(pair);
        DrtStopTask dropAfter = stop(2300, 2360);
        dropAfter.addDropoffRequest(pair);

        ScheduleSnapshot.Effect e = ScheduleSnapshot.of(null, List.of(dropBefore))
                .effectOf(ScheduleSnapshot.of(null, List.of(dropAfter)), NEW.getId());

        assertThat(e.paxAboard()).isEqualTo(2);
        assertThat(e.paxAboardDelay()).isEqualTo(600.0);
    }

    @Test
    @DisplayName("someone alighting at the running stop is no longer affected")
    void alightingNowIsNotCounted() {
        DrtStopTask running = stop(100, 160);
        running.addDropoffRequest(ABOARD);
        ScheduleSnapshot before = ScheduleSnapshot.of(running, List.of());
        DrtStopTask door = stop(900, 1260);
        door.addDropoffRequest(NEW);

        ScheduleSnapshot.Effect e = before.effectOf(ScheduleSnapshot.of(running, List.of(door)), NEW.getId());

        assertThat(e.paxAboard()).isZero();
        assertThat(e.paxScheduled()).isZero();
    }

    @Test
    @DisplayName("the inserted request itself is never among the affected")
    void insertedRequestIsExcluded() {
        // a re-snapshot in which the new segment happens to be known before as well
        DrtStopTask doorBefore = stop(900, 1260);
        doorBefore.addDropoffRequest(NEW);
        DrtStopTask doorAfter = stop(1900, 2260);
        doorAfter.addDropoffRequest(NEW);

        ScheduleSnapshot.Effect e = ScheduleSnapshot.of(null, List.of(doorBefore))
                .effectOf(ScheduleSnapshot.of(null, List.of(doorAfter)), NEW.getId());

        assertThat(e.segmentsOther()).isZero();
        assertThat(e.segmentsOtherDelay()).isZero();
    }
}
