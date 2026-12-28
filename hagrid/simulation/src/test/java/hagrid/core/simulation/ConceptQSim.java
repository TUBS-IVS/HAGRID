package hagrid.core.simulation;

import static org.assertj.core.api.Assertions.assertThat;

import hagrid.core.HagridConfig;
import hagrid.core.Overtime;
import hagrid.core.routing.ModeNetworks;
import hagrid.core.routing.RoutingSolutions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.matsim.api.core.v01.Id;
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
import org.matsim.freight.carriers.events.eventhandler.CarrierTourStartEventHandler;
import org.matsim.vehicles.Vehicle;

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
    var allocation = settings.io().summaryDir().resolve("microhub-allocation.json");
    if (Files.isRegularFile(allocation)) {
      try {
        scenario.addScenarioElement("parcelLedger", new ParcelLedger(scenario, allocation, settings.recovery()));
      } catch (java.io.IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
    }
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
    var starts = new HashMap<Id<Vehicle>, Double>();
    var observed = new HashMap<String, Map<String, Double>>();
    if (settings.overtime() != null) {
      controler.getEvents().addHandler(
          (CarrierTourStartEventHandler)
              event -> starts.put(event.getVehicleId(), event.getTime()));
      controler.getEvents().addHandler((CarrierTourEndEventHandler) event -> {
        double seconds = event.getTime() - starts.remove(event.getVehicleId());
        observed.computeIfAbsent(event.getCarrierId().toString(), key -> new HashMap<>())
            .put(event.getVehicleId().toString(), seconds);
      });
      controler.addControlerListener(
          (org.matsim.core.controler.listener.IterationStartsListener) event -> observed.clear());
    }
    int expectedServices = 0;
    int expectedTours = 0;
    for (var carrier : loaded.getCarriers().values()) {
      assertThat(RoutingSolutions.coversAllJobs(carrier, carrier.getSelectedPlan())).isTrue();
      expectedServices += carrier.getServices().size();
      expectedTours += carrier.getSelectedPlan().getScheduledTours().size();
    }
    controler.run();
    assertThat(stuck.get()).isZero();
    if (settings.recovery() == null) assertThat(services.get()).isEqualTo(expectedServices * 3);
    else assertThat(services.get()).isGreaterThanOrEqualTo(expectedServices * 3);
    assertThat(tours.get()).isEqualTo(expectedTours * 3);
    if (settings.overtime() != null) {
      int priced = 0;
      for (var carrier : loaded.getCarriers().values()) {
        var schedule = Overtime.forCarrier(carrier);
        if (schedule.types().isEmpty()) continue;
        priced++;
        double seconds = 0;
        var expected = new HashMap<String, Double>();
        var durations = observed.get(carrier.getId().toString());
        assertThat(durations).hasSize(carrier.getSelectedPlan().getScheduledTours().size());
        for (var entry : durations.entrySet()) {
          String id = entry.getKey();
          String template = id.substring(("freight_" + carrier.getId() + "_veh_").length(),
              id.lastIndexOf('_'));
          var type = carrier.getCarrierCapabilities().getCarrierVehicles()
              .get(Id.createVehicleId(template)).getType();
          var rule = schedule.rule(type.getId().toString());
          double duration = entry.getValue();
          seconds += Math.max(0, duration - rule.regularSeconds());
          expected.put(id, rule.premium(duration, type.getCostInformation().getCostsPerSecond()));
        }
        assertThat(carrier.getAttributes().getAttribute("overtimeSeconds")).isEqualTo(seconds);
        assertThat(carrier.getAttributes().getAttribute("costOvertime"))
            .isEqualTo(expected.values().stream().mapToDouble(Double::doubleValue).sum());
        assertThat(carrier.getAttributes().getAttribute("overtimeByVehicle"))
            .isEqualTo(Overtime.encodeCosts(expected));
      }
      assertThat(priced).isPositive();
    }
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
