package hagrid.core.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import hagrid.hannover.pipeline.PipelineStatistics;
import hagrid.hannover.pipeline.ScenarioSummaryWriter;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.Carriers;

class MicroHubCostTest {
  private final MicroHubTimingTest day = new MicroHubTimingTest();

  @Test
  void chargesHandlingOnlyOnceOnFeederAndIncludesItInScore() {
    var tracker = new ScoringFunctions.CarrierCostTracker();
    tracker.fixCosts = 10;
    var writer = new ScoringFunctions.CostAttributeWriter(day.first, tracker);
    writer.finish();
    writer.finish();
    assertThat(writer.getScore()).isCloseTo(-0.6, org.assertj.core.data.Offset.offset(1e-10));
    assertThat(day.first.getAttributes().getAttribute("costTotal")).isEqualTo(10.6);
    assertThat(day.first.getAttributes().getAttribute("costHandling"))
        .isEqualTo(-writer.getScore());
    var bike =
        new ScoringFunctions.CostAttributeWriter(
            day.bike, new ScoringFunctions.CarrierCostTracker());
    bike.finish();
    assertThat(bike.getScore()).isZero();
    assertThat(day.bike.getAttributes().getAttribute("costTotal")).isEqualTo(0.0);
  }

  @Test
  void invalidIterationCannotBeReportedAsSuccessful(@TempDir Path dir) throws Exception {
    var config =
        SimulationRunnerUtils.parseScenario(
            "concept=basecase,date=2025-05-13,tag=timing,maxIter=1,jspritIter=11,seed=42");
    var timing = new MicroHubTiming(day.carriers);
    day.observe(timing, 29700, 30600);
    timing.verifyAndWrite(dir, 0);
    assertThatThrownBy(() -> RunMetadataWriter.write(config, dir, null))
        .isInstanceOf(IllegalStateException.class);
    timing.reset(1);
    day.observe(timing, 29701, 30600);
    assertThatThrownBy(() -> timing.verifyAndWrite(dir, 1))
        .isInstanceOf(IllegalStateException.class);
    var mapper = new ObjectMapper();
    var json = mapper.readTree(dir.resolve("microhub-timing.json").toFile());
    assertThat(json.get("iteration").intValue()).isOne();
    assertThat(json.get("status").asText()).isEqualTo("invalid");
    assertThat(json.get("reason").asText()).contains("29701");
    assertThatThrownBy(() -> RunMetadataWriter.write(config, dir, null))
        .isInstanceOf(IllegalStateException.class);
    assertThat(dir.resolve(RunMetadataWriter.FILE_NAME)).doesNotExist();
    timing.reset(1);
    day.observe(timing, 29700, 30600);
    timing.verifyAndWrite(dir, 1);
    var metadata = mapper.readTree(RunMetadataWriter.write(config, dir, null).toFile());
    assertThat(metadata.get("status").asText()).isEqualTo("completed");
    assertThat(metadata.get("microhub_timing").asText()).isEqualTo("microhub-timing.json");
  }

  @Test
  void scenarioSummaryCountsOneDeliveryAndTwoFeeders() {
    var scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
    var deliveries = new Carriers();
    deliveries.addCarrier(day.bike);
    var supply = new Carriers();
    supply.addCarrier(day.first);
    supply.addCarrier(day.second);
    scenario.addScenarioElement("carriers", deliveries);
    scenario.addScenarioElement("supply", supply);
    var stats = PipelineStatistics.collectFrom(scenario);
    assertThat(ScenarioSummaryWriter.microHubSummary(stats))
        .contains("parcels=5", "bikes=1", "feeders=2", "hub", "parcel");
  }
}
