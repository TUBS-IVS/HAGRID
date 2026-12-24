package hagrid.core.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hagrid.core.WhiteLabelStage;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.events.CarrierServiceEndEvent;
import org.matsim.freight.carriers.events.CarrierTourEndEvent;
import org.matsim.freight.carriers.events.CarrierTourStartEvent;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class MicroHubTimingTest {
  final Carriers carriers = new Carriers();
  final Carrier first = add("a", true, 3);
  final Carrier second = add("b", true, 2);
  final Carrier bike = add("c", false, 5);

  Carrier add(String id, boolean feeder, int parcels) {
    var carrier = CarriersUtils.createCarrier(Id.create(id, Carrier.class));
    var attrs = carrier.getAttributes();
    if (feeder) attrs.putAttribute("supplyStage", "microhub_feeder");
    attrs.putAttribute("carrierMode", feeder ? "car" : "cargobike");
    attrs.putAttribute("sourceId", "depot");
    attrs.putAttribute("destinationHub", "hub");
    attrs.putAttribute("operator", "parcel");
    attrs.putAttribute("waveId", "am");
    attrs.putAttribute("handlingSeconds", 900);
    attrs.putAttribute("releaseAt", 30600);
    attrs.putAttribute("unloadBy", 30000);
    attrs.putAttribute("returnBy", feeder ? 31200 : 35000);
    attrs.putAttribute("handlingCostPerParcelEur", 0.2);
    attrs.putAttribute("serviceDayOffset", 0);
    var link = Id.createLinkId("link");
    var service =
        CarrierService.Builder.newInstance(Id.create("s", CarrierService.class), link)
            .setCapacityDemand(parcels)
            .build();
    service.getAttributes().putAttribute("b2b", 0);
    service.getAttributes().putAttribute("b2c", parcels);
    CarriersUtils.addService(carrier, service);
    var type = VehicleUtils.createVehicleType(Id.create("type-" + id, VehicleType.class));
    type.getCapacity().setOther(10);
    var home = Id.createLinkId("home");
    var vehicle = CarrierVehicle.Builder.newInstance(Id.createVehicleId(id), home, type).build();
    CarriersUtils.addCarrierVehicle(carrier, vehicle);
    var tour = Tour.Builder.newInstance(Id.create("1", Tour.class)).scheduleStart(home);
    tour.addLeg(new Tour.Leg());
    tour.scheduleService(service);
    tour.addLeg(new Tour.Leg());
    tour.scheduleEnd(home);
    var scheduled = ScheduledTour.newInstance(tour.build(), vehicle, feeder ? 27900 : 30600);
    carrier.addPlan(new CarrierPlan(new ArrayList<>(List.of(scheduled))));
    carriers.addCarrier(carrier);
    return carrier;
  }

  static void run(MicroHubTiming timing, Carrier carrier, int start, int unload, int end) {
    var service = carrier.getServices().values().iterator().next();
    var vehicle = Id.createVehicleId(carrier.getId().toString());
    var tour = Id.create("1", Tour.class);
    var link = service.getServiceLinkId();
    timing.handleEvent(new CarrierTourStartEvent(start, carrier.getId(), link, vehicle, tour));
    if (unload >= 0) {
      timing.handleEvent(new CarrierServiceEndEvent(unload, carrier.getId(), service, vehicle));
    }
    timing.handleEvent(new CarrierTourEndEvent(end, carrier.getId(), link, vehicle, tour));
  }

  void observe(MicroHubTiming timing, int unload, int departure) {
    run(timing, first, 27900, 29400, 31200);
    run(timing, second, 27900, unload, 31200);
    run(timing, bike, departure, 32400, 33000);
  }

  @Test
  void lastFeederControlsBikeRelease() {
    var timing = new MicroHubTiming(carriers);
    observe(timing, 29700, 30600);
    var result = timing.verify().getFirst();
    assertThat(result.lastUnload()).isEqualTo(29700);
    assertThat(result.parcels()).isEqualTo(5);
    assertThat(result.bikes()).isOne();
    assertThat(result.feeders()).isEqualTo(2);
    timing.reset(1);
    observe(timing, 29700, 30599);
    assertThatThrownBy(timing::verify).hasMessageContainingAll("30599", "30600", "hub", "5");
    timing.reset(2);
    observe(timing, 29701, 30660);
    assertThatThrownBy(timing::verify).hasMessageContainingAll("29701", "30600");
  }

  @Test
  void requiresEachServiceAndTourExactlyOncePerIteration() {
    var timing = new MicroHubTiming(carriers);
    observe(timing, -1, 30600);
    assertThatThrownBy(timing::verify).hasMessageContaining("missing");
    timing.reset(1);
    observe(timing, 29700, 30600);
    run(timing, first, 27900, 29400, 31200);
    assertThatThrownBy(timing::verify).hasMessageContaining("duplicate");
    timing.reset(2);
    run(timing, first, 27900, 29400, 31200);
    run(timing, second, 27900, 29700, 31200);
    assertThatThrownBy(timing::verify).hasMessageContaining("missing");
    bike.getSelectedPlan().getScheduledTours().clear();
    assertThatThrownBy(timing::verify).hasMessageContaining("plan");
  }

  @Test
  void separatesFeederFromWhiteLabelAndIgnoresUnrelatedBike() {
    WhiteLabelStage.TRANSFER.mark(first);
    assertThat(new WhiteLabelTiming(carriers).isActive()).isFalse();
    bike.getAttributes().removeAttribute("destinationHub");
    var unrelated = new Carriers();
    unrelated.addCarrier(bike);
    assertThat(new MicroHubTiming(unrelated).isActive()).isFalse();
  }

  @Test
  void usesThePreviousEveningOnlyForTheActualSource() {
    var inbound = add("inbound", true, 5);
    inbound.getAttributes().putAttribute("supplyStage", "inbound");
    WhiteLabelStage.INBOUND.mark(inbound);
    inbound
        .getServices()
        .values()
        .iterator()
        .next()
        .getAttributes()
        .putAttribute("destinationHub", "depot");
    var timing = new MicroHubTiming(carriers);
    observe(timing, 29700, 30600);
    run(timing, inbound, 72000, 86100, 86400);
    assertThat(timing.verify()).hasSize(1);
    timing.reset(1);
    observe(timing, 29700, 30600);
    assertThatThrownBy(timing::verify).hasMessageContainingAll("inbound", "missing");
  }

  @Test
  void neverPoolsMissingBikesAcrossWaves() {
    bike.getAttributes().putAttribute("waveId", "other");
    var timing = new MicroHubTiming(carriers);
    observe(timing, 29700, 30600);
    assertThatThrownBy(timing::verify).hasMessageContaining("hub");
  }

  @Test
  void checksTheVehicleOfEveryUnloadAndTheB2bB2cBalance() {
    var timing = new MicroHubTiming(carriers);
    observe(timing, -1, 30600);
    var service = second.getServices().values().iterator().next();
    timing.handleEvent(
        new CarrierServiceEndEvent(29700, second.getId(), service, Id.createVehicleId("other")));
    assertThatThrownBy(timing::verify).hasMessageContainingAll("other", "s");
    timing.reset(1);
    service.getAttributes().putAttribute("b2c", 1);
    service.getAttributes().putAttribute("b2b", 1);
    observe(timing, 29700, 30600);
    assertThatThrownBy(timing::verify).hasMessageContaining("B2B");
  }

  @Test
  void checksObservedSourceAvailabilityAndReturnDeadline() {
    var transfer = add("transfer", true, 5);
    transfer.getAttributes().putAttribute("supplyStage", "transfer");
    WhiteLabelStage.TRANSFER.mark(transfer);
    transfer
        .getServices()
        .values()
        .iterator()
        .next()
        .getAttributes()
        .putAttribute("destinationHub", "depot");
    var timing = new MicroHubTiming(carriers);
    observe(timing, 29700, 30600);
    run(timing, transfer, 21600, 27901, 27910);
    assertThatThrownBy(timing::verify).hasMessageContainingAll("27901", "27900", "depot");
    timing.reset(1);
    run(timing, transfer, 21600, 27800, 27900);
    first.getAttributes().putAttribute("returnBy", 31199);
    observe(timing, 29700, 30600);
    assertThatThrownBy(timing::verify).hasMessageContainingAll("31199", "31200");
  }
}
