import hagrid.hannover.HAGRID;
import hagrid.hannover.pipeline.ScenarioConfig;
import hagrid.hannover.util.Region;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.stream.Collectors;

/** Fixed Step A workload for comparing the full and reduced networks in separate pipeline roots. */
public class RegionRun {
  public static void main(String[] args) throws Exception {
    if (args.length != 0) {
      throw new IllegalArgumentException("Select the network via -Dhagrid.network.scenario=<file>");
    }
    String regions = Arrays.stream(Region.values())
        .filter(region -> region != Region.ALL)
        .map(Enum::name)
        .collect(Collectors.joining(","));
    var config = ScenarioConfig.builder()
        .whiteLabel(false)
        .dates(LocalDate.of(2025, 5, 13))
        .tag("NETAB")
        .filterRegions(regions)
        .vehicleSizes("160_l")
        .providerTimeShift("amazon", 1)
        .applyServiceSimplifier(true)
        .runRouting(true)
        .enableCaching(false)
        .jspritIterations(8)
        .build();
    HAGRID.run(config);
  }
}
