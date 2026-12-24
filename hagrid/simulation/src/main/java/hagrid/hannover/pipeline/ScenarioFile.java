package hagrid.hannover.pipeline;

import com.fasterxml.jackson.annotation.JsonProperty;
import hagrid.core.MicroHub;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** The source and its versioned JSON document. All time fields use local HH:mm. */
public record ScenarioFile(Path path, Document document) {
  public record Document(
      int schemaVersion,
      Network network,
      Routing routing,
      Run run,
      Map<String, Variant> variants,
      WhiteLabel whiteLabel,
      VanDelivery vanDelivery,
      Map<String, Site> sites,
      Map<String, Chain> chains) {}

  public record Network(
      @JsonProperty(required = true) boolean reductionEnabled,
      @JsonProperty(required = true) double roadBufferKm,
      @JsonProperty(required = true) double bikeBufferKm,
      @JsonProperty(required = true) boolean preserveSupplyConnections,
      @JsonProperty(required = true) boolean reuseReducedNetwork) {}

  public record Routing(Integer threads, Jsprit jsprit) {}

  public record Jsprit(Integer iterations, Long seed) {}

  public record Run(
      List<String> activeVariants,
      String date,
      String area,
      Long comparisonSeed,
      Planning planning,
      Simulation simulation) {}

  public record Planning(Integer jspritIterations, Boolean routingCache, Boolean mergeServices) {}

  public record Simulation(
      Integer maxIterations,
      Integer jspritIterations,
      Boolean zoneCaching,
      Boolean writeDashboard) {}

  public record Variant(
      @JsonProperty(required = true) boolean whiteLabel, List<String> activeChains) {}

  public record WhiteLabel(
      List<String> providers, String transshipmentHubId, Double costPerParcelEur) {}

  public record VanDelivery(
      String vehicleSize, List<Integer> dispatchHours, List<String> customerWindow) {}

  public record Site(
      String type,
      Location location,
      Access access,
      List<String> openingHours,
      int maxParcelsPerDay,
      @JsonProperty(required = true) int handlingSeconds,
      @JsonProperty(required = true) double handlingCostPerParcelEur) {}

  public record Location(
      String crs,
      @JsonProperty(required = true) double x,
      @JsonProperty(required = true) double y) {}

  public record Access(MicroHub.Access car, MicroHub.Access cargobike) {}

  public record Chain(
      @JsonProperty(required = true) int priority,
      Eligibility eligibility,
      Map<String, Operator> byOperator,
      List<Stage> stages,
      String fallback) {}

  public record Eligibility(
      List<String> providers,
      List<String> municipalities,
      List<String> segments,
      List<String> stopTypes,
      double maxParcelKg,
      Double maxCustomerSnapM) {}

  public record Operator(String sourceId, Map<String, Integer> vehicleCounts) {}

  public record Stage(
      String id,
      String type,
      String mode,
      String vehicleSize,
      String toSite,
      String departAt,
      String unloadBy,
      String returnBy,
      String releaseAt,
      Double maxOneWayM,
      Double maxTourM) {}
}
