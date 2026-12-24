package hagrid.core.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import hagrid.core.analysis.CarrierXmlParser.ParsedCarrier;
import hagrid.core.analysis.CarrierXmlParser.ParsedService;
import hagrid.core.analysis.CarrierXmlParser.ParsedTour;
import hagrid.core.analysis.CarrierXmlParser.TourAct;
import hagrid.core.analysis.FreightEventHandler.VehicleType;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.LinkEnterEvent;

class MicroHubDashboardTest {
  private ParsedCarrier plan(String id, Map<String, String> attrs, String type) {
    var service = new ParsedService("s", id, "loop", 5, 0, 0, Map.of());
    var act = new TourAct("service", "s", "loop", 1, 2, 2);
    var tour = new ParsedTour("cep_x", id, "9", List.of(), List.of(act));
    return new ParsedCarrier(
        id,
        id.contains("supply") ? "supply" : "delivery",
        "p",
        1,
        1,
        0,
        5,
        List.of(),
        List.of(service),
        List.of(tour),
        5,
        attrs,
        Map.of("cep_x", type),
        Map.of());
  }

  @Test
  void correctsMisleadingEventIdsAndExcludesFeederDemand() {
    var feeder = plan("opaque", Map.of("supplyStage", "microhub_feeder"), "microhub_feeder_m");
    var bike = plan("supply_alias", Map.of("carrierMode", "cargobike"), "ct_cep_50_bike");
    var handler = new FreightEventHandler();
    for (var id : List.of("freight_opaque_veh_cep_x_1", "freight_supply_alias_veh_cep_x_1")) {
      handler.handleEvent(new LinkEnterEvent(1, Id.createVehicleId(id), Id.createLinkId("loop")));
    }
    var plans = DashboardGenerator.normalizedPlans(List.of(feeder, bike));
    handler.applyPlans(plans);
    var counts = handler.getLinkCountMap().get("loop");
    assertThat(counts.get(VehicleType.CARGOBIKE)).isOne();
    assertThat(counts.totalSupply()).isOne();
    assertThat(counts.get(VehicleType.SUPPLY_VAN)).isOne();
    assertThat(handler.feederCount()).isOne();
    assertThat(plans.getFirst().isSupply()).isTrue();
    assertThat(plans.getLast().isDelivery()).isTrue();
    assertThat(plans.getLast().tours().getFirst().eventVehicleId())
        .isEqualTo("freight_supply_alias_veh_cep_x_1");
    assertThat(FreightEventHandler.classifyVehicle("ct_cep_50_bike"))
        .isEqualTo(VehicleType.CARGOBIKE);
    var delivery = plans.stream().filter(ParsedCarrier::isDelivery).toList();
    var totals = DashboardGenerator.computeRoutedParcelStats(delivery, (c, v) -> 10);
    assertThat(totals.totalParcels()).isEqualTo(5);
  }
}
