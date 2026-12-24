package hagrid.core.simulation;

import static org.assertj.core.api.Assertions.assertThat;

import hagrid.core.HagridConfig;
import hagrid.core.routing.ModeNetworks;
import hagrid.core.routing.RoutingSolutions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.matsim.api.core.v01.events.handler.PersonStuckEventHandler;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.Controler;
import org.matsim.core.network.io.MatsimNetworkReader;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.CarrierVehicleTypeReader;
import org.matsim.freight.carriers.CarrierVehicleTypeWriter;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.controller.CarrierModule;
import org.matsim.freight.carriers.events.eventhandler.CarrierServiceEndEventHandler;
import org.matsim.freight.carriers.events.eventhandler.CarrierTourEndEventHandler;

/** Exercise the Step A XML boundary, actual QSim vehicle movements and handoffs. */
public final class ConceptQSim {
  private ConceptQSim() {}

  public static void run(
      HagridConfig settings, Path dir, CarrierVehicleTypes types, Network road, Path bikes) {
    var config = ConfigUtils.createConfig();
    var modes = bikes == null ? Set.of("car") : Set.of("car", ModeNetworks.CARGO_BIKE);
    config.network().setTimeVariantNetwork(true);
    config.global().setRandomSeed(42);
    // Include the first two iterations in which the delivery replanner is eligible.
    config.controller().setFirstIteration(24);
    config.controller().setLastIteration(26);
    config.controller().setDumpDataAtEnd(false);
    var output = dir.resolve("qsim");
    config.controller().setOutputDirectory(output.toString());
    config.qsim().setEndTime(30 * 3600);
    config.qsim().setMainModes(modes);
    config.routing().setNetworkModes(modes);
    config.travelTimeCalculator().setAnalyzedModes(modes);
    config.travelTimeCalculator().setSeparateModes(true);
    if (bikes != null) config.scoring().getOrCreateModeParams(ModeNetworks.CARGO_BIKE);
    var scenario = ScenarioUtils.createScenario(config);
    var roadFile = dir.resolve("roads.xml").toString();
    new NetworkWriter(road).write(roadFile);
    new MatsimNetworkReader(scenario.getNetwork()).readFile(roadFile);
    var fleetFile = dir.resolve("fleet.xml").toString();
    new CarrierVehicleTypeWriter(types).write(fleetFile);
    var fleet = CarriersUtils.getOrAddCarrierVehicleTypes(scenario);
    new CarrierVehicleTypeReader(fleet).readFile(fleetFile);
    var loaded = CarriersUtils.addOrGetCarriers(scenario);
    for (var file :
        new String[] {
          settings.io().deliveryCarriersRouted(), settings.io().supplyCarriersRouted()
        }) {
      var stage = new Carriers();
      new CarrierPlanXmlReader(stage, fleet).readFile(file);
      stage.getCarriers().values().forEach(loaded::addCarrier);
    }
    HAGRIDScenarioBuilder.attachRoutingNetworks(scenario, bikes);
    var controler = new Controler(scenario);
    controler.addOverridingModule(new CarrierModule());
    controler.addOverridingModule(
        new HAGRIDSimulationModule(scenario, false, 100, 8, false, 100, 0));
    var stuck = new AtomicInteger();
    var services = new AtomicInteger();
    var tours = new AtomicInteger();
    controler.getEvents().addHandler((PersonStuckEventHandler) event -> stuck.incrementAndGet());
    controler
        .getEvents()
        .addHandler((CarrierServiceEndEventHandler) event -> services.incrementAndGet());
    controler.getEvents().addHandler((CarrierTourEndEventHandler) event -> tours.incrementAndGet());
    int expectedServices = 0;
    int expectedTours = 0;
    for (var carrier : loaded.getCarriers().values()) {
      assertThat(RoutingSolutions.coversAllJobs(carrier, carrier.getSelectedPlan())).isTrue();
      expectedServices += carrier.getServices().size();
      expectedTours += carrier.getSelectedPlan().getScheduledTours().size();
    }
    controler.run();
    assertThat(stuck.get()).isZero();
    assertThat(services.get()).isEqualTo(expectedServices * 3);
    assertThat(tours.get()).isEqualTo(expectedTours * 3);
    var networks = ModeNetworks.from(scenario);
    for (var carrier : loaded.getCarriers().values()) {
      networks.forMode(ModeNetworks.modeOf(carrier)).validate(carrier);
      assertThat(RoutingSolutions.coversAllJobs(carrier, carrier.getSelectedPlan())).isTrue();
      if (MicroHubTiming.isFeeder(carrier)) {
        assertThat(carrier.getAttributes().getAttribute("hadFirstReplanning")).isNull();
      }
    }
    if (bikes != null)
      assertThat(Files.isRegularFile(output.resolve("microhub-timing.json"))).isTrue();
  }
}
