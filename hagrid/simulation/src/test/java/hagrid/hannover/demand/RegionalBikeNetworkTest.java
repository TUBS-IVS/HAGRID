package hagrid.hannover.demand;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleTypeImpl;
import hagrid.core.HagridConfig;
import hagrid.core.MicroHub;
import hagrid.core.MicroHubRule;
import hagrid.core.routing.ModeNetworks;
import hagrid.hannover.BicycleSpeeds;
import hagrid.hannover.HannoverPaths;
import hagrid.hannover.pipeline.ScenarioExample;
import hagrid.hannover.pipeline.ScenarioFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class RegionalBikeNetworkTest {
  private final Network network = NetworkUtils.createNetwork();

  private void link(String id, int from, int to) {
    var factory = network.getFactory();
    for (int x : List.of(from, to)) {
      var key = Id.createNodeId(x);
      if (!network.getNodes().containsKey(key)) {
        network.addNode(factory.createNode(key, new Coord(x, 0)));
      }
    }
    var edge =
        factory.createLink(
            Id.createLinkId(id),
            network.getNodes().get(Id.createNodeId(from)),
            network.getNodes().get(Id.createNodeId(to)));
    edge.setLength(Math.abs(from - to));
    edge.setFreespeed(5);
    edge.setAllowedModes(Set.of("cargobike"));
    network.addLink(edge);
  }

  private static MicroHubRule rule(String id, int x) {
    var entrance = new MicroHub.Access(id, null);
    var hub = new MicroHub(id, x, 0, entrance, entrance, 0, 5000, 5, 10, 0);
    return new MicroHubRule(
        id,
        1,
        hub,
        "dhl",
        "depot",
        Set.of("dhl"),
        Set.of("Hannover"),
        Set.of("B2C"),
        Set.of("home"),
        10,
        5,
        "60_m",
        1,
        1,
        100,
        200,
        400,
        300,
        2400,
        150,
        1400);
  }

  @Test
  void addingElevationKeepsTheSameCustomerAccessInBothDirectionsInLinden() {
    link("out", 1, 2);
    link("back", 2, 1);
    var a = network.getNodes().get(Id.createNodeId(1));
    var b = network.getNodes().get(Id.createNodeId(2));
    var customer = new Coord(548387.051, 5803052.965);
    a.setCoord(new Coord(548395.525, 5803068.757));
    b.setCoord(new Coord(548382.039, 5803045.186));
    var links = network.getLinks().values();
    var horizontal = links.stream().map(link -> BikeAccess.distance(link, customer)).toList();

    a.setCoord(new Coord(548395.525, 5803068.757, 52.56));
    b.setCoord(new Coord(548382.039, 5803045.186, 52.72));
    assertThat(links.stream().map(link -> BikeAccess.distance(link, customer)).toList())
        .isEqualTo(horizontal);
  }

  @Test
  void profileUsesRoadSpeedAndTheMostRestrictiveAvailableSurfaceAndGradeCap() {
    link("home", 0, 10);
    link("back", 10, 0);
    var link = network.getLinks().get(Id.createLinkId("home"));
    link.getAttributes().putAttribute("bikeClass", "path|gravel|up");
    var back = network.getLinks().get(Id.createLinkId("back"));
    back.getAttributes().putAttribute("bikeClass", "residential|unknown|unknown");
    RegionalBikeNetwork.applySpeeds(network,
        java.util.Map.of("highway:path", 16.0, "surface:gravel", 12.0, "incline:up", 9.0));
    assertThat(link.getFreespeed()).isEqualTo(2.5);
    assertThat(back.getFreespeed()).isEqualTo(5.0);
    back.getAttributes().removeAttribute("bikeClass");
    assertThatThrownBy(() -> RegionalBikeNetwork.applySpeeds(network,
        java.util.Map.of("surface:gravel", 12.0))).hasMessageContaining("bikeClass");
  }

  @Test
  void reconnectsBothDirectionsOfAnIslandInsideTheBufferUsingOnlyRealLinks() {
    link("home", 0, 10);
    link("back", 10, 0);
    link("near", 210, 220);
    link("island-return", 220, 210);
    link("out", 10, 1300);
    link("out-middle", 1300, 1500);
    link("out-end", 1500, 210);
    link("in", 220, 1800);
    link("in-middle", 1800, 1900);
    link("in-end", 1900, 0);
    link("outside", 2000, 2400);
    RegionalBikeNetwork.clip(network, List.of(rule("home", 0)), 100);
    assertThat(network.getLinks().keySet())
        .extracting(Object::toString)
        .contains("out-middle", "in-middle", "near")
        .doesNotContain("outside");
    assertThat(network.getLinks()).hasSize(10);
  }

  @Test
  void failsBeforeMutatingTheNetworkWhenARequiredReturnPathIsMissing() {
    link("home", 0, 10);
    link("back", 10, 0);
    link("one-way", 10, 30);
    link("outside", 1250, 1400);
    assertThatThrownBy(() -> RegionalBikeNetwork.clip(network, List.of(rule("home", 0)), 100))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("return");
    assertThat(network.getLinks()).hasSize(4);
  }

  @Test
  void unionKeepsFeasibleDetoursAndTheConfiguredBufferAtBothSites() {
    link("west", 0, 25);
    link("out", 25, 500);
    link("detour", 500, 600);
    link("back", 600, 0);
    link("east", 10000, 10010);
    link("east-return", 10010, 10000);
    link("west-to-east", 600, 5000);
    link("across", 5000, 6000);
    link("to-east", 6000, 10000);
    link("east-to-west", 10000, 0);
    link("to-edge", 10010, 10250);
    link("edge", 10250, 10270);
    link("from-edge", 10270, 10000);
    link("outside", 10251, 10271);
    var rules = List.of(rule("west", 0), rule("east", 10000));
    RegionalBikeNetwork.clip(network, rules, 100);
    assertThat(network.getLinks().keySet())
        .extracting(Object::toString)
        .containsExactlyInAnyOrder(
            "west", "out", "detour", "back", "east", "east-return", "edge", "west-to-east",
            "across", "to-east", "east-to-west", "to-edge", "from-edge");
    assertThat(network.getNodes()).doesNotContainKey(Id.createNodeId(10271));
    var home = network.getLinks().get(Id.createLinkId("west"));
    var trip =
        new BikeAccess.Reach(home, 5, 1400).trip(network.getLinks().get(Id.createLinkId("detour")));
    assertThat(trip.metres()).isEqualTo(1200);
  }

  @Test
  void appliesContribOnceWithNeutralUnknownSurfacesAndPreservedLinkCaps(@TempDir Path temp) {
    link("gravel", 0, 100);
    link("unknown", 100, 0);
    link("cycleway", 100, 150);
    link("limited", 150, 100);
    var gravel = network.getLinks().get(Id.createLinkId("gravel"));
    var unknown = network.getLinks().get(Id.createLinkId("unknown"));
    var cycleway = network.getLinks().get(Id.createLinkId("cycleway"));
    var limited = network.getLinks().get(Id.createLinkId("limited"));
    gravel.getAttributes().putAttribute("bikeClass", "path|gravel|unknown");
    unknown.getAttributes().putAttribute("bikeClass", "path|unknown|up");
    cycleway.getAttributes().putAttribute("type", "cycleway");
    cycleway.getAttributes().putAttribute("surface", "gravel");
    cycleway.getAttributes().putAttribute("bicycleInfrastructureSpeedFactor", 0.8);
    limited.getAttributes().putAttribute("type", "residential");
    limited.setFreespeed(2);
    var options = new ScenarioFile.Bicycle(18, false);
    BicycleSpeeds.validate(network, options);
    assertThat(gravel.getFreespeed()).isEqualTo(5);
    BicycleSpeeds.apply(network, options);
    assertThat(gravel.getFreespeed()).isEqualTo(3.5);
    assertThat(unknown.getFreespeed()).isEqualTo(5);
    assertThat(cycleway.getFreespeed()).isEqualTo(4);
    assertThat(limited.getFreespeed()).isEqualTo(2);
    var saved = temp.resolve("prepared.xml.gz");
    new NetworkWriter(network).write(saved.toString());
    assertThatThrownBy(() -> BicycleSpeeds.apply(ModeNetworks.readBikes(saved), options))
        .hasMessageContaining("already applied");
  }

  @Test
  void rejectsUnclassifiedNetworkOrInvalidInfrastructure() {
    link("bare", 0, 100);
    var options = new ScenarioFile.Bicycle(18, false);
    assertThatThrownBy(() -> BicycleSpeeds.apply(network, options))
        .hasMessageContaining("bare").hasMessageContaining("classify_links.py");
    var attrs = network.getLinks().get(Id.createLinkId("bare")).getAttributes();
    attrs.putAttribute("type", "path");
    attrs.putAttribute("bicycleInfrastructureSpeedFactor", -1.0);
    assertThatThrownBy(() -> BicycleSpeeds.apply(network, options))
        .hasMessageContaining("factor").hasMessageContaining("bare");
  }

  @Test
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void bicycleTimesReachAllocationFreightAndThePreparedSimulationNetwork(@TempDir Path temp)
      throws Exception {
    var source = temp.resolve("source.xml");
    String root = System.setProperty("hagrid.pipeline.root", temp.toString());
    String override = System.setProperty("hagrid.network.cargobike", source.toString());
    try {
      link("home", 0, 10);
      link("climb", 10, 100);
      link("stop", 100, 110);
      link("back", 110, 0);
      for (var edge : network.getLinks().values()) {
        edge.getAttributes().putAttribute("bikeClass", "path|asphalt|unknown");
      }
      var json = (ObjectNode) new ObjectMapper().readTree(ScenarioExample.read());
      ((ObjectNode) json.get("network")).put("reductionEnabled", false)
          .putObject("bicycle").put("referenceSpeedKmh", 18).put("requireElevation", true);
      var config = new HagridConfig();
      config.setConcept("basecase");
      config.setSimulationDate(LocalDate.of(2025, 5, 13));
      config.network().setScenarioFile(Files.writeString(temp.resolve("scenario.json"), json.toString()));
      var paths = new HannoverPaths(config.io());
      paths.createOutputDirectories();
      new NetworkWriter(network).write(source.toString());
      assertThatThrownBy(() -> RegionalBikeNetwork.prepare(config)).hasMessageContaining("elevation");
      for (var node : network.getNodes().values()) {
        double x = node.getCoord().getX();
        node.setCoord(new Coord(x, 0, x < 100 ? 50 : 54.5));
      }
      new NetworkWriter(network).write(source.toString());
      var graph = RegionalBikeNetwork.prepare(config);
      var climb = graph.getLinks().get(Id.createLinkId("climb"));
      assertThat(climb.getFreespeed()).isEqualTo(3.75);
      assertThat(BikeAccess.distance(climb, new Coord(50, 3))).isEqualTo(3);
      var home = graph.getLinks().get(Id.createLinkId("home"));
      var stop = graph.getLinks().get(Id.createLinkId("stop"));
      var trip = new BikeAccess.Reach(home, 5, 1000).trip(stop);
      assertThat(trip.outward().seconds()).isEqualTo(26);
      assertThat(trip.back().seconds()).isEqualTo(24);
      var fleet = new CarrierVehicleTypes();
      var type = VehicleUtils.createVehicleType(Id.create("cycle", VehicleType.class));
      type.setNetworkMode("cargobike");
      type.setMaximumVelocity(5);
      type.getCostInformation().setFixedCost(0.0).setCostsPerMeter(1.0).setCostsPerSecond(0.0);
      fleet.getVehicleTypes().put(type.getId(), type);
      var vehicle = VehicleImpl.Builder.newInstance("cycle").setStartLocation(Location.newInstance("home"))
          .setType(VehicleTypeImpl.Builder.newInstance("cycle").setMaxVelocity(5).build()).build();
      var costs = CarrierRouter.createNetworkCosts(graph, fleet);
      assertThat(costs.getTransportTime(Location.newInstance("home"), Location.newInstance("stop"),
          0, null, vehicle)).isEqualTo(26);
      var saved = ModeNetworks.readBikes(Path.of(paths.cargobikeNetworkFile()));
      assertThat(saved.getLinks().get(climb.getId()).getFreespeed()).isEqualTo(3.75);
      assertThat(saved.getLinks().get(climb.getId()).getToNode().getCoord().getZ()).isEqualTo(54.5);
      Files.writeString(config.io().runDir().resolve("scenario.json"), json.toString());
      Files.delete(paths.runBikeNetwork());
      assertThatThrownBy(paths::cargobikeNetworkFile).hasMessageContaining("cargobike_network");
    } finally {
      if (root == null) System.clearProperty("hagrid.pipeline.root");
      else System.setProperty("hagrid.pipeline.root", root);
      if (override == null) System.clearProperty("hagrid.network.cargobike");
      else System.setProperty("hagrid.network.cargobike", override);
    }
  }

  @Test
  @ResourceLock(Resources.SYSTEM_PROPERTIES)
  void stepBUsesThePreparedNetworkEvenWhenTheSourceChanges(@TempDir Path temp) throws Exception {
    var source = temp.resolve("source.xml");
    String root = System.setProperty("hagrid.pipeline.root", temp.toString());
    String override = System.setProperty("hagrid.network.cargobike", source.toString());
    try {
      link("hub", 0, 10);
      link("back", 10, 0);
      link("near", 5900, 5910);
      link("near-out", 10, 5900);
      link("near-back", 5910, 0);
      link("far", 7000, 7010);
      new NetworkWriter(network).write(source.toString());
      String json = ScenarioExample.read().replace("550000", "5").replace("5800000", "0");
      var config = new HagridConfig();
      config.setConcept("basecase");
      config.setSimulationDate(LocalDate.of(2025, 5, 13));
      config.network().setScenarioFile(Files.writeString(temp.resolve("scenario.json"), json));
      var paths = new HannoverPaths(config.io());
      paths.createOutputDirectories();
      var prepared = RegionalBikeNetwork.prepare(config);
      assertThat(prepared.getLinks()).hasSize(5);
      assertThat(prepared.getLinks()).containsKey(Id.createLinkId("near"));
      assertThat(paths.cargobikeNetworkFile()).isNotEqualTo(source.toString());
      assertThat(ModeNetworks.readBikes(source).getLinks()).hasSize(6);
      new NetworkWriter(NetworkUtils.createNetwork()).write(source.toString());
      assertThatThrownBy(() -> RegionalBikeNetwork.prepare(config))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("Empty cargo bike network");
      var reread = ModeNetworks.readBikes(Path.of(paths.cargobikeNetworkFile()));
      assertThat(reread.getLinks().keySet()).isEqualTo(prepared.getLinks().keySet());
    } finally {
      if (root == null) System.clearProperty("hagrid.pipeline.root");
      else System.setProperty("hagrid.pipeline.root", root);
      if (override == null) System.clearProperty("hagrid.network.cargobike");
      else System.setProperty("hagrid.network.cargobike", override);
    }
  }
}
