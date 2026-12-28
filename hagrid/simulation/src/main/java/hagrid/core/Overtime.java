package hagrid.core;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import org.matsim.freight.carriers.Carrier;

/** Tour-based overtime. Resolve the delivery operator before passing a carrier to Freight. */
public record Overtime(Map<String, Map<String, Rule>> rules, boolean flexible) {
  private static final int DEFAULT_SHOP_BUFFER_MINUTES = 30;
  public static final Overtime STANDARD = new Overtime(
      Map.of("*", Map.of("*", new Rule(7, 8, 9, 25, 50, null, DEFAULT_SHOP_BUFFER_MINUTES))), false);

  /** Previously all explicitly constructed profiles enabled flexible planning. */
  public Overtime(Map<String, Map<String, Rule>> rules) {
    this(rules, true);
  }

  // Same baseline as unprofiled delivery service in ScoringFunctions.
  public static final double DEFAULT_SERVICE_RATE = 0.008;
  public static final String ATTRIBUTE = "hagridOvertime";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Schedule LEGACY = new Schedule(Map.of());

  public Overtime {
    var copy = new TreeMap<String, Map<String, Rule>>();
    rules.forEach((key, values) -> copy.put(key, Map.copyOf(values)));
    rules = Map.copyOf(copy);
  }

  public record Rule(
      @JsonProperty(required = true) double regularHours,
      @JsonProperty(required = true) double secondTierHours,
      @JsonProperty(required = true) double maxHours,
      @JsonProperty(required = true) double firstPercent,
      @JsonProperty(required = true) double secondPercent,
      Double hourlyRateEur,
      Integer shopBufferMinutes) {
    public Rule(double regularHours, double secondTierHours, double maxHours,
        double firstPercent, double secondPercent, Double hourlyRateEur) {
      this(regularHours, secondTierHours, maxHours, firstPercent, secondPercent, hourlyRateEur, null);
    }

    public Rule(double regularHours, double secondTierHours, double maxHours,
        double firstPercent, double secondPercent) {
      this(regularHours, secondTierHours, maxHours, firstPercent, secondPercent, null);
    }

    public Rule {
      if (shopBufferMinutes != null && (shopBufferMinutes < 0 || shopBufferMinutes > 1440)) {
        throw new IllegalArgumentException("Invalid overtime shopBufferMinutes");
      }
      if (hourlyRateEur != null && (!Double.isFinite(hourlyRateEur) || hourlyRateEur <= 0)) {
        throw new IllegalArgumentException("Invalid overtime hourlyRateEur");
      }
      if (!(0 < regularHours && regularHours < secondTierHours && secondTierHours < maxHours
          && maxHours <= 24 && 0 <= firstPercent && firstPercent <= secondPercent
          && Double.isFinite(secondPercent))) {
        throw new IllegalArgumentException("Invalid overtime hours or premium percentages");
      }
    }

    public double regularSeconds() {
      return regularHours * 3600;
    }

    public double maxSeconds() {
      return maxHours * 3600;
    }

    /** Also price unplanned delays beyond the planning limit at the last marginal rate. */
    public double premium(double seconds, double euroPerSecond) {
      if (!Double.isFinite(seconds) || seconds < 0
          || !Double.isFinite(euroPerSecond) || euroPerSecond < 0) {
        throw new IllegalArgumentException("Invalid tour duration or time cost");
      }
      double threshold = secondTierHours * 3600;
      double first = Math.max(0, Math.min(seconds, threshold) - regularSeconds());
      double second = Math.max(0, seconds - threshold);
      double rate = hourlyRateEur != null ? hourlyRateEur / 3600
          : euroPerSecond > 0 ? euroPerSecond : DEFAULT_SERVICE_RATE;
      return (first * firstPercent + second * secondPercent) * rate / 100;
    }
  }

  public record Schedule(Map<String, Rule> types, Boolean flexible) {
    public Schedule(Map<String, Rule> types) {
      this(types, true);
    }

    public Schedule {
      // XML files from the original Flex implementation only contain "types".
      if (flexible == null) flexible = true;
      types = Collections.unmodifiableMap(new TreeMap<>(types));
    }

    public Rule rule(String typeId) {
      return types.getOrDefault(typeId, types.get("*"));
    }

    public double limit(String typeId, double fallback) {
      var rule = rule(typeId);
      if (rule == null) return fallback;
      return flexible ? rule.maxSeconds() : rule.regularSeconds();
    }

    /** Only the additional shop visit may consume the buffer in standard mode. */
    public double returnLimit(String typeId, boolean shop) {
      var rule = rule(typeId);
      if (rule == null) return Double.POSITIVE_INFINITY;
      if (flexible) return rule.maxSeconds();
      int minutes = rule.shopBufferMinutes() == null
          ? DEFAULT_SHOP_BUFFER_MINUTES : rule.shopBufferMinutes();
      return shop ? Math.min(rule.maxSeconds(), rule.regularSeconds() + minutes * 60)
          : rule.regularSeconds();
    }
  }

  /** Exact operator matches take precedence over fleet-wide defaults. */
  public Schedule attach(Carrier carrier, String provider) {
    var types = new TreeMap<>(rules.getOrDefault("*", Map.of()));
    var overrides = rules.getOrDefault(provider, Map.of());
    if (overrides.containsKey("*")) types.clear();
    types.putAll(overrides);
    var schedule = new Schedule(types, flexible);
    try {
      carrier.getAttributes().putAttribute(ATTRIBUTE, JSON.writeValueAsString(schedule));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot store overtime for " + carrier.getId(), e);
    }
    return schedule;
  }

  /** Store the actual QSim charges for analysis without replicating the tariff in Python. */
  public static String encodeCosts(Map<String, Double> amounts) {
    try {
      return JSON.writeValueAsString(amounts);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot store overtime costs", e);
    }
  }

  /** The string attribute survives the separate planning and MATSim JVMs. */
  public static Schedule forCarrier(Carrier carrier) {
    Object data = carrier == null ? null : carrier.getAttributes().getAttribute(ATTRIBUTE);
    if (data == null) return LEGACY;
    try {
      return JSON.readValue(data.toString(), Schedule.class);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Invalid overtime on " + carrier.getId(), e);
    }
  }
}
