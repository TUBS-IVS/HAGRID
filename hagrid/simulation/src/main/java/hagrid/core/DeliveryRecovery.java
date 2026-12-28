package hagrid.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import hagrid.core.util.Delivery;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;

/** One opt-in rule for failed home deliveries. Capacity is per physical shop per day. */
public record DeliveryRecovery(
    String action,
    @JsonProperty(required = true) double absenceProbability,
    @JsonProperty(required = true) double retryAbsenceProbability,
    @JsonProperty(required = true) int retryDelaySeconds,
    @JsonProperty(required = true) int maxDetourSeconds,
    @JsonProperty(required = true) int maxStops,
    @JsonProperty(required = true) int serviceSeconds,
    Map<String, Shop> shops,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    Integer maxShopDistanceM,
    @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, ProviderRule> providerRules) {

  public DeliveryRecovery(String action, double absenceProbability, double retryAbsenceProbability,
      int retryDelaySeconds, int maxDetourSeconds, int maxStops, int serviceSeconds,
      Map<String, Shop> shops, Integer maxShopDistanceM) {
    this(action, absenceProbability, retryAbsenceProbability, retryDelaySeconds, maxDetourSeconds,
        maxStops, serviceSeconds, shops, maxShopDistanceM, null);
  }

  /** Contracts refer to the original provider, including parcels on a pooled vehicle. */
  public record ProviderRule(
      List<String> shops,
      @JsonProperty(required = true) boolean allowFallback,
      @JsonProperty(required = true) int minAdditionalParcels,
      @JsonProperty(required = true) int maxShopDistanceM,
      @JsonProperty(required = true) int maxDetourSeconds,
      @JsonProperty(required = true) int reserveSeconds,
      @JsonProperty(required = true) int serviceSeconds,
      @JsonProperty(required = true) int secondsPerParcel,
      @JsonInclude(JsonInclude.Include.NON_NULL) Double absenceProbability) {
    public ProviderRule {
      if (shops == null || shops.stream().distinct().count() != shops.size()
          || minAdditionalParcels < 1 || maxShopDistanceM < 1 || maxDetourSeconds < 1
          || reserveSeconds < 0 || serviceSeconds < 1 || secondsPerParcel < 0
          || (absenceProbability != null && !(absenceProbability >= 0 && absenceProbability <= 1))) {
        throw new IllegalArgumentException("Invalid provider shop rule");
      }
      shops = List.copyOf(shops);
    }
  }

  public DeliveryRecovery(String action, double absenceProbability, double retryAbsenceProbability,
      int retryDelaySeconds, int maxDetourSeconds, int maxStops, int serviceSeconds,
      Map<String, Shop> shops) {
    this(action, absenceProbability, retryAbsenceProbability, retryDelaySeconds, maxDetourSeconds,
        maxStops, serviceSeconds, shops, null);
  }

  public record Shop(
      Map<String, String> links,
      @JsonProperty(required = true) int opensAt,
      int closesAt,
      int capacityParcels,
      @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, Integer> walkingMetres) {
    public Shop(Map<String, String> links, int opensAt, int closesAt, int capacityParcels) {
      this(links, opensAt, closesAt, capacityParcels, null);
    }

    public Shop {
      if (links == null || links.isEmpty() || opensAt < 0 || closesAt <= opensAt
          || closesAt > 86400 || capacityParcels < 1) {
        throw new IllegalArgumentException("Invalid shop capacity, hours or access");
      }
      links.forEach((mode, link) -> {
        if (!("car".equals(mode) || "cargobike".equals(mode)) || link.isBlank()) {
          throw new IllegalArgumentException("Invalid shop link " + link + " for " + mode);
        }
      });
      links = Map.copyOf(links);
      if (walkingMetres != null) {
        walkingMetres.forEach((address, distance) -> {
          if (address.isBlank() || distance < 0) {
            throw new IllegalArgumentException("Invalid walking distance at " + address);
          }
        });
        walkingMetres = Map.copyOf(walkingMetres);
      }
    }
  }

  public DeliveryRecovery {
    shops = shops == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(shops));
    if (providerRules != null) {
      if (!"shop".equals(action) || providerRules.isEmpty() || maxStops > 2
          || maxShopDistanceM != null) {
        throw new IllegalArgumentException("Use one or two stops and a walking limit per provider");
      }
      providerRules = Map.copyOf(providerRules);
      for (var entry : providerRules.entrySet()) {
        if (entry.getKey().isBlank()) throw new IllegalArgumentException("Empty provider ID");
        for (String id : entry.getValue().shops()) {
          if (!shops.containsKey(id) || shops.get(id).walkingMetres() == null) {
            throw new IllegalArgumentException("Missing shop or walking distances for " + id);
          }
        }
      }
    }
    if (!("retry".equals(action) || "shop".equals(action))
        || ("shop".equals(action) && shops.isEmpty())
        || ("retry".equals(action) && (!shops.isEmpty() || maxShopDistanceM != null))
        || (maxShopDistanceM != null && maxShopDistanceM <= 0)
        || shops.keySet().stream().anyMatch(String::isBlank)
        || !(absenceProbability >= 0 && absenceProbability <= 1)
        || !(retryAbsenceProbability >= 0 && retryAbsenceProbability <= 1)
        || retryDelaySeconds < 0 || ("retry".equals(action) && retryDelaySeconds == 0)
        || maxDetourSeconds < 1 || maxStops < 1 || serviceSeconds < 1) {
      throw new IllegalArgumentException("Invalid destination rule: " + action);
    }
  }

  public boolean absent(long seed, String stop, String provider) {
    var contract = providerRules == null ? null : providerRules.get(provider);
    double probability = contract != null && contract.absenceProbability() != null
        ? contract.absenceProbability() : absenceProbability;
    return draw(seed, stop, "first") < probability;
  }

  /** Stable across carrier pooling and service consolidation, one draw per home address. */
  public boolean absent(long seed, String stop, boolean retry) {
    String purpose = retry ? "retry" : "first";
    return draw(seed, stop, purpose) < (retry ? retryAbsenceProbability : absenceProbability);
  }

  private static double draw(long seed, String stop, String purpose) {
    return new SplittableRandom(Delivery.Parcel.seed(seed, stop, purpose)).nextDouble();
  }
}
