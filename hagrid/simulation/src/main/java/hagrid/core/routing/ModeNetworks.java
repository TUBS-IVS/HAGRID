package hagrid.core.routing;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiFunction;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.algorithms.TransportModeNetworkFilter;
import org.matsim.core.network.io.MatsimNetworkReader;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;
import org.matsim.utils.objectattributes.attributable.AttributesUtils;

/** Run-local modal graphs with the same directed link IDs as the shared QSim network. */
public final class ModeNetworks {
  public static final String CARGO_BIKE = "cargobike";
  private static final String CAR = TransportMode.car;
  private static final String KEY = "modeNetworks";
  private final Network simulation;
  private final ModeRoutingContext car;
  private final ModeRoutingContext bike;

  private ModeNetworks(Network simulation, ModeRoutingContext car, ModeRoutingContext bike) {
    this.simulation = simulation;
    this.car = car;
    this.bike = bike;
  }

  public static ModeNetworks from(Scenario scenario) {
    if (scenario.getScenarioElement(KEY) instanceof ModeNetworks networks) return networks;
    throw new IllegalStateException("Routing networks have not been prepared");
  }

  public Network simulationNetwork() {
    return simulation;
  }

  public ModeRoutingContext forMode(String mode) {
    if (CAR.equals(mode)) return car;
    if (CARGO_BIKE.equals(mode) && bike != null) return bike;
    throw new IllegalArgumentException("No routing network for mode " + mode);
  }

  public static String modeOf(Carrier carrier) {
    var mode = CarriersUtils.getCarrierMode(carrier);
    var vehicles = carrier.getCarrierCapabilities().getCarrierVehicles().values();
    if ((!CAR.equals(mode) && !CARGO_BIKE.equals(mode)) || vehicles.isEmpty()) {
      throw new IllegalArgumentException(
          "Invalid fleet for carrier " + carrier.getId() + ": " + mode);
    }
    for (var vehicle : vehicles) {
      var type = vehicle.getType();
      var vehicleMode = type.hasNetworkMode() ? type.getNetworkMode() : CAR;
      if (!mode.equals(vehicleMode)) {
        throw new IllegalArgumentException(
            "Carrier "
                + carrier.getId()
                + " uses "
                + mode
                + " but vehicle "
                + vehicle.getId()
                + " uses "
                + vehicleMode);
      }
    }
    return mode;
  }

  /** A null bike path means this run does not use a bike network. */
  public static ModeNetworks planning(
      Scenario scenario,
      Network roads,
      Network services,
      Path bikePath,
      BiFunction<Network, CarrierVehicleTypes, VRPTransportCosts> costFactory) {
    return planningOnNetworks(
        scenario, roads, services, bikePath == null ? null : readBikes(bikePath), costFactory);
  }

  /** Accept a prepared bike graph so a regional run need not load the source twice. */
  public static ModeNetworks planningOnNetworks(
      Scenario scenario,
      Network roads,
      Network services,
      Network bikes,
      BiFunction<Network, CarrierVehicleTypes, VRPTransportCosts> costFactory) {
    var simulation = scenario.getNetwork();
    Network carGraph = roads;
    ModeRoutingContext bike = null;
    if (bikes != null) {
      if (roads == simulation) {
        carGraph = filter(scenario, CAR);
        if (services == roads) services = carGraph;
      }
      merge(simulation, bikes);
      bike = context(scenario, CARGO_BIKE, bikes, bikes, costFactory);
    }
    var car = context(scenario, CAR, carGraph, services, costFactory);
    var result = new ModeNetworks(simulation, car, bike);
    scenario.addScenarioElement(KEY, result);
    return result;
  }

