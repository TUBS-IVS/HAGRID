package hagrid.hannover.pipeline;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import hagrid.core.BikeProfile;
import hagrid.core.MicroHub;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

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
      Map<String, BikeProfile> bikeProfiles,
      Map<String, HubProfile> hubProfiles,
      Map<String, Site> sites,
      Map<String, Chain> chains) {}

  public record Bicycle(
      @JsonProperty(required = true) double referenceSpeedKmh,
      @JsonProperty(required = true) boolean requireElevation) {
    public Bicycle {
      if (!Double.isFinite(referenceSpeedKmh) || referenceSpeedKmh <= 0) {
        throw new IllegalArgumentException("Invalid network.bicycle.referenceSpeedKmh");
      }
    }
  }

  public record Network(
      @JsonProperty(required = true) boolean reductionEnabled,
      @JsonProperty(required = true) double roadBufferKm,
      @JsonProperty(required = true) double bikeBufferKm,
      @JsonProperty(required = true) boolean preserveSupplyConnections,
      @JsonProperty(required = true) boolean reuseReducedNetwork,
      Map<String, Double> bikeSpeedKmh,
      @JsonInclude(JsonInclude.Include.NON_NULL) Bicycle bicycle) {
    public Network {
      if (bikeSpeedKmh != null) {
        if (bicycle != null) {
          throw new IllegalArgumentException("Choose network.bicycle or network.bikeSpeedKmh");
        }
        bikeSpeedKmh.forEach(
            (key, value) -> {
              if (!key.matches("(highway|surface):[a-z0-9_]+|incline:(up|down|flat|unknown)")
                  || value == null || !Double.isFinite(value) || value <= 0) {
                throw new IllegalArgumentException("Invalid network.bikeSpeedKmh " + key);
              }
            });
        bikeSpeedKmh = Collections.unmodifiableMap(new TreeMap<>(bikeSpeedKmh));
      }
    }

    public static String[] bikeClasses(org.matsim.api.core.v01.network.Link link) {
      var value = link.getAttributes().getAttribute("bikeClass");
      if (value instanceof String label) {
        String[] parts = label.split("\\|", -1);
        if (parts.length == 3 && !parts[0].isBlank() && !parts[1].isBlank() && !parts[2].isBlank()) {
          return parts;
        }
      }
      throw new IllegalArgumentException(
          "Missing or invalid bikeClass for link " + link.getId() + ". Run classify_links.py first.");
    }
  }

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
      String profile,
      List<String> openingHours,
      Integer maxParcelsPerDay,
      Integer handlingSeconds,
      Double handlingCostPerParcelEur,
      Integer unloadSecondsPerParcel,
      Double fixedEurPerDay,
      Integer reloadSeconds) {}

  public record HubProfile(
      List<String> openingHours,
      int maxParcelsPerDay,
      @JsonProperty(required = true) int handlingSeconds,
      @JsonProperty(required = true) double handlingCostPerParcelEur,
      Integer unloadSecondsPerParcel,
      Double fixedEurPerDay,
      Integer reloadSeconds) {}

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
      Double maxTourM,
      String bikeProfile) {}
}
