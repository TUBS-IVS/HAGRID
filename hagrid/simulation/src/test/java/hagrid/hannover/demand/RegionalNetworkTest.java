package hagrid.hannover.demand;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.inject.Guice;
import hagrid.core.HagridConfig;
import hagrid.core.HagridPaths;
import hagrid.hannover.HannoverPaths;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.GeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.scenario.ScenarioUtils;

class RegionalNetworkTest {
  @TempDir Path temp;

  @Test
  void preservesDirectedSupplyAccessButDropsIslandAndUnrelatedBranch() {
    var network = roads();
    RegionalNetwork.clip(network, area(), Set.of(Id.createLinkId("23")), true);
    assertThat(network.getLinks().keySet()).extracting(Object::toString)
        .containsExactlyInAnyOrder("01", "10", "12", "23", "34", "40");
    assertThat(network.getLinks().get(Id.createLinkId("23")).getLength()).isEqualTo(120);
    assertThat(network.getNodes()).hasSize(5);
  }

  @Test
  void refusesUnknownOrDisconnectedAccessAndDoesNotSilentlyMoveDepots() {
    for (String id : Set.of("missing", "67")) {
      assertThatThrownBy(() -> RegionalNetwork.clip(roads(), area(), Set.of(Id.createLinkId(id)), true))
          .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(id);
    }
    assertThatThrownBy(() -> RegionalNetwork.clip(roads(), area(), Set.of(Id.createLinkId("23")), false))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("23");
  }

  @Test
  void rejectsBadSettingsAndReadsExample() throws Exception {
    Path file = temp.resolve("scenario.json");
    for (String invalid : new String[] {"-1", "\"10\"", "null", "1e999"}) {
      Files.writeString(file, example().replace("\"roadBufferKm\": 10", "\"roadBufferKm\": " + invalid));
      assertThatThrownBy(() -> RegionalNetwork.settings(file)).isInstanceOf(IllegalArgumentException.class);
    }
    Files.writeString(file, example());
    assertThat(RegionalNetwork.settings(file).roadBufferKm()).isEqualTo(10);
  }

  @Test
  void rejectsMisspelledRoutingEvenWithValidNetwork() throws Exception {
    Path file = temp.resolve("scenario.json");
    Files.writeString(file, example().replace("{\"schemaVersion", "{\"routing\":{\"thread\":2},\"schemaVersion"));
    assertThatThrownBy(() -> RegionalNetwork.settings(file))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("thread");
  }

  private static String example() {
    return """
        {"schemaVersion":1, "network":{"roadBufferKm": 10, "bikeBufferKm":3,
          "preserveSupplyConnections":true, "reuseReducedNetwork":true, "reductionEnabled":true}}
        """;
  }

  @Test
  void keepsOnlySurvivingPartsOfMultiLinkEvents() throws Exception {
    var input = temp.resolve("changes.xml.gz");
    var output = temp.resolve("result.xml.gz");
    try (var writer = org.matsim.core.utils.io.IOUtils.getBufferedWriter(input.toString())) {
      writer.write("""
          <networkChangeEvents xmlns="http://www.matsim.org/files/dtd">
          <networkChangeEvent startTime="07:00:00"><link refId="01"/><link refId="23"/>
          <freespeed type="absolute" value="8.5"/><lanes type="scaleFactor" value="2"/></networkChangeEvent>
          <networkChangeEvent startTime="08:00:00"><link refId="23"/>
          <freespeed type="absolute" value="6"/></networkChangeEvent></networkChangeEvents>
          """);
    }
    NetworkChanges.filter(input, output, Set.of("01"));
    var events = new java.util.ArrayList<org.matsim.core.network.NetworkChangeEvent>();
    var parser = new org.matsim.core.network.io.NetworkChangeEventsParser(roads(), events);
    parser.setValidating(false);
    parser.readFile(output.toString());
    assertThat(events).hasSize(1);
    assertThat(events.getFirst().getLinks()).hasSize(1);
    assertThat(events.getFirst().getStartTime()).isEqualTo(7 * 3600);
    assertThat(events.getFirst().getFreespeedChange().getValue()).isEqualTo(8.5);
    assertThat(events.getFirst().getLanesChange().getValue()).isEqualTo(2);
  }

