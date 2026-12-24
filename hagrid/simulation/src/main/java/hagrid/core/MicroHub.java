package hagrid.core;

// Coordinates use EPSG:25832. All times are seconds since midnight.
public record MicroHub(
    String id,
    double x,
    double y,
    Access car,
    Access cargobike,
    int openSeconds,
    int closeSeconds,
    int maxParcelsPerDay,
    int handlingSeconds,
    double handlingCostPerParcelEur) {
  public record Access(String linkId, Double maxSnapDistanceM) {
    public Access {
      if ((linkId == null) == (maxSnapDistanceM == null)
          || (linkId != null && linkId.isBlank())
          || (maxSnapDistanceM != null
              && (!Double.isFinite(maxSnapDistanceM) || maxSnapDistanceM < 0))) {
        throw new IllegalArgumentException(
            "Specify either linkId or a non-negative maxSnapDistanceM");
      }
    }
  }
}
