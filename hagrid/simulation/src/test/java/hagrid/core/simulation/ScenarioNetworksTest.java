package hagrid.core.simulation;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Id;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarriersUtils;

class ScenarioNetworksTest {
  @Test
  void activeBikesLoadAnIndependentNetwork(@TempDir Path temp) {
    var scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
    var carrier = CarriersUtils.createCarrier(Id.create("bike", Carrier.class));
    CarriersUtils.setCarrierMode(carrier, "cargobike");
    CarriersUtils.addOrGetCarriers(scenario).addCarrier(carrier);
    var path = temp.resolve("bikes.xml");
    new NetworkWriter(scenario.getNetwork()).write(path.toString());
    HAGRIDScenarioBuilder.attachRoutingNetworks(scenario, path);
    var bike = scenario.getScenarioElement("bikeNetwork");
    assertNotNull(bike);
    assertNotSame(scenario.getNetwork(), bike);
  }

  @Test
  void roadNetworkIsSharedAndOnlyBikesRequireASecondGraph(@TempDir Path temp) {
    var config = ConfigUtils.createConfig();
    config.network().setTimeVariantNetwork(true);
    var scenario = ScenarioUtils.createScenario(config);
    var carrier = CarriersUtils.createCarrier(Id.create("test", Carrier.class));
    CarriersUtils.addOrGetCarriers(scenario).addCarrier(carrier);
    var missing = temp.resolve("missing-bike.xml");
    HAGRIDScenarioBuilder.attachRoutingNetworks(scenario, missing);
    assertSame(scenario.getNetwork(), scenario.getScenarioElement("carNetwork"));
    assertNull(scenario.getScenarioElement("bikeNetwork"));

    var bikes = ScenarioUtils.createScenario(ConfigUtils.createConfig());
    CarriersUtils.setCarrierMode(carrier, "cargobike");
    CarriersUtils.addOrGetCarriers(bikes).addCarrier(carrier);
    assertThrows(IllegalStateException.class,
        () -> HAGRIDScenarioBuilder.attachRoutingNetworks(bikes, missing));
  }
}
