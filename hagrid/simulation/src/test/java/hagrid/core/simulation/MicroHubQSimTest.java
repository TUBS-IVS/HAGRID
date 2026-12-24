package hagrid.core.simulation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.CarrierPlanWriter;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.controller.CarrierControllerUtils;
import org.matsim.freight.carriers.controller.CarrierModule;
import org.matsim.freight.carriers.controller.CarrierScoringFunctionFactory;
import org.matsim.freight.carriers.controller.CarrierStrategyManager;

class MicroHubQSimTest {
  @Test
  void observesXmlSchedulesWithRealFreightEvents(@TempDir Path temp) throws Exception {
    var config = ConfigUtils.createConfig();
    config.global().setRandomSeed(42);
    config.controller().setLastIteration(0);
    config.controller().setDumpDataAtEnd(false);
    var output = temp.resolve("output");
    config.controller().setOutputDirectory(output.toString());
    config.qsim().setEndTime(36000);
    var modes = Set.of("car", "cargobike");
    config.qsim().setMainModes(modes);
    config.routing().setNetworkModes(modes);
    config.travelTimeCalculator().setAnalyzedModes(modes);
    config.travelTimeCalculator().setSeparateModes(true);
    config.scoring().getOrCreateModeParams("cargobike");
    var scenario = ScenarioUtils.createScenario(config);
    var network = scenario.getNetwork();
    var factory = network.getFactory();
    var a = factory.createNode(Id.createNodeId("a"), new Coord(0, 0));
    var b = factory.createNode(Id.createNodeId("b"), new Coord(100, 0));
    network.addNode(a);
    network.addNode(b);
    var home = Id.createLinkId("home");
    var stop = Id.createLinkId("link");
    for (var link : Set.of(factory.createLink(home, a, b), factory.createLink(stop, b, a))) {
      link.setLength(100);
      link.setAllowedModes(modes);
      link.setFreespeed(10);
      link.setCapacity(1000);
      network.addLink(link);
    }
    var day = new MicroHubTimingTest();
    var types = new CarrierVehicleTypes();
    for (var carrier : day.carriers.getCarriers().values()) {
      var scheduled = carrier.getSelectedPlan().getScheduledTours().iterator().next();
      var type = scheduled.getVehicle().getType();
      String mode = carrier == day.bike ? "cargobike" : "car";
      type.setNetworkMode(mode);
      type.setMaximumVelocity(5);
      type.getCostInformation().setCostsPerMeter(1.0).setCostsPerSecond(0.0).setFixedCost(5.0);
      types.getVehicleTypes().put(type.getId(), type);
      CarriersUtils.setCarrierMode(carrier, mode);
      var elements = scheduled.getTour().getTourElements();
      var outbound = (Tour.Leg) elements.getFirst();
      outbound.setRoute(RouteUtils.createLinkNetworkRouteImpl(home, stop));
      outbound.setExpectedTransportTime(20);
      outbound.setDepartureTime(scheduled.getDeparture());
      var inbound = (Tour.Leg) elements.getLast();
      inbound.setRoute(RouteUtils.createLinkNetworkRouteImpl(stop, home));
      inbound.setExpectedTransportTime(20);
      inbound.setDepartureTime(scheduled.getDeparture() + 20);
    }
    String xml = temp.resolve("planned.xml").toString();
    new CarrierPlanWriter(day.carriers).write(xml);
    var loaded = CarriersUtils.addOrGetCarriers(scenario);
    new CarrierPlanXmlReader(loaded, types).readFile(xml);
    var timing = new MicroHubTiming(loaded);
    var controler = new Controler(scenario);
    controler.addOverridingModule(new CarrierModule());
    controler.addOverridingModule(
        new AbstractModule() {
          @Override
          public void install() {
            bind(CarrierStrategyManager.class)
                .toInstance(CarrierControllerUtils.createDefaultCarrierStrategyManager());
            bind(CarrierScoringFunctionFactory.class).toInstance(new ScoringFunctions(network, 0));
          }
        });
    controler.getEvents().addHandler(timing);
    controler.addControlerListener(timing);
    controler.run();
    var report = new ObjectMapper().readTree(output.resolve("microhub-timing.json").toFile());
    assertThat(report.at("/groups/0/parcels").intValue()).isEqualTo(5);
    assertThat(report.at("/groups/0/lastUnload").doubleValue()).isBetween(27900.0, 29700.0);
    double charged =
        loaded.getCarriers().values().stream()
            .filter(MicroHubTiming::isFeeder)
            .mapToDouble(c -> (Double) c.getAttributes().getAttribute("costHandling"))
            .sum();
    assertThat(charged).isEqualTo(1.0);
    assertThat(report.at("/groups/0/handlingCostEur").doubleValue()).isEqualTo(charged);
  }
}