  private static org.locationtech.jts.geom.Geometry area() {
    return new GeometryFactory().toGeometry(new Envelope(-1, 1.5, -1, 1));
  }

  private static Network roads() {
    var net = NetworkUtils.createNetwork();
    for (int i = 0; i < 8; i++) {
      NetworkUtils.createAndAddNode(net, Id.createNodeId(i), new Coord(i, 0));
    }
    for (String id : Set.of("01", "10", "12", "23", "34", "40", "15", "51", "67", "76")) {
      var from = net.getNodes().get(Id.createNodeId(id.substring(0, 1)));
      var to = net.getNodes().get(Id.createNodeId(id.substring(1)));
      NetworkUtils.createAndAddLink(net, Id.createLinkId(id), from, to, 120, 10, 1000, 1);
    }
    return net;
  }

  @Test
  void projectsGeographicPolygonsBeforeApplyingMetricBuffer() throws Exception {
    var polygon = new GeometryFactory().toGeometry(new Envelope(9, 9.01, 52, 52.01));
    var wgs84 = org.geotools.referencing.CRS.decode("EPSG:4326", true);
    var projected = RegionalNetwork.project(polygon, wgs84);
    assertThat(projected.getEnvelopeInternal().getMinX())
        .isCloseTo(500000, org.assertj.core.data.Offset.offset(1.0));
    assertThat(projected.getEnvelopeInternal().getMinY())
        .isCloseTo(5761038.2, org.assertj.core.data.Offset.offset(1.0));
    assertThat(projected.isValid()).isTrue();
  }

  @Test
  void preparationIdentityIncludesNetworkContentAndEntryLinks() throws Exception {
    Path file = temp.resolve("input.xml");
    Files.writeString(file, "one");
    var config = new RegionalNetwork.Settings(true, 10, 3, true, true);
    var input = java.util.List.of(file);
    String key = RegionalNetwork.key(config, Set.of("a", "b"), input);
    assertThat(RegionalNetwork.key(config, Set.of("a"), input)).isNotEqualTo(key);
    Files.writeString(file, "two");
    assertThat(RegionalNetwork.key(config, Set.of("a", "b"), input)).isNotEqualTo(key);
  }

  @Test
  void doesNotPreloadStepBNetworkInStepA() throws Exception {
    var xml = temp.resolve("config.xml");
    Files.writeString(xml, """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE config SYSTEM "http://www.matsim.org/files/dtd/config_v2.dtd">
        <config><module name="network">
          <param name="inputNetworkFile" value="previous.xml"/>
          <param name="timeVariantNetwork" value="true"/>
          <param name="inputChangeEventsFile" value="stale.xml"/>
        </module></config>
        """);
    var injector = Guice.createInjector(new hagrid.hannover.HagridModule(xml.toString()));
    assertThat(injector.getInstance(Scenario.class).getNetwork().getNodes()).isEmpty();
  }

  @Test
  void networkFailureAbortsBeforeLogistics() {
    var config = new HagridConfig();
    config.setTag("MISSING_NETWORK_TEST");
    config.setSimulationDate(java.time.LocalDate.of(2025, 5, 13));
    config.paths().setNetwork(temp.resolve("missing.xml").toString());
    var injector = Guice.createInjector(b -> {
      b.bind(Scenario.class).toInstance(ScenarioUtils.createScenario(ConfigUtils.createConfig()));
      b.bind(HagridConfig.class).toInstance(config);
    });
    assertThatThrownBy(() -> injector.getInstance(NetworkProcessor.class).run())
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("network");
  }

  @Test
  void runUsesItsOwnEventsWhenReduced() throws Exception {
    var io = new HagridPaths(temp);
    io.initializeRun("TEST");
    var paths = new HannoverPaths(io);
    assertThat(paths.networkChangeEvents()).isEqualTo(paths.sharedNetworkChangeEvents());
    Files.createDirectories(io.networkOutputDir());
    Files.writeString(io.networkOutputDir().resolve("network-reduction.json"), "{}");
    assertThat(Path.of(paths.networkChangeEvents()).getParent()).isEqualTo(io.networkOutputDir());
  }
}
