package hagrid.core.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hagrid.core.WhiteLabelStage;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.core.population.PopulationUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.events.CarrierTourEndEvent;
import org.matsim.freight.carriers.events.CarrierTourStartEvent;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class WhiteLabelTimingTest {
    private final Id<Link> hub = Id.createLinkId("hub");
    private final Id<Tour> tourId = Id.create("1", Tour.class);
    private final Id<Vehicle> truck = Id.createVehicleId("truck");
    private final Carriers carriers = new Carriers();

    private Carrier add(WhiteLabelStage stage) {
        Carrier carrier = CarriersUtils.createCarrier(Id.create(stage.name(), Carrier.class));
        stage.mark(carrier);
        var type = VehicleUtils.createVehicleType(Id.create("test", VehicleType.class));
        var vehicle = CarrierVehicle.Builder.newInstance(truck, hub, type).build();
        var tour = Tour.Builder.newInstance(tourId).scheduleStart(hub);
        tour.addLeg(new Tour.Leg());
        tour.scheduleEnd(hub);
        var scheduled = ScheduledTour.newInstance(tour.build(), vehicle, stage.start());
        carrier.addPlan(new CarrierPlan(new ArrayList<>(List.of(scheduled))));
        carriers.addCarrier(carrier);
        return carrier;
    }

    private void run(WhiteLabelTiming timing, Carrier carrier, double start, double end) {
        timing.handleEvent(new CarrierTourStartEvent(start, carrier.getId(), hub, truck, tourId));
        timing.handleEvent(new CarrierTourEndEvent(end, carrier.getId(), hub, truck, tourId));
    }

    @Test
    void checksTheClockOnEachSimulationDayIncludingThePreviousEvening() {
        var inbound = add(WhiteLabelStage.INBOUND);
        var transfer = add(WhiteLabelStage.TRANSFER);
        var delivery = add(WhiteLabelStage.DELIVERY);
        var timing = new WhiteLabelTiming(carriers);
        for (int i = 0; i < 2; i++) {
            timing.reset(i);
            run(timing, transfer, 21600, 27900);
            run(timing, delivery, 27900, 36000);
            run(timing, inbound, 72000, 86400);
            timing.verify();
        }
    }

    @Test
    void rejectsLateReturnAndMissingTourEnd() {
        var transfer = add(WhiteLabelStage.TRANSFER);
        var timing = new WhiteLabelTiming(carriers);
        run(timing, transfer, 21600, 27901);
        assertThatThrownBy(timing::verify).hasMessageContaining("TRANSFER").hasMessageContaining("27901");
        timing.reset(1);
        timing.handleEvent(new CarrierTourStartEvent(21600, transfer.getId(), hub, truck, tourId));
        assertThatThrownBy(timing::verify).hasMessageContaining("TRANSFER").hasMessageContaining("missing");
    }

    @Test
    void rejectsEarlyDelivery() {
        var delivery = add(WhiteLabelStage.DELIVERY);
        var timing = new WhiteLabelTiming(carriers);
        run(timing, delivery, 27899, 36000);
        assertThatThrownBy(timing::verify).hasMessageContaining("DELIVERY").hasMessageContaining("27899");
    }

    @Test
    void onlySupplyIsAssignedToTheFixedScheduleStrategy() {
        for (var stage : List.of(WhiteLabelStage.INBOUND, WhiteLabelStage.TRANSFER)) {
            assertThat(PopulationUtils.getSubpopulation(add(stage)))
                    .isEqualTo(WhiteLabelStage.SUPPLY_SUBPOPULATION);
        }
        assertThat(PopulationUtils.getSubpopulation(add(WhiteLabelStage.DELIVERY))).isNull();
    }
}