  private static ModeRoutingContext context(
      Scenario scenario,
      String mode,
      Network network,
      Network services,
      BiFunction<Network, CarrierVehicleTypes, VRPTransportCosts> factory) {
    return new ModeRoutingContext(
        mode,
        network,
        services.getLinks(),
        () -> {
          var types = CarriersUtils.getCarrierVehicleTypes(scenario);
          var fleet = new CarrierVehicleTypes();
          for (var type : types.getVehicleTypes().values()) {
            if (mode.equals(type.hasNetworkMode() ? type.getNetworkMode() : CAR)) {
              fleet.getVehicleTypes().put(type.getId(), type);
            }
          }
          return factory.apply(network, fleet);
        });
  }

  private static Network filter(Scenario scenario, String mode) {
    var filtered = NetworkUtils.createNetwork(scenario.getConfig().network());
    new TransportModeNetworkFilter(scenario.getNetwork()).filter(filtered, Set.of(mode));
    return filtered;
  }

  public static Network readBikes(Path path) {
    if (!Files.isRegularFile(path)) {
      throw new IllegalStateException("Missing bike network for cargo bike carriers: " + path);
    }
    var source = NetworkUtils.createNetwork();
    new MatsimNetworkReader(source).readFile(path.toAbsolutePath().toString());
    if (source.getLinks().values().stream()
        .allMatch(link -> link.getAllowedModes().equals(Set.of(CARGO_BIKE)))) {
      return source;
    }
    var bikes = NetworkUtils.createNetwork();
    new TransportModeNetworkFilter(source).filter(bikes, Set.of(CARGO_BIKE));
    if (bikes.getLinks().isEmpty()) {
      throw new IllegalArgumentException("No cargobike links in " + path);
    }
    return bikes;
  }

  /** Copy onto QSim nodes so adding a cycle track cannot alter the routing graphs' adjacency. */
  private static void merge(Network simulation, Network bikes) {
    if (simulation.getCapacityPeriod() != bikes.getCapacityPeriod()) {
      throw new IllegalArgumentException("Incompatible network capacity periods");
    }
    var factory = simulation.getFactory();
    for (var node : bikes.getNodes().values()) {
      var existing = simulation.getNodes().get(node.getId());
      if (existing == null) {
        var copy = factory.createNode(node.getId(), node.getCoord());
        AttributesUtils.copyAttributesFromTo(node, copy);
        simulation.addNode(copy);
      } else if (!existing.getCoord().equals(node.getCoord())) {
        throw new IllegalArgumentException("Conflicting node coordinates: " + node.getId());
      }
    }
    for (var link : bikes.getLinks().values()) {
      var existing = simulation.getLinks().get(link.getId());
      if (existing != null) {
        checkSharedLink(existing, link);
        var modes = new HashSet<>(existing.getAllowedModes());
        modes.add(CARGO_BIKE);
        existing.setAllowedModes(modes);
      } else {
        var copy =
            NetworkUtils.createAndAddLink(
                simulation,
                link.getId(),
                simulation.getNodes().get(link.getFromNode().getId()),
                simulation.getNodes().get(link.getToNode().getId()),
                link.getLength(),
                link.getFreespeed(),
                link.getCapacity(),
                link.getNumberOfLanes());
        copy.setAllowedModes(Set.of(CARGO_BIKE));
        AttributesUtils.copyAttributesFromTo(link, copy);
      }
    }
  }

  private static void checkSharedLink(Link road, Link bike) {
    if (!road.getFromNode().getId().equals(bike.getFromNode().getId())
        || !road.getToNode().getId().equals(bike.getToNode().getId())
        || road.getLength() != bike.getLength()
        || road.getFreespeed() != bike.getFreespeed()
        || road.getCapacity() != bike.getCapacity()
        || road.getNumberOfLanes() != bike.getNumberOfLanes()) {
      throw new IllegalArgumentException("Conflicting directed link: " + road.getId());
    }
    bike.getAttributes()
        .getAsMap()
        .forEach(
            (key, value) -> {
              Object current = road.getAttributes().getAttribute(key);
              if (current != null && !current.equals(value)) {
                throw new IllegalArgumentException(
                    "Conflicting " + key + " on link " + road.getId());
              }
            });
  }
}
