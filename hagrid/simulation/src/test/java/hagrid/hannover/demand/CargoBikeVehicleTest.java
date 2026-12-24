package hagrid.hannover.demand;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class CargoBikeVehicleTest {
  @Test
  void aliasesUseCargoSkillsWithoutChangingTheTemplate() {
    var types = new CarrierVehicleTypes();
    var template = VehicleUtils.createVehicleType(Id.create("ct_cep_bike", VehicleType.class));
    template.setNetworkMode("car");
    template.getCapacity().setOther(23);
    template.setMaximumVelocity(5);
    CarriersUtils.addSkill(template, "conventional");
    types.getVehicleTypes().put(template.getId(), template);
    var factory = new CarrierVehicleFactory(types);
    for (String size : List.of("bike", "50_bike")) {
      var type = factory.createCEPVehicle(Id.createLinkId("home"), "hub", 9, 600, size).getType();
      assertEquals("cargobike", type.getNetworkMode());
      assertEquals(List.of("cargoBike"), CarriersUtils.getSkills(type));
      assertEquals(size.equals("bike") ? 23 : 50, type.getCapacity().getOther());
      assertEquals(5, type.getMaximumVelocity());
      assertEquals(type, types.getVehicleTypes().get(type.getId()));
      assertEquals("car", template.getNetworkMode());
      assertEquals(List.of("conventional"), CarriersUtils.getSkills(template));
    }
  }
}
