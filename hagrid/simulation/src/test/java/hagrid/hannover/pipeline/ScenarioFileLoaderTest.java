package hagrid.hannover.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hagrid.core.simulation.SimulationRunnerUtils;
import hagrid.hannover.HAGRID2MATSimPipelineRunner;
import hagrid.hannover.util.Region;
import hagrid.hannover.util.SimulationBatGenerator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;

class ScenarioFileLoaderTest {
  @TempDir Path temp;

  private ScenarioFileLoader.ResolvedExperiment load(String json) throws IOException {
    Path file = temp.resolve("my scenario.json");
    Files.writeString(file, json);
    return ScenarioFileLoader.resolve(ScenarioFileLoader.read(file));
  }

  @Test
  void bicycleContribIsExplicitAndCannotStackWithManualSpeeds() throws Exception {
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    var root = mapper.readTree(ScenarioExample.read());
    var network = (com.fasterxml.jackson.databind.node.ObjectNode) root.get("network");
    var model = network.putObject("bicycle").put("referenceSpeedKmh", 15)
        .put("requireElevation", true);
    load(root.toString());
    network.putObject("bikeSpeedKmh").put("incline:up", 8);
    assertThatThrownBy(() -> load(root.toString())).hasMessageContaining("bikeSpeedKmh");
    network.remove("bikeSpeedKmh");
    model.put("referenceSpeedKmh", 0);
    assertThatThrownBy(() -> load(root.toString())).hasMessageContaining("referenceSpeedKmh");
    model.put("referenceSpeedKmh", 15).remove("requireElevation");
    assertThatThrownBy(() -> load(root.toString())).hasMessageContaining("requireElevation");
  }

  @Test
  void resolvesProfilesWithoutChangingTheLegacyScenario() throws Exception {
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    var root = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(ScenarioExample.read());
    root.putObject("bikeProfiles").putObject("city")
        .put("parcels", 40).put("payloadKg", 100).put("lengthM", 2.7).put("maxSpeedKmh", 25)
        .put("serviceSecondsPerStop", 120).put("serviceSecondsPerParcel", 0)
        .put("fixedEurPerDay", 15).put("eurPerHour", 20).put("eurPerKm", 0.04);
    var delivery = (com.fasterxml.jackson.databind.node.ObjectNode) root.at("/chains/rad_mitte/stages/1");
    delivery.put("bikeProfile", "city");
    var site = (com.fasterxml.jackson.databind.node.ObjectNode) root.at("/sites/mh_mitte");
    var profile = root.putObject("hubProfiles").putObject("small");
    for (String field : List.of("openingHours", "maxParcelsPerDay", "handlingSeconds",
        "handlingCostPerParcelEur")) {
      profile.set(field, site.remove(field));
    }
    profile.put("unloadSecondsPerParcel", 5).put("fixedEurPerDay", 30);
    site.put("profile", "small").put("maxParcelsPerDay", 90);
    var rule = load(root.toString()).scenarios().getFirst().cargoBike().rules().getFirst();
    assertThat(rule.hub().maxParcelsPerDay()).isEqualTo(90);
    assertThat(mapper.valueToTree(rule).at("/bikeProfile/payloadKg").asInt()).isEqualTo(100);
    assertThat(mapper.valueToTree(rule).at("/hub/unloadSecondsPerParcel").asInt()).isEqualTo(5);
    delivery.put("bikeProfile", "missing");
    assertThatThrownBy(() -> load(root.toString())).hasMessageContaining("bikeProfile");
    delivery.put("bikeProfile", "city");
    ((com.fasterxml.jackson.databind.node.ObjectNode) root.at("/bikeProfiles/city")).put("payloadKg", 0);
    assertThatThrownBy(() -> load(root.toString())).hasMessageContaining("payloadKg");
    assertThat(load(ScenarioExample.read()).scenarios().getFirst()
        .cargoBike().rules().getFirst().hub().maxParcelsPerDay()).isEqualTo(60);
  }

