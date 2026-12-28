package hagrid.core;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Operating profile of a last-mile vehicle. Monetary inputs are in euros, times in seconds unless noted. */
public record BikeProfile(
    int parcels,
    double payloadKg,
    double lengthM,
    double maxSpeedKmh,
    @JsonProperty(required = true) int serviceSecondsPerStop,
    @JsonProperty(required = true) int serviceSecondsPerParcel,
    @JsonProperty(required = true) double fixedEurPerDay,
    @JsonProperty(required = true) double eurPerHour,
    @JsonProperty(required = true) double eurPerKm) {

  public BikeProfile {
    if (parcels <= 0) throw new IllegalArgumentException("Invalid parcels");
    positive(payloadKg, "payloadKg");
    positive(lengthM, "lengthM");
    positive(maxSpeedKmh, "maxSpeedKmh");
    if (serviceSecondsPerStop < 0 || serviceSecondsPerParcel < 0
        || (serviceSecondsPerStop == 0 && serviceSecondsPerParcel == 0)) {
      throw new IllegalArgumentException("Invalid serviceSecondsPerStop/serviceSecondsPerParcel");
    }
    cost(fixedEurPerDay, "fixedEurPerDay");
    cost(eurPerHour, "eurPerHour");
    cost(eurPerKm, "eurPerKm");
  }

  public double serviceSeconds(int count) {
    return serviceSecondsPerStop + (double) serviceSecondsPerParcel * count;
  }

  private static void positive(double value, String name) {
    if (!Double.isFinite(value) || value <= 0) throw new IllegalArgumentException("Invalid " + name);
  }

  private static void cost(double value, String name) {
    if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("Invalid " + name);
  }
}
