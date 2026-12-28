package hagrid.core;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/** A single operator's wave. Times are seconds since midnight. */
public record MicroHubRule(
    String chainId,
    int priority,
    MicroHub hub,
    String operator,
    String sourceId,
    Set<String> providers,
    Set<String> municipalities,
    Set<String> segments,
    Set<String> stopTypes,
    double maxParcelKg,
    double maxCustomerSnapM,
    String feederVehicleSize,
    int feederCount,
    int bikeCount,
    int departAt,
    int unloadBy,
    int feederReturnBy,
    int releaseAt,
    int bikeReturnBy,
    double maxOneWayM,
    double maxTourM,
    BikeProfile bikeProfile,
    String deliveryVehicleSize) {
  public MicroHubRule(
    String chainId,
    int priority,
    MicroHub hub,
    String operator,
    String sourceId,
    Set<String> providers,
    Set<String> municipalities,
    Set<String> segments,
    Set<String> stopTypes,
    double maxParcelKg,
    double maxCustomerSnapM,
    String feederVehicleSize,
    int feederCount,
    int bikeCount,
    int departAt,
    int unloadBy,
    int feederReturnBy,
    int releaseAt,
    int bikeReturnBy,
    double maxOneWayM,
    double maxTourM,
    BikeProfile bikeProfile) {
    this(chainId, priority, hub, operator, sourceId, providers, municipalities, segments, stopTypes,
        maxParcelKg, maxCustomerSnapM, feederVehicleSize, feederCount, bikeCount, departAt,
        unloadBy, feederReturnBy, releaseAt, bikeReturnBy, maxOneWayM, maxTourM, bikeProfile, "bike");
  }

  public String deliveryMode() {
    return "bike".equals(deliveryVehicleSize) ? "cargobike" : "car";
  }

  public boolean usesBike() {
    return "bike".equals(deliveryVehicleSize);
  }

  /** Existing Java scenarios use the XML vehicle template. */
  public MicroHubRule(
      String chainId, int priority, MicroHub hub, String operator, String sourceId,
      Set<String> providers, Set<String> municipalities, Set<String> segments,
      Set<String> stopTypes, double maxParcelKg, double maxCustomerSnapM,
      String feederVehicleSize, int feederCount, int bikeCount, int departAt, int unloadBy,
      int feederReturnBy, int releaseAt, int bikeReturnBy, double maxOneWayM, double maxTourM) {
    this(chainId, priority, hub, operator, sourceId, providers, municipalities, segments, stopTypes,
        maxParcelKg, maxCustomerSnapM, feederVehicleSize, feederCount, bikeCount, departAt,
        unloadBy, feederReturnBy, releaseAt, bikeReturnBy, maxOneWayM, maxTourM, null);
  }

  public MicroHubRule {
    if (!Double.isFinite(maxCustomerSnapM) || maxCustomerSnapM <= 0) {
      throw new IllegalArgumentException("Invalid customer snap distance: " + maxCustomerSnapM);
    }
    providers = Collections.unmodifiableSet(new TreeSet<>(providers));
    municipalities = Collections.unmodifiableSet(new TreeSet<>(municipalities));
    segments = Collections.unmodifiableSet(new TreeSet<>(segments));
    stopTypes = Collections.unmodifiableSet(new TreeSet<>(stopTypes));
  }
}