  @Test
  void sharedFleetNeedsReturnAndReloadBeforeAnotherWave() throws Exception {
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    var root = mapper.readTree(ScenarioExample.read());
    var hub = (com.fasterxml.jackson.databind.node.ObjectNode) root.at("/sites/mh_mitte");
    hub.put("reloadSeconds", 600);
    var morning = (com.fasterxml.jackson.databind.node.ObjectNode) root.at("/chains/rad_mitte/stages/1");
    morning.put("returnBy", "11:00");
    var later = root.at("/chains/rad_mitte").deepCopy();
    var feeder = (com.fasterxml.jackson.databind.node.ObjectNode) later.at("/stages/0");
    feeder.put("departAt", "10:20").put("unloadBy", "10:50").put("returnBy", "11:15");
    var delivery = (com.fasterxml.jackson.databind.node.ObjectNode) later.at("/stages/1");
    delivery.put("releaseAt", "11:10").put("returnBy", "16:00");
    ((com.fasterxml.jackson.databind.node.ObjectNode) root.at("/chains")).set("noon", later);
    ((com.fasterxml.jackson.databind.node.ArrayNode) root.at("/variants/kombiniert/activeChains"))
        .add("noon");
    assertThat(load(root.toString()).scenarios().getFirst().cargoBike().rules()).hasSize(2);
    delivery.put("releaseAt", "11:09");
    assertThatThrownBy(() -> load(root.toString())).hasMessageContaining("reloadSeconds");
  }

  @Test
  void resolvesSameChainForSingleAndPooledOperators() throws Exception {
    var configs =
        load(ScenarioExample.read()
                .replace(
                    "[\"kombiniert\"]",
                    "[\"basis\", \"white_label\", \"lastenrad\", \"kombiniert\"]"))
            .scenarios();
    assertThat(configs)
        .extracting(ScenarioConfig::getTag)
        .containsExactly("basis", "white_label", "lastenrad", "kombiniert");
    assertThat(configs.get(0).cargoBike().enabled()).isFalse();
    assertThat(configs.get(1).cargoBike().enabled()).isFalse();
    assertThat(configs.get(0).getWhiteLabel("basecase").costPerParcel()).isZero();
    assertThat(configs.get(1).getWhiteLabel("white_label").costPerParcel()).isEqualTo(0.125);
    var single = configs.get(2).cargoBike().rules();
    assertThat(single)
        .extracting(r -> r.sourceId())
        .containsExactly("dhl_hannover_anderten", "hermes_langenhagen");
    assertThat(single).extracting(r -> r.bikeCount()).containsExactly(1, 1);
    var pooled = configs.get(3);
    // ALL disables the geographic and postal-code checks. The region has 21 named municipalities.
    var expected = EnumSet.complementOf(EnumSet.of(Region.ALL));
    for (var variant : configs) {
      assertThat(Region.fromNames(List.of(variant.getFilterRegions().split(","))))
          .hasSize(21)
          .containsExactlyInAnyOrderElementsOf(expected);
    }
    assertThat(pooled.comparisonSeed()).isEqualTo(42L);
    assertThat(pooled.cargoBike().rules())
        .singleElement()
        .satisfies(
            rule -> {
              assertThat(rule.sourceId()).isEqualTo("dhl_hannover_anderten");
              assertThat(rule.operator()).isEqualTo("wl");
              assertThat(rule.providers()).containsExactlyInAnyOrder("dhl", "hermes");
              assertThat(rule.bikeCount()).isEqualTo(2);
              assertThat(rule.hub().maxParcelsPerDay()).isEqualTo(60);
              assertThat(rule.maxCustomerSnapM()).isEqualTo(50);
              assertThat(rule.releaseAt()).isEqualTo(30600);
            });
  }

  @Test
  void cityKeepsOnlyHannoverAndRejectsOutOfAreaChains() throws IOException {
    var city = ScenarioExample.read().replace("region_hannover", "stadt_hannover");
    assertThat(load(city).scenarios().getFirst().getFilterRegions()).isEqualTo("HANNOVER");
    assertThatThrownBy(() -> load(city.replace("\"Hannover\"", "\"Garbsen\"")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("municipalities");
  }

  @Test
  void rejectsMalformedFieldsReferencesAndImpossibleTransfers() throws Exception {
    String json = ScenarioExample.read();
    for (String invalid :
        List.of(
            json + "{}",
            json.replace("\"schemaVersion\": 1", "\"schemaVersion\": 1, \"schemaVersion\": 1"),
            json.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"),
            json.replace("\"mergeServices\": true", "\"mergeServices\": \"true\""),
            json.replace("\"roadBufferKm\": 10", "\"roadBufferKm\": \"10\""),
            json.replace("900,", "900.0,"),
            json.replace("900,", "901,"),
            json.replace("\"maxCustomerSnapM\": 50", "\"maxCustomerSnapM\": -1"),
            json.replace("08:30", "8:30"),
            json.replace("EPSG:25832", "EPSG:4326"),
            json.replace("\"kombiniert\"]", "\"kombiniert\",\"kombiniert\"]"),
            json.replace("\"id\": \"zustellung\"", "\"id\": \"zubringer\""),
            json.replace("\"wl\":", "\"ups\":"),
            json.replace("\"type\": \"feeder\"", "\"type\": \"tram\""),
            json.replace("maxTourM", "maxToursM"))) {
      assertThatThrownBy(() -> load(invalid)).as(invalid).hasMessageContaining("my scenario.json");
    }
    assertThatThrownBy(
            () -> load(json.replace("\"toSite\": \"mh_mitte\"", "\"toSite\": \"missing\"")))
        .hasMessageContaining("chains.rad_mitte.stages[0].toSite")
        .hasMessageContaining("missing");
  }

  @Test
  void routingDefaultsDoNotOverrideStageSettings() throws Exception {
    var original = load(ScenarioExample.read());
    assertThat(original.scenarios().getFirst().getPipelineSettings().getJspritIterations())
        .isEqualTo(8);
    assertThat(original.simulation().jspritIter()).isEqualTo(1);
    String json =
        ScenarioExample.read()
            .replace(
                "\"network\":",
                """
                "routing":{"threads":1,"jsprit":{"iterations":5,"seed":-9223372036854775808}},
                "network":
                """);
    var explicit = load(json);
    assertThat(explicit.scenarios().getFirst().getPipelineSettings().getJspritIterations())
        .isEqualTo(8);
    assertThat(explicit.simulation().jspritIter()).isEqualTo(1);
    var inherited = load(json.replaceAll("\"jspritIterations\": [18],", ""));
    var scenario = inherited.scenarios().getFirst();
    assertThat(scenario.getPipelineSettings().getJspritIterations()).isEqualTo(5);
    assertThat(inherited.simulation().jspritIter()).isEqualTo(5);
    assertThat(scenario.routing().getThreads()).isEqualTo(1);
    assertThat(scenario.routing().getJspritSeed()).isEqualTo(Long.MIN_VALUE);
    for (String invalid :
        List.of(
            json.replace("threads", "thread"),
            json.replace("\"threads\":1", "\"threads\":0"),
            json.replace("\"iterations\":5", "\"iterations\":1.5"),
            json.replace("-9223372036854775808", "9223372036854775808"))) {
      assertThatThrownBy(() -> load(invalid)).hasMessageContaining("routing");
    }
  }

  @Test
  void unknownVariantNeverStartsSweep() throws Exception {
    Path file = temp.resolve("my scenario.json");
    Files.writeString(file, ScenarioExample.read().replace("[\"kombiniert\"]", "[\"unknown\"]"));
    assertThatThrownBy(
            () -> HAGRID2MATSimPipelineRunner.main(new String[] {"--scenario", file.toString()}))
        .hasMessageContaining("unknown");
    assertThatThrownBy(() -> HAGRID2MATSimPipelineRunner.main(new String[] {"--validate-only"}))
        .hasMessageContaining("--scenario");
    assertThatThrownBy(
            () ->
                HAGRID2MATSimPipelineRunner.main(
                    new String[] {"--scenario", temp.resolve("missing.json").toString()}))
        .hasMessageContaining("missing.json");
  }

  @Test
  void unknownTypeNeverStartsBasecase() throws Exception {
    Path file = temp.resolve("my scenario.json");
    Files.writeString(
        file,
        ScenarioExample.read()
            .replace("[\"kombiniert\"]", "[\"basis\"]")
            .replace("\"feeder\"", "\"tram\""));
    assertThatThrownBy(
            () ->
                HAGRID2MATSimPipelineRunner.main(
                    new String[] {"--validate-only", "--scenario", file.toString()}))
        .hasMessageContaining("stages[0].type");
  }

  @Test
  @org.junit.jupiter.api.parallel.ResourceLock("java.lang.System.properties")
  void oneFileReachesBothStages() throws Exception {
    String path = temp.resolve("bike links.xml.gz").toString();
    String bike = System.setProperty("hagrid.network.cargobike", path);
    String saved = System.setProperty("hagrid.pipeline.root", temp.toString());
    try {
      var experiment =
          load(
              ScenarioExample.read()
                  .replace(
                      "\"network\":",
                      """
                      "routing":{"threads":1,"jsprit":{"seed":37}},
                      "network":
                      """));
      ScenarioConfig scenario = experiment.scenarios().getFirst();
      assertThat(scenario.getPipelineSettings().getJspritIterations()).isEqualTo(8);
      SimulationBatGenerator.generate(new ScenarioConfig[] {scenario}, experiment.simulation());
      String batch = Files.readString(temp.resolve("run_hagrid_sim.bat"));
      assertThat(batch)
          .contains(
              "-Dhagrid.routing.threads=1",
              "-Dhagrid.jsprit.seed=37",
              "\"-Dhagrid.network.cargobike=" + path + "\"");
      String spec =
          batch
              .lines()
              .filter(line -> line.startsWith("set \"SCENARIO_1="))
              .findFirst()
              .orElseThrow()
              .split("=", 2)[1]
              .replace("\"", "");
      assertThat(spec)
          .contains(
              "concept=white_label,date=2025-05-13,tag=kombiniert",
              "maxIter=2,jspritIter=1",
              "zoneCaching=true",
              "seed=42");
      assertThat(SimulationRunnerUtils.parseScenario(spec).getRunId())
          .isEqualTo("WHITE_LABEL_13052025_kombiniert");
    } finally {
      if (bike == null) System.clearProperty("hagrid.network.cargobike");
      else System.setProperty("hagrid.network.cargobike", bike);
      if (saved == null) {
        System.clearProperty("hagrid.pipeline.root");
      } else {
        System.setProperty("hagrid.pipeline.root", saved);
      }
    }
  }

  @Test
  void changedRulesCannotReuseOutputOrCachedPlans() throws Exception {
    var first = load(ScenarioExample.read()).scenarios().getFirst();
    var changed = load(ScenarioExample.read().replace("16000", "15999")).scenarios().getFirst();
    Path folder = temp.resolve("run");
    ScenarioRunner.reserveOutput(folder, first);
    ScenarioRunner.reserveOutput(folder, first);
    assertThatThrownBy(() -> ScenarioRunner.reserveOutput(folder, changed))
        .hasMessageContaining("run");
  }

  @Test
  @org.junit.jupiter.api.parallel.ResourceLock("java.lang.System.properties")
  void unusedBikeDataIsNotRequiredForBasecase() throws Exception {
    Path input = Files.createDirectories(temp.resolve("input/hannover"));
    Path vehicles = Files.createDirectories(input.resolve("vehicles"));
    Files.writeString(
        vehicles.resolve("HAGRID_vehicleTypes2.0.xml"),
        """
<?xml version="1.0" encoding="UTF-8"?>
<vehicleDefinitions xmlns="http://www.matsim.org/files/dtd"
  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
  xsi:schemaLocation="http://www.matsim.org/files/dtd http://www.matsim.org/files/dtd/vehicleDefinitions_v2.0.xsd">
  <vehicleType id="ct_cep_size_l"><capacity other="230"/></vehicleType>
</vehicleDefinitions>
""");
    Path roads =
        Files.createDirectories(input.resolve("network")).resolve("car_network_filtered_V2.xml.gz");
    var network = org.matsim.core.network.NetworkUtils.createNetwork();
    var factory = network.getFactory();
    var a = factory.createNode(Id.createNodeId("a"), new Coord(550000, 5800000));
    var b = factory.createNode(Id.createNodeId("b"), new Coord(550100, 5800000));
    network.addNode(a);
    network.addNode(b);
    network.addLink(factory.createLink(Id.createLinkId("ab"), a, b));
    network.addLink(factory.createLink(Id.createLinkId("ba"), b, a));
    new org.matsim.core.network.io.NetworkWriter(network).write(roads.toString());
    Path file = temp.resolve("my scenario.json");
    Files.writeString(
        file,
        ScenarioExample.read()
            .replace("[\"kombiniert\"]", "[\"basis\"]")
            .replace("\"reductionEnabled\": true", "\"reductionEnabled\": false"));
    String saved = System.setProperty("hagrid.pipeline.root", temp.toString());
    try {
      HAGRID2MATSimPipelineRunner.main(
          new String[] {"--scenario", file.toString(), "--validate-only"});
      assertThat(temp.resolve("run_hagrid_sim.bat")).doesNotExist();
      assertThat(temp.resolve("hagrid-output/BASECASE_13052025_basis")).doesNotExist();
      Path hubs = Files.createDirectories(input.resolve("hubs")).resolve("KEP-hubs_v3.csv");
      Files.writeString(
          hubs,
          """
          X;Y;Anbieter;Bezeichnung;Typ;Strasse;Postleitzahl;Ort
          550000;5800000;DHL;Depot;ZB;Street;30559;Hannover_Anderten
          """);
      Files.writeString(
          file,
          ScenarioExample.read()
              .replace("\"reductionEnabled\": true", "\"reductionEnabled\": false"));
      assertThatThrownBy(
              () ->
                  HAGRID2MATSimPipelineRunner.main(
                      new String[] {"--scenario", file.toString(), "--validate-only"}))
          .hasMessageContaining("ct_cep_bike");
      Path xml = vehicles.resolve("HAGRID_vehicleTypes2.0.xml");
      Files.writeString(
          xml,
          Files.readString(xml)
              .replace(
                  "</vehicleDefinitions>",
                  """
                  <vehicleType id="ct_cep_bike"><capacity other="23"/></vehicleType>
                  </vehicleDefinitions>
                  """));
      Path bike = roads.resolveSibling("cargobike_network_zones_MH_V3_clean.xml.gz");
      network
          .getLinks()
          .values()
          .forEach(link -> link.setAllowedModes(java.util.Set.of("cargobike")));
      new org.matsim.core.network.io.NetworkWriter(network).write(bike.toString());
      HAGRID2MATSimPipelineRunner.main(
          new String[] {"--scenario", file.toString(), "--validate-only"});
      network.removeLink(Id.createLinkId("ba"));
      new org.matsim.core.network.io.NetworkWriter(network).write(bike.toString());
      assertThatThrownBy(
              () ->
                  HAGRID2MATSimPipelineRunner.main(
                      new String[] {"--scenario", file.toString(), "--validate-only"}))
          .hasMessageContaining("no return path");
      assertThat(temp.resolve("run_hagrid_sim.bat")).doesNotExist();
    } finally {
      if (saved == null) {
        System.clearProperty("hagrid.pipeline.root");
      } else {
        System.setProperty("hagrid.pipeline.root", saved);
      }
    }
  }
}
